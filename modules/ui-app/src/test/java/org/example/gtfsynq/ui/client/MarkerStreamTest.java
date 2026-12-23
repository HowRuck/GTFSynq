package org.example.gtfsynq.ui.client;

import static org.assertj.core.api.Assertions.*;

import com.google.protobuf.Timestamp;
import io.grpc.Status;
import java.time.Duration;
import java.util.Iterator;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.junit.jupiter.api.Test;

/// Covers the console's marker stream: snapshots reach every watcher, a new watcher gets the cached
/// snapshot at once, a failed stream reconnects, and a failed watcher is dropped.
class MarkerStreamTest {

    @Test
    void deliversEachSnapshotToEveryWatcherAndReplaysTheLatestToANewWatcher() throws Exception {
        var queue = new LinkedBlockingQueue<TripMarkersReply>();
        var stream = new MarkerStream(() -> streaming(queue), Duration.ofMillis(10));
        stream.start();
        try {
            var firstSeen = new CopyOnWriteArrayList<MarkerSnapshot>();
            var first = stream.watch(firstSeen::add);

            queue.put(reply(1));
            await(() -> firstSeen.size() == 1);
            assertThat(firstSeen.get(0).computedAt().getEpochSecond()).isEqualTo(1);

            var secondSeen = new CopyOnWriteArrayList<MarkerSnapshot>();
            try (var second = stream.watch(secondSeen::add)) {
                assertThat(secondSeen.size())
                        .as("a new watcher gets the cached snapshot immediately")
                        .isEqualTo(1);
                assertThat(secondSeen.get(0).computedAt().getEpochSecond()).isEqualTo(1);

                queue.put(reply(2));
                await(() -> firstSeen.size() == 2 && secondSeen.size() == 2);
                assertThat(secondSeen.get(1).computedAt().getEpochSecond()).isEqualTo(2);
            }

            first.close();
            queue.put(reply(3));
            await(() -> secondSeen.size() == 2);
            Thread.sleep(100);
            assertThat(firstSeen.size())
                    .as("a closed watcher receives no further snapshots")
                    .isEqualTo(2);
        } finally {
            stream.stop();
        }
    }

    @Test
    void reconnectsAfterTheStreamFails() throws Exception {
        var attempts = new AtomicInteger();
        var queue = new LinkedBlockingQueue<TripMarkersReply>();
        var stream = new MarkerStream(
                () -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw Status.UNAVAILABLE.asRuntimeException();
                    }
                    return streaming(queue);
                },
                Duration.ofMillis(10));
        stream.start();
        try {
            var seen = new CopyOnWriteArrayList<MarkerSnapshot>();
            try (var subscription = stream.watch(seen::add)) {
                queue.put(reply(5));
                await(() -> seen.size() == 1);
                assertThat(seen.get(0).computedAt().getEpochSecond()).isEqualTo(5);
                assertThat(attempts.get()).as("the failed stream is retried").isEqualTo(2);
            }
        } finally {
            stream.stop();
        }
    }

    @Test
    void dropsAWatcherWhoseListenerFails() throws Exception {
        var queue = new LinkedBlockingQueue<TripMarkersReply>();
        var stream = new MarkerStream(() -> streaming(queue), Duration.ofMillis(10));
        stream.start();
        try {
            var failedCalls = new AtomicInteger();
            var seen = new CopyOnWriteArrayList<MarkerSnapshot>();
            stream.watch(snapshot -> {
                failedCalls.incrementAndGet();
                throw new IllegalStateException("stream closed");
            });
            try (var healthy = stream.watch(seen::add)) {
                queue.put(reply(1));
                await(() -> seen.size() == 1);
                queue.put(reply(2));
                await(() -> seen.size() == 2);
                assertThat(failedCalls.get())
                        .as("a failed watcher is removed after its first failure")
                        .isEqualTo(1);
            }
        } finally {
            stream.stop();
        }
    }

    private static Iterator<TripMarkersReply> streaming(BlockingQueue<TripMarkersReply> queue) {
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return true;
            }

            @Override
            public TripMarkersReply next() {
                try {
                    return queue.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted", e);
                }
            }
        };
    }

    private static TripMarkersReply reply(long seconds) {
        return TripMarkersReply.newBuilder()
                .setComputedAt(Timestamp.newBuilder().setSeconds(seconds))
                .build();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("condition was not met in time");
            }
            Thread.sleep(5);
        }
    }
}
