package org.example.gtfsynq.ui.client;

import com.google.protobuf.InvalidProtocolBufferException;
import io.grpc.StatusRuntimeException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.grpc.GrpcClient;
import io.quarkus.grpc.RegisterClientInterceptor;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.protocol.query.GtfsQueryServiceGrpc;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.example.gtfsynq.shared.protocol.query.TripMarkersRequest;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.jspecify.annotations.Nullable;

/// Keeps the console's single marker stream alive and fans each snapshot out to attached views.
///
/// One application-wide server stream is subscribed to api-app on a virtual thread, no matter how
/// many browser sessions are open. The latest snapshot is cached as serialized protobuf bytes
/// (not the object graph) and delivered immediately to a new watcher, so an attaching view paints
/// markers without waiting for the next refresh tick. When the stream ends or fails, it reconnects
/// with bounded backoff.
///
/// The byte[] cache cuts steady-state heap from ~200-400 bytes per trip to ~50-80. The
/// MarkerSnapshot object graph is materialised transiently on each publish and each new watcher
/// subscription, then released.
@ApplicationScoped
@Slf4j
class MarkerStream {

    /// Longest wait between reconnects after the stream drops, regardless of how many consecutive
    /// failures came before.
    private static final Duration MAX_STREAM_RETRY = Duration.ofSeconds(30);

    /// How long to wait before reconnecting the marker stream after it ends or fails. The wait
    /// doubles on consecutive failures up to {@link #MAX_STREAM_RETRY}.
    @ConfigProperty(name = "gtfsynq.ui.map.stream-retry", defaultValue = "5s")
    Duration initialRetry = Duration.ofSeconds(5);

    /// The gRPC stub for the marker stream; {@code null} when a test replaces it with a stream opener.
    private final GtfsQueryServiceGrpc.@Nullable GtfsQueryServiceBlockingStub stub;

    /// Watchers receive every snapshot on the marker-stream thread (or synchronously when a cached
    /// snapshot is delivered on subscribe), so they must hand component work to {@code UI.access()}.
    private final CopyOnWriteArrayList<Consumer<MarkerSnapshot>> watchers = new CopyOnWriteArrayList<>();

    /// Guards watcher registration against a concurrent publish, so a new watcher never misses or
    /// receives snapshots out of order.
    private final Object watchersLock = new Object();

    /// The latest snapshot received on the marker stream, stored as serialized protobuf bytes
    /// rather than the converted MarkerSnapshot object graph. The object graph costs ~200-400
    /// bytes per trip in heap; the serialized form costs ~50-80. The MarkerSnapshot is
    /// materialised transiently when delivering to watchers, then released. At 500K trips this
    /// saves ~75-150 MB of heap in the app-wide cache.
    private volatile byte @Nullable [] latestBytes;

    /// When the latest reply arrived, used as the requestedAt fallback when the reply carries
    /// no computed_at timestamp.
    private volatile @Nullable Instant latestReceivedAt;

    /// Marker count of the cached snapshot, tracked separately so the metric gauge does not
    /// need to deserialise the bytes.
    private volatile int latestCount;

    private volatile @Nullable Thread thread;

    /// Test seam replacing the gRPC stream opener.
    private @Nullable Supplier<Iterator<TripMarkersReply>> streamOpener;

    @Inject
    MarkerStream(
            @GrpcClient("gtfs-api") @RegisterClientInterceptor(BackendClientInterceptor.class)
                    GtfsQueryServiceGrpc.GtfsQueryServiceBlockingStub stub,
            Instance<MeterRegistry> registry) {
        this.stub = stub;
        if (registry.isResolvable()) {
            bindMetrics(registry.get());
        }
    }

    MarkerStream(Supplier<Iterator<TripMarkersReply>> streamOpener, Duration initialRetry) {
        this.stub = null;
        this.streamOpener = streamOpener;
        this.initialRetry = initialRetry;
    }

    /// Binds gauges for the cached snapshot's size, trip count and watcher count so the heap
    /// cost of the app-wide marker cache is visible in Grafana. Each attached Vaadin session
    /// additionally holds its own JSON payload of similar size -- the per-session multiplication
    /// is the dominant memory cost at scale, not this single cached snapshot.
    private void bindMetrics(MeterRegistry registry) {
        Gauge.builder("gtfs.ui.markers.cached.bytes", this, m -> {
                    var b = m.latestBytes;
                    return b == null ? 0 : b.length;
                })
                .description("Serialized size of the cached marker snapshot")
                .baseUnit("bytes")
                .register(registry);
        Gauge.builder("gtfs.ui.markers.cached.count", this, m -> m.latestCount)
                .description("Number of trip positions in the cached marker snapshot")
                .register(registry);
        Gauge.builder("gtfs.ui.markers.watchers", this, m -> m.watchers.size())
                .description("Number of Vaadin sessions watching the marker stream")
                .register(registry);
    }

    /// Starts the single application-wide marker watch on a virtual thread, so the live views
    /// share one stream to api-app no matter how many browser sessions are open.
    void onStart(@Observes StartupEvent event) {
        start();
    }

    void onStop(@Observes ShutdownEvent event) {
        stop();
    }

    void start() {
        thread = Thread.ofVirtual().name("gtfs-marker-stream").start(this::watchMarkers);
    }

    void stop() {
        var running = thread;
        if (running != null) {
            running.interrupt();
        }
    }

    /// Subscribes to refreshed marker snapshots, starting with the latest one when available.
    ///
    /// Called on the UI thread by an attaching view; the listener itself runs on the marker-stream
    /// thread (or synchronously on subscribe for the cached first snapshot), so it must hand
    /// component work to {@code UI.access()}.
    ///
    /// @param listener receives each snapshot
    /// @return a handle that removes the listener when closed
    public AutoCloseable watch(Consumer<MarkerSnapshot> listener) {
        synchronized (watchersLock) {
            watchers.add(listener);
            var bytes = latestBytes;
            if (bytes != null) {
                var current = toSnapshot(bytes, latestReceivedAt);
                if (!deliver(listener, current)) {
                    watchers.remove(listener);
                }
            }
        }
        return () -> watchers.remove(listener);
    }

    /// Reads the server-streaming marker feed until interrupted, reconnecting with bounded backoff
    /// when the API is unreachable or the stream ends.
    private void watchMarkers() {
        var retry = initialRetry;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                var replies = openStream();
                while (replies.hasNext()) {
                    publish(replies.next());
                    retry = initialRetry;
                }
                log.info("Marker stream ended; reconnecting in {}", retry);
            } catch (StatusRuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                log.warn("Marker stream failed ({}); reconnecting in {}", e.getStatus(), retry);
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                log.warn("Marker stream failed; reconnecting in {}", retry, e);
            }
            if (!sleep(retry)) {
                return;
            }
            var next = retry.multipliedBy(2);
            retry = next.compareTo(MAX_STREAM_RETRY) > 0 ? MAX_STREAM_RETRY : next;
        }
    }

    private Iterator<TripMarkersReply> openStream() {
        var opener = streamOpener;
        if (opener != null) {
            return opener.get();
        }
        var s = stub;
        if (s == null) {
            throw new IllegalStateException("MarkerStream requires a gRPC stub or a stream opener");
        }
        return s.watchTripMarkers(TripMarkersRequest.getDefaultInstance());
    }

    /// Stores the reply as serialized bytes, then materialises the MarkerSnapshot object graph
    /// transiently for delivery to watchers. The object graph is released once every watcher
    /// has received it; only the bytes remain cached.
    private void publish(TripMarkersReply reply) {
        var receivedAt = Instant.now();
        var bytes = reply.toByteArray();
        var snapshot = MarkerSnapshots.of(reply, receivedAt);
        synchronized (watchersLock) {
            latestBytes = bytes;
            latestReceivedAt = receivedAt;
            latestCount = reply.getItemsCount();
            for (var watcher : watchers) {
                if (!deliver(watcher, snapshot)) {
                    watchers.remove(watcher);
                }
            }
        }
    }

    /// Reconstructs a MarkerSnapshot from the cached bytes. Used when a new watcher subscribes
    /// and needs the current snapshot delivered immediately.
    private static MarkerSnapshot toSnapshot(byte[] bytes, @Nullable Instant receivedAt) {
        try {
            var reply = TripMarkersReply.parseFrom(bytes);
            return MarkerSnapshots.of(reply, receivedAt != null ? receivedAt : Instant.now());
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("Cached marker snapshot bytes are corrupt", e);
        }
    }

    private static boolean deliver(Consumer<MarkerSnapshot> watcher, MarkerSnapshot snapshot) {
        try {
            watcher.accept(snapshot);
            return true;
        } catch (RuntimeException e) {
            log.debug("Dropping a failed marker watcher", e);
            return false;
        }
    }

    private static boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
