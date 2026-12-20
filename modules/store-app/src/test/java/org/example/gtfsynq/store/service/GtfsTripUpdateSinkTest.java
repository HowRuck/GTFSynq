package org.example.gtfsynq.store.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.transit.realtime.GtfsRealtime;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.gtfsynq.shared.model.FeedEntityWithMetadata;
import org.example.gtfsynq.shared.model.dto.TripUpdateDto;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Kind;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Stage;
import org.example.gtfsynq.store.adapter.outbound.database.EffectiveDelayResolver;
import org.example.gtfsynq.store.adapter.outbound.database.PersistenceException;
import org.example.gtfsynq.store.adapter.outbound.database.StopSequenceResolver;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateBatchMapper;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRepository;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRows;
import org.example.gtfsynq.store.service.metrics.GtfsSinkMetrics;
import org.junit.jupiter.api.Test;

/// Covers what a flush does when the database refuses part of a batch: one invalid update must not
/// stop every other update from being written, and a transient failure must still be retried.
class GtfsTripUpdateSinkTest {

    private final FakeRepository repository = new FakeRepository();

    private final SimpleMeterRegistry liveRegistry = new SimpleMeterRegistry();

    private final LiveUpdateMetrics liveMetrics = new LiveUpdateMetrics(liveRegistry);

    private final GtfsTripUpdateSink sink = new GtfsTripUpdateSink(
            repository,
            new TripUpdateBatchMapper(new StopSequenceResolver(), new EffectiveDelayResolver(), keys -> Map.of()),
            new PassthroughDeduplication(),
            new GtfsSinkMetrics(new SimpleMeterRegistry()),
            liveMetrics,
            true,
            20_000,
            200_000,
            2_000,
            100_000);

    private GtfsTripUpdateSink newSink(
            int maxBufferSize, int maxBufferStopRows, int chunkMaxUpdates, int chunkMaxStopRows) {
        return new GtfsTripUpdateSink(
                repository,
                new TripUpdateBatchMapper(new StopSequenceResolver(), new EffectiveDelayResolver(), keys -> Map.of()),
                new PassthroughDeduplication(),
                new GtfsSinkMetrics(new SimpleMeterRegistry()),
                liveMetrics,
                true,
                maxBufferSize,
                maxBufferStopRows,
                chunkMaxUpdates,
                chunkMaxStopRows);
    }

    @Test
    void anUpdateTheDatabaseRejectsIsDroppedWhileTheRestOfTheBatchIsWritten() {
        repository.rejectedFeeds = Set.of("bad-feed");

        sink.accept("bad-feed", entity(1));
        sink.accept("good-feed", entity(2));
        sink.flushNow();

        assertEquals(
                Set.of("trip-2"),
                repository.written,
                "the valid update must be written even though the update before it was rejected");
    }

    @Test
    void aTransientFailureKeepsTheBatchForTheNextFlush() {
        repository.transientFailure = true;

        sink.accept("good-feed", entity(3));
        assertThrows(PersistenceException.class, sink::flushNow, "a connection failure is not the update's fault");

        repository.transientFailure = false;
        sink.flushNow();
        assertEquals(Set.of("trip-3"), repository.written, "the requeued batch is written once the database is back");
    }

    @Test
    void aTimedOutBatchIsRetriedInHalvesUntilEachHalfFits() {
        repository.timeoutAboveUpdates = 2;

        sink.accept("feed", entity(1));
        sink.accept("feed", entity(2));
        sink.accept("feed", entity(3));
        sink.accept("feed", entity(4));
        sink.flushNow();

        assertEquals(Set.of("trip-1", "trip-2", "trip-3", "trip-4"), repository.written);
        assertEquals(
                List.of(4, 2, 2),
                repository.writeAttempts,
                "the four-update write exceeds its budget, then each two-update half fits a fresh one");
    }

    @Test
    void aTimeoutDeliveredAsANextExceptionStillSplitsTheBatch() {
        repository.timeoutAboveUpdates = 2;
        repository.timeoutAsNextException = true;

        sink.accept("feed", entity(1));
        sink.accept("feed", entity(2));
        sink.accept("feed", entity(3));
        sink.accept("feed", entity(4));
        sink.flushNow();

        assertEquals(Set.of("trip-1", "trip-2", "trip-3", "trip-4"), repository.written);
        assertEquals(
                List.of(4, 2, 2),
                repository.writeAttempts,
                "a query cancel reached only through getNextException must still be recognized as a timeout");
    }

    @Test
    void aSingleUpdateThatExceedsTheBudgetIsRequeuedForTheNextFlush() {
        repository.timeoutTrips.add("trip-5");

        sink.accept("feed", entity(5));
        assertThrows(
                PersistenceException.class,
                sink::flushNow,
                "one update alone over budget cannot be halved, so it is requeued");

        repository.timeoutTrips.clear();
        sink.flushNow();
        assertEquals(Set.of("trip-5"), repository.written, "the requeued update is written once it fits");
    }

    @Test
    void aTimedOutBatchSplitsAroundAnUpdateThatAlwaysTimesOut() {
        repository.timeoutTrips.add("trip-2");

        sink.accept("feed", entity(1));
        sink.accept("feed", entity(2));
        sink.accept("feed", entity(3));
        sink.flushNow();

        assertEquals(
                Set.of("trip-1", "trip-3"),
                repository.written,
                "the updates around the one that always times out are still written");
        assertEquals(List.of(3, 1, 2, 1, 1), repository.writeAttempts);

        repository.timeoutTrips.clear();
        sink.flushNow();
        assertEquals(
                Set.of("trip-1", "trip-2", "trip-3"),
                repository.written,
                "the requeued update is written on the next flush");
    }

    @Test
    void splitsAFlushByUpdateCountWhileKeepingOneTripInOneChunk() {
        var chunked = newSink(20_000, 200_000, 2, 100_000);

        chunked.accept("feed", entity(1, 1, 1_700_000_001L));
        chunked.accept("feed", entity(2, 1, 1_700_000_002L));
        chunked.accept("feed", entity(1, 1, 1_700_000_003L));
        chunked.flushNow();

        assertEquals(
                List.of(1, 1),
                repository.descriptorChunks,
                "both updates of trip-1 must be mapped and written together instead of being split across chunks");
        assertEquals(List.of(2, 1), repository.stopTimeChunks);
        assertEquals(Set.of("trip-1", "trip-2"), repository.written);
    }

    @Test
    void splitsAFlushByStopRowCount() {
        var chunked = newSink(20_000, 200_000, 100, 3);

        chunked.accept("feed", entity(1, 2));
        chunked.accept("feed", entity(2, 2));
        chunked.accept("feed", entity(3, 2));
        chunked.flushNow();

        assertEquals(List.of(1, 1, 1), repository.descriptorChunks);
        assertEquals(
                List.of(2, 2, 2),
                repository.stopTimeChunks,
                "two stop rows per update exceed a three-row chunk limit once a second update is added");
        assertEquals(Set.of("trip-1", "trip-2", "trip-3"), repository.written);
    }

    @Test
    void waitsForSpaceWhenTheUpdateBufferIsFull() throws Exception {
        var bounded = newSink(1, 100_000, 2_000, 100_000);
        var writeEntered = new CountDownLatch(1);
        var allowWrite = new CountDownLatch(1);
        repository.writeEntered = writeEntered;
        repository.allowWrite = allowWrite;

        bounded.accept("feed", entity(1));
        assertTrue(writeEntered.await(5, TimeUnit.SECONDS), "hitting the update cap starts a background flush");
        bounded.accept("feed", entity(2));

        var started = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        Thread.ofVirtual().start(() -> {
            started.countDown();
            bounded.accept("feed", entity(3));
            completed.countDown();
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertFalse(
                completed.await(200, TimeUnit.MILLISECONDS),
                "the accepting consumer must wait while the update buffer is at its cap");

        allowWrite.countDown();
        assertTrue(completed.await(5, TimeUnit.SECONDS), "the waiting accept resumes after a flush frees space");
        bounded.flushNow();
        assertEquals(Set.of("trip-1", "trip-2", "trip-3"), repository.written);
    }

    @Test
    void waitsForSpaceWhenTheStopRowBufferIsFull() throws Exception {
        var bounded = newSink(100, 2, 2_000, 100_000);
        var writeEntered = new CountDownLatch(1);
        var allowWrite = new CountDownLatch(1);
        repository.writeEntered = writeEntered;
        repository.allowWrite = allowWrite;

        bounded.accept("feed", entity(1));
        bounded.accept("feed", entity(2));
        assertTrue(writeEntered.await(5, TimeUnit.SECONDS), "hitting the stop-row cap starts a background flush");

        bounded.accept("feed", entity(3));
        bounded.accept("feed", entity(4));

        var started = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        Thread.ofVirtual().start(() -> {
            started.countDown();
            bounded.accept("feed", entity(5));
            completed.countDown();
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertFalse(
                completed.await(200, TimeUnit.MILLISECONDS),
                "the accepting consumer must wait while the stop-row buffer is at its cap");

        allowWrite.countDown();
        assertTrue(completed.await(5, TimeUnit.SECONDS), "the waiting accept resumes after a flush frees space");
        bounded.flushNow();
        assertEquals(Set.of("trip-1", "trip-2", "trip-3", "trip-4", "trip-5"), repository.written);
    }

    @Test
    void aWaitingConsumerWakesAndRetriesAfterAFailedBackgroundFlush() throws Exception {
        var bounded = newSink(1, 100_000, 2_000, 100_000);
        repository.failNextWritesAfterGate(1);
        var writeEntered = new CountDownLatch(1);
        var allowWrite = new CountDownLatch(1);
        repository.writeEntered = writeEntered;
        repository.allowWrite = allowWrite;

        bounded.accept("feed", entity(1));
        assertTrue(writeEntered.await(5, TimeUnit.SECONDS), "hitting the update cap starts a background flush");
        bounded.accept("feed", entity(2));

        var completed = new CountDownLatch(1);
        Thread.ofVirtual().start(() -> {
            bounded.accept("feed", entity(3));
            completed.countDown();
        });
        assertFalse(
                completed.await(200, TimeUnit.MILLISECONDS),
                "the accepting consumer waits while the background flush is in flight");

        allowWrite.countDown();
        assertTrue(
                completed.await(10, TimeUnit.SECONDS),
                "after a failed flush the waiting consumer wakes, requests a retry, and resumes once it succeeds");
        bounded.flushNow();
        assertEquals(Set.of("trip-1", "trip-2", "trip-3"), repository.written);
    }

    @Test
    void countsUpdatesBeforeAndAfterTheDatabaseDedup() {
        sink.accept("feed", entity(1, 3));

        assertEquals(1.0, liveCount(Kind.TRIP_UPDATE, Stage.BEFORE_DB));
        assertEquals(3.0, liveCount(Kind.STOP_TIME_UPDATE, Stage.BEFORE_DB));
        assertEquals(1.0, liveCount(Kind.TRIP_UPDATE, Stage.AFTER_DB));
        assertEquals(3.0, liveCount(Kind.STOP_TIME_UPDATE, Stage.AFTER_DB));
    }

    @Test
    void countsOnlyTheUpdatesThatSurviveTheDatabaseDedup() {
        var droppingSink = new GtfsTripUpdateSink(
                repository,
                new TripUpdateBatchMapper(new StopSequenceResolver(), new EffectiveDelayResolver(), keys -> Map.of()),
                new DatabaseDeduplicationService(null) {
                    @Override
                    public TripUpdateDto cleanState(TripUpdateDto entity) {
                        return null;
                    }
                },
                new GtfsSinkMetrics(new SimpleMeterRegistry()),
                liveMetrics,
                true,
                20_000,
                200_000,
                2_000,
                100_000);

        droppingSink.accept("feed", entity(1, 2));

        assertEquals(1.0, liveCount(Kind.TRIP_UPDATE, Stage.BEFORE_DB));
        assertEquals(2.0, liveCount(Kind.STOP_TIME_UPDATE, Stage.BEFORE_DB));
        assertEquals(
                0.0,
                liveCount(Kind.TRIP_UPDATE, Stage.AFTER_DB),
                "a fully duplicate update is dropped before buffering");
        assertEquals(0.0, liveCount(Kind.STOP_TIME_UPDATE, Stage.AFTER_DB));
    }

    private double liveCount(Kind kind, Stage stage) {
        var counter = liveRegistry
                .find("gtfs.live.updates")
                .tag("feed", "feed")
                .tag("kind", kind.name().toLowerCase(Locale.ROOT))
                .tag("stage", stage.name().toLowerCase(Locale.ROOT))
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static FeedEntityWithMetadata entity(long id) {
        return entity(id, 1, 1_700_000_000L + id);
    }

    private static FeedEntityWithMetadata entity(long id, int stopCount) {
        return entity(id, stopCount, 1_700_000_000L + id);
    }

    private static FeedEntityWithMetadata entity(long id, int stopCount, long feedTs) {
        var tripUpdate = GtfsRealtime.TripUpdate.newBuilder()
                .setTrip(GtfsRealtime.TripDescriptor.newBuilder()
                        .setTripId("trip-" + id)
                        .setRouteId("route")
                        .setStartDate("20261026")
                        .setStartTime("12:00:00"));
        for (var sequence = 1; sequence <= stopCount; sequence++) {
            tripUpdate.addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                    .setStopSequence(sequence)
                    .setStopId("stop-" + sequence));
        }
        var entity = GtfsRealtime.FeedEntity.newBuilder()
                .setId("entity-" + id)
                .setTripUpdate(tripUpdate)
                .build();
        return new FeedEntityWithMetadata(entity, 0, Instant.ofEpochSecond(feedTs));
    }

    private static final class FakeRepository extends TripUpdateRepository {

        private Set<String> rejectedFeeds = Set.of();

        private boolean transientFailure;

        /// Writes carrying more descriptors than this fail with a query-timeout cancel; 0 disables.
        private int timeoutAboveUpdates;

        /// Delivers the query-timeout cancel as a batch next-exception instead of a direct cause.
        private boolean timeoutAsNextException;

        /// Writes carrying one of these trip ids fail with a query-timeout cancel.
        private final Set<String> timeoutTrips = ConcurrentHashMap.newKeySet();

        private final List<Integer> writeAttempts = new ArrayList<>();

        private final AtomicInteger failuresAfterGate = new AtomicInteger();

        private final Set<String> written = ConcurrentHashMap.newKeySet();

        private final List<Integer> descriptorChunks = new ArrayList<>();

        private final List<Integer> stopTimeChunks = new ArrayList<>();

        private volatile CountDownLatch writeEntered;

        private volatile CountDownLatch allowWrite;

        private FakeRepository() {
            super(null);
        }

        private void failNextWritesAfterGate(int count) {
            failuresAfterGate.set(count);
        }

        @Override
        public FlushTimings write(TripUpdateRows rows) {
            if (transientFailure) {
                throw new PersistenceException(new SQLException("connection reset", "08006"));
            }
            writeAttempts.add(rows.descriptors().size());
            var timesOut = (timeoutAboveUpdates > 0 && rows.descriptors().size() > timeoutAboveUpdates)
                    || rows.descriptors().stream().anyMatch(descriptor -> timeoutTrips.contains(descriptor.tripId()));
            if (timesOut) {
                if (timeoutAsNextException) {
                    var batch = new BatchUpdateException("batch entry aborted", new int[0]);
                    batch.setNextException(new SQLException("canceling statement due to user request", "57014"));
                    throw new PersistenceException(batch);
                }
                throw new PersistenceException(new SQLException("canceling statement due to user request", "57014"));
            }
            var containsRejectedFeed =
                    rows.descriptors().stream().anyMatch(descriptor -> rejectedFeeds.contains(descriptor.feedId()));
            if (containsRejectedFeed) {
                throw new PersistenceException(new SQLException("invalid input value for enum feed_id_enum", "22P02"));
            }
            var entered = writeEntered;
            if (entered != null) {
                writeEntered = null;
                entered.countDown();
            }
            var gate = allowWrite;
            if (gate != null) {
                try {
                    if (!gate.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for the test to release the fake write");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted waiting to release the fake write", e);
                }
            }
            if (failuresAfterGate.getAndUpdate(remaining -> remaining > 0 ? remaining - 1 : 0) > 0) {
                throw new PersistenceException(new SQLException("connection reset", "08006"));
            }
            descriptorChunks.add(rows.descriptors().size());
            stopTimeChunks.add(rows.historyStopTimes().size());
            rows.descriptors().forEach(descriptor -> written.add(descriptor.tripId()));
            return new FlushTimings(0, 0, 0, 0, 0);
        }
    }

    private static final class PassthroughDeduplication extends DatabaseDeduplicationService {

        private PassthroughDeduplication() {
            super(null);
        }

        @Override
        public TripUpdateDto cleanState(TripUpdateDto entity) {
            return entity;
        }
    }
}
