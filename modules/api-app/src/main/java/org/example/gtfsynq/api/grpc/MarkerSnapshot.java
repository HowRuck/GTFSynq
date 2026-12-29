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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.backend.Backend;
import org.example.gtfsynq.api.backend.BackendRouter;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;

/// Keeps the map's marker snapshot warm, outside the request path, per query backend.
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
///
/// A/B test: each {@link Backend} keeps its own snapshot state, so a console session switched to
/// ClickHouse reads ClickHouse markers while another reads PostgreSQL markers. The timer refreshes
/// every backend; the watch stream is opened once per ui-app process, so it follows the backend
/// that was selected when the stream opened.
@ApplicationScoped
@Slf4j
public class MarkerSnapshot {

    /// One backend's cached snapshot and its watchers.
    private static final class State {
        volatile byte[] snapshotBytes;
        volatile int snapshotCount;
        volatile long refreshedAt;
        final AtomicBoolean refreshing = new AtomicBoolean();
        final MarkerWatchers watchers = new MarkerWatchers();
    }

    private final BackendRouter router;

    private final long refreshIntervalNanos;

    private final ScheduledExecutorService refresher = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().name("marker-snapshot").daemon(true).unstarted(runnable));

    /// Serialises the queries themselves; the per-state flag only avoids queueing redundant work.
    private final Object refreshLock = new Object();

    private final Map<Backend, State> states = new ConcurrentHashMap<>();

    private final MeterRegistry registry;

    @Inject
    public MarkerSnapshot(
            BackendRouter router,
            MeterRegistry registry,
            @ConfigProperty(name = "gtfsynq.api.markers.refresh-interval", defaultValue = "30s")
                    Duration refreshInterval) {
        this.router = router;
        this.registry = registry;
        this.refreshIntervalNanos = refreshInterval.toNanos();
        bindMetrics();
    }

    private State state(Backend backend) {
        return states.computeIfAbsent(backend, b -> new State());
    }

    /// Binds gauges for the snapshots' serialized size and marker count (summed over backends) so
    /// the heap cost of the cached replies is visible in Grafana.
    private void bindMetrics() {
        Gauge.builder(
                        "gtfs.api.markers.snapshot.bytes",
                        this,
                        m -> m.states.values().stream()
                                .mapToLong(s -> s.snapshotBytes == null ? 0 : s.snapshotBytes.length)
                                .sum())
                .description("Serialized size of the cached TripMarkersReply snapshots")
                .baseUnit("bytes")
                .register(registry);
        Gauge.builder(
                        "gtfs.api.markers.snapshot.count",
                        this,
                        m -> m.states.values().stream()
                                .mapToInt(s -> s.snapshotCount)
                                .sum())
                .description("Number of trip markers in the cached snapshots")
                .register(registry);
    }

    /// Computes the first snapshots during startup, so the first console load rarely waits for them,
    /// and keeps refreshing them on the configured interval even while no console is polling.
    void warmUp(@Observes StartupEvent event) {
        for (var backend : Backend.values()) {
            refreshInBackground(backend);
        }
        var interval = Math.max(refreshIntervalNanos, TimeUnit.MILLISECONDS.toNanos(1));
        refresher.scheduleWithFixedDelay(this::refreshScheduled, interval, interval, TimeUnit.NANOSECONDS);
    }

    void shutdown(@Observes ShutdownEvent event) {
        refresher.shutdownNow();
    }

    /// The current snapshot of one backend, deserialised from the cached bytes.
    ///
    /// A caller never waits for a refresh that is merely due: it gets the previous snapshot and
    /// the refresh runs in the background. Only the very first call, before any snapshot exists,
    /// computes one on the calling thread.
    ///
    /// The returned object is a fresh deserialisation of the cached bytes; the caller owns it.
    ///
    /// @return the marker snapshot, immutable and safe to share between threads
    public TripMarkersReply current(Backend backend) {
        var state = state(backend);
        var bytes = state.snapshotBytes;
        if (bytes != null) {
            if (isStale(state)) {
                refreshInBackground(backend);
            }
            return deserialize(bytes);
        }
        return refresh(backend);
    }

    /// Subscribes to every refreshed snapshot of one backend, starting with the current one.
    ///
    /// The first call ensures a snapshot exists (computing one on the calling thread on a cold
    /// start), then delivers the latest snapshot before returning, so a streaming caller does not
    /// wait for the next timer tick to draw the map. A watcher that fails while being delivered is
    /// dropped, as its stream is gone.
    ///
    /// @param watcher receives the initial and each refreshed snapshot
    /// @return a handle that removes the watcher when closed
    public AutoCloseable watch(Backend backend, Consumer<TripMarkersReply> watcher) {
        current(backend);
        var state = state(backend);
        synchronized (refreshLock) {
            var bytes = state.snapshotBytes;
            return state.watchers.watch(bytes == null ? null : deserialize(bytes), watcher);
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

    private void refreshInBackground(Backend backend) {
        var state = state(backend);
        if (!state.refreshing.compareAndSet(false, true)) {
            return;
        }
        refresher.execute(() -> {
            try {
                refresh(backend);
            } catch (RuntimeException e) {
                log.warn("Could not refresh the {} live map snapshot, keeping the previous one", backend, e);
            } finally {
                state.refreshing.set(false);
            }
        });
    }

    /// Refreshes every backend's snapshot on the timer, so a poll does not have to wait for a
    /// refresh it triggered itself.
    void refreshScheduled() {
        for (var backend : Backend.values()) {
            try {
                refresh(backend, true);
            } catch (RuntimeException e) {
                log.warn("Could not refresh the {} live map snapshot, keeping the previous one", backend, e);
            }
        }
    }

    /// Runs the query once, under the lock, and only when the snapshot is missing, stale, or the
    /// caller forces a scheduled refresh.
    ///
    /// A failure keeps the previous snapshot and only propagates on a cold start. The timestamp is
    /// advanced either way, so a failing query is retried once per interval instead of on every
    /// request. Package-private so a test can force the synchronous path.
    TripMarkersReply refresh(Backend backend) {
        return refresh(backend, false);
    }

    private TripMarkersReply refresh(Backend backend, boolean force) {
        var state = state(backend);
        synchronized (refreshLock) {
            var currentBytes = state.snapshotBytes;
            if (!force && currentBytes != null && !isStale(state)) {
                return deserialize(currentBytes);
            }
            try {
                var now = Instant.now();
                var reply = GtfsQueryMapper.tripMarkersReply(
                                router.backendFor(backend).liveTripMarkers())
                        .toBuilder()
                        .setComputedAt(Timestamp.newBuilder()
                                .setSeconds(now.getEpochSecond())
                                .setNanos(now.getNano()))
                        .build();
                // Publish the object graph to stream watchers first -- they serialise it to
                // gRPC frames -- then store only the serialized bytes as the canonical cache.
                // The object graph is released once this method returns.
                state.watchers.publish(reply);
                state.snapshotBytes = reply.toByteArray();
                state.snapshotCount = reply.getItemsCount();
                state.refreshedAt = System.nanoTime();
                return reply;
            } catch (RuntimeException e) {
                state.refreshedAt = System.nanoTime();
                if (currentBytes != null) {
                    return deserialize(currentBytes);
                }
                throw e;
            }
        }
    }

    private boolean isStale(State state) {
        var at = state.refreshedAt;
        return at == 0L || System.nanoTime() - at >= refreshIntervalNanos;
    }
}
