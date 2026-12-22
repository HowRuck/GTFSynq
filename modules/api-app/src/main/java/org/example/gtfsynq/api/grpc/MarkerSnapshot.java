package org.example.gtfsynq.api.grpc;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.repository.GtfsQueryRepository;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;

/// Keeps the map's marker snapshot warm, outside the request path.
///
/// The marker query is the console's most expensive read - every positioned trip in one unpaged
/// reply, with per-trip work on the hot table. Serving it synchronously made the map's latency the
/// query's latency, so a slower deployment simply never loaded: the poll timed out and the next poll
/// started over.
///
/// Here it is computed in the background: a request gets the current snapshot immediately and only
/// asks for a refresh when the snapshot is older than {@code gtfsynq.api.markers.refresh-interval}.
/// A refresh keeps the previous snapshot on failure, and the very first call - before any snapshot
/// exists - computes one on the calling thread so a cold start still answers.
///
/// The snapshot is cached as serialized protobuf bytes rather than the object graph, cutting
/// steady-state heap from ~200-400 bytes per marker to ~50-80. The object graph is materialised
/// transiently on each read and during refresh, then released.
///
/// Watchers subscribe to the refreshed snapshots, which backs the server-streaming
/// {@code WatchTripMarkers} RPC used by the console's live view.
@ApplicationScoped
@Slf4j
public class MarkerSnapshot {

    private final GtfsQueryRepository repository;

    private final long refreshIntervalNanos;

    private final ScheduledExecutorService refresher = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().name("marker-snapshot").daemon(true).unstarted(runnable));

    /// Whether a background refresh is already queued or running.
    private final AtomicBoolean refreshing = new AtomicBoolean();

    /// Serialises the query itself; the flag above only avoids queueing redundant work.
    private final Object refreshLock = new Object();

    /// Stream subscribers that receive the initial snapshot and every refreshed one.
    private final MarkerWatchers watchers = new MarkerWatchers();

    /// The cached snapshot as serialized protobuf bytes, not the object graph. Holding the
    /// object graph costs ~200-400 bytes per marker in heap; the serialized form costs
    /// ~50-80 bytes per marker. The object is materialised transiently on each read and
    /// during refresh, then released. At 500K markers this saves ~75-150 MB of heap.
    private volatile byte[] snapshotBytes;

    /// Marker count of the cached snapshot, tracked separately so the metric gauge does not
    /// need to deserialise the bytes.
    private volatile int snapshotCount;

    private volatile long refreshedAt;

    private final MeterRegistry registry;

    @Inject
    public MarkerSnapshot(
            GtfsQueryRepository repository,
            MeterRegistry registry,
            @ConfigProperty(name = "gtfsynq.api.markers.refresh-interval", defaultValue = "30s")
                    Duration refreshInterval) {
        this.repository = repository;
        this.registry = registry;
        this.refreshIntervalNanos = refreshInterval.toNanos();
        bindMetrics();
    }

    /// Binds gauges for the snapshot's serialized size and marker count so the heap cost of
    /// the cached reply is visible in Grafana.
    private void bindMetrics() {
        Gauge.builder("gtfs.api.markers.snapshot.bytes", this, m -> {
                    var b = m.snapshotBytes;
                    return b == null ? 0 : b.length;
                })
                .description("Serialized size of the cached TripMarkersReply snapshot")
                .baseUnit("bytes")
                .register(registry);
        Gauge.builder("gtfs.api.markers.snapshot.count", this, m -> m.snapshotCount)
                .description("Number of trip markers in the cached snapshot")
                .register(registry);
    }

    /// Computes the first snapshot during startup, so the first console load rarely waits for it,
    /// and keeps refreshing it on the configured interval even while no console is polling.
    void warmUp(@Observes StartupEvent event) {
        refreshInBackground();
        var interval = Math.max(refreshIntervalNanos, TimeUnit.MILLISECONDS.toNanos(1));
        refresher.scheduleWithFixedDelay(this::refreshScheduled, interval, interval, TimeUnit.NANOSECONDS);
    }

    void shutdown(@Observes ShutdownEvent event) {
        refresher.shutdownNow();
    }

    /// The current snapshot, deserialised from the cached bytes.
    ///
    /// A caller never waits for a refresh that is merely due: it gets the previous snapshot and
    /// the refresh runs in the background. Only the very first call, before any snapshot exists,
    /// computes one on the calling thread.
    ///
    /// The returned object is a fresh deserialisation of the cached bytes; the caller owns it.
    ///
    /// @return the marker snapshot, immutable and safe to share between threads
    public TripMarkersReply current() {
        var bytes = snapshotBytes;
        if (bytes != null) {
            if (isStale()) {
                refreshInBackground();
            }
            return deserialize(bytes);
        }
        return refresh();
    }

    /// Subscribes to every refreshed snapshot, starting with the current one.
    ///
    /// The first call ensures a snapshot exists (computing one on the calling thread on a cold
    /// start), then delivers the latest snapshot before returning, so a streaming caller does not
    /// wait for the next timer tick to draw the map. A watcher that fails while being delivered is
    /// dropped, as its stream is gone.
    ///
    /// @param watcher receives the initial and each refreshed snapshot
    /// @return a handle that removes the watcher when closed
    public AutoCloseable watch(Consumer<TripMarkersReply> watcher) {
        current();
        synchronized (refreshLock) {
            var bytes = snapshotBytes;
            return watchers.watch(bytes == null ? null : deserialize(bytes), watcher);
        }
    }

    /// Deserialises the cached bytes into a TripMarkersReply. The result is a fresh object
    /// graph; the bytes remain the canonical stored form.
    private static TripMarkersReply deserialize(byte[] bytes) {
        try {
            return TripMarkersReply.parseFrom(bytes);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("Cached marker snapshot bytes are corrupt", e);
        }
    }

    private void refreshInBackground() {
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        refresher.execute(() -> {
            try {
                refresh();
            } catch (RuntimeException e) {
                log.warn("Could not refresh the live map snapshot, keeping the previous one", e);
            } finally {
                refreshing.set(false);
            }
        });
    }

    /// Refreshes the snapshot on the timer, so a poll does not have to wait for a refresh it
    /// triggered itself.
    void refreshScheduled() {
        try {
            refresh(true);
        } catch (RuntimeException e) {
            log.warn("Could not refresh the live map snapshot, keeping the previous one", e);
        }
    }

    /// Runs the query once, under the lock, and only when the snapshot is missing, stale, or the
    /// caller forces a scheduled refresh.
    ///
    /// A failure keeps the previous snapshot and only propagates on a cold start. The timestamp is
    /// advanced either way, so a failing query is retried once per interval instead of on every
    /// request. Package-private so a test can force the synchronous path.
    TripMarkersReply refresh() {
        return refresh(false);
    }

    private TripMarkersReply refresh(boolean force) {
        synchronized (refreshLock) {
            var currentBytes = snapshotBytes;
            if (!force && currentBytes != null && !isStale()) {
                return deserialize(currentBytes);
            }
            try {
                var now = Instant.now();
                var reply = GtfsQueryMapper.tripMarkersReply(repository.liveTripMarkers()).toBuilder()
                        .setComputedAt(Timestamp.newBuilder()
                                .setSeconds(now.getEpochSecond())
                                .setNanos(now.getNano()))
                        .build();
                // Publish the object graph to stream watchers first -- they serialise it to
                // gRPC frames -- then store only the serialized bytes as the canonical cache.
                // The object graph is released once this method returns.
                watchers.publish(reply);
                snapshotBytes = reply.toByteArray();
                snapshotCount = reply.getItemsCount();
                refreshedAt = System.nanoTime();
                return reply;
            } catch (RuntimeException e) {
                refreshedAt = System.nanoTime();
                if (currentBytes != null) {
                    return deserialize(currentBytes);
                }
                throw e;
            }
        }
    }

    private boolean isStale() {
        var at = refreshedAt;
        return at == 0L || System.nanoTime() - at >= refreshIntervalNanos;
    }
}
