package org.example.gtfsynq.api.grpc;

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

    private volatile TripMarkersReply snapshot;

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
    /// the cached reply is visible in Grafana. The serialized size is a lower bound on the
    /// heap cost -- the protobuf object graph overhead per marker is several times larger.
    private void bindMetrics() {
        Gauge.builder("gtfs.api.markers.snapshot.bytes", this, m -> {
                    var s = m.snapshot;
                    return s == null ? 0 : s.getSerializedSize();
                })
                .description("Serialized size of the cached TripMarkersReply snapshot")
                .baseUnit("bytes")
                .register(registry);
        Gauge.builder("gtfs.api.markers.snapshot.count", this, m -> {
                    var s = m.snapshot;
                    return s == null ? 0 : s.getItemsCount();
                })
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

    /// The current snapshot.
    ///
    /// A caller never waits for a refresh that is merely due: it gets the previous snapshot and
    /// the refresh runs in the background. Only the very first call, before any snapshot exists,
    /// computes one on the calling thread.
    ///
    /// @return the marker snapshot, immutable and safe to share between threads
    public TripMarkersReply current() {
        var current = snapshot;
        if (current != null) {
            if (isStale()) {
                refreshInBackground();
            }
            return current;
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
            return watchers.watch(snapshot, watcher);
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
            var current = snapshot;
            if (!force && current != null && !isStale()) {
                return current;
            }
            try {
                var now = Instant.now();
                var reply = GtfsQueryMapper.tripMarkersReply(repository.liveTripMarkers()).toBuilder()
                        .setComputedAt(Timestamp.newBuilder()
                                .setSeconds(now.getEpochSecond())
                                .setNanos(now.getNano()))
                        .build();
                snapshot = reply;
                refreshedAt = System.nanoTime();
                watchers.publish(reply);
                return reply;
            } catch (RuntimeException e) {
                refreshedAt = System.nanoTime();
                if (current != null) {
                    return current;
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
