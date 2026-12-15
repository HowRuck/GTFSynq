package org.example.gtfsynq.ui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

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
            assertEquals(1, firstSeen.get(0).computedAt().getEpochSecond());

            var secondSeen = new CopyOnWriteArrayList<MarkerSnapshot>();
            try (var second = stream.watch(secondSeen::add)) {
                assertEquals(1, secondSeen.size(), "a new watcher gets the cached snapshot immediately");
                assertEquals(1, secondSeen.get(0).computedAt().getEpochSecond());

                queue.put(reply(2));
                await(() -> firstSeen.size() == 2 && secondSeen.size() == 2);
                assertEquals(2, secondSeen.get(1).computedAt().getEpochSecond());
            }

            first.close();
            queue.put(reply(3));
            await(() -> secondSeen.size() == 2);
            Thread.sleep(100);
            assertEquals(2, firstSeen.size(), "a closed watcher receives no further snapshots");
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
                assertEquals(5, seen.get(0).computedAt().getEpochSecond());
                assertEquals(2, attempts.get(), "the failed stream is retried");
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
                assertEquals(1, failedCalls.get(), "a failed watcher is removed after its first failure");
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
