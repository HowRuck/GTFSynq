package org.example.gtfsynq.store.service;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.model.FeedEntityWithMetadata;
import org.example.gtfsynq.shared.model.dto.TripUpdateDto;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Kind;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Stage;
import org.example.gtfsynq.shared.util.GracefulShutdown;
import org.example.gtfsynq.store.adapter.outbound.clickhouse.ClickHouseTripUpdateWriter;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateBatchMapper;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRepository;
import org.example.gtfsynq.store.service.metrics.GtfsSinkMetrics;

/// Buffers GTFS TripUpdate writes and flushes them to the database in batches.
///
/// This sink is intended for high-throughput ingestion where individual message writes would be
/// too expensive. Incoming updates are deduplicated upstream, so the buffer only holds changed
/// data. On flush, the drained batch is shaped into per-table rows by {@link TripUpdateBatchMapper}
/// and handed to {@link TripUpdateRepository} for persistence.
///
/// Locking discipline: {@code bufferLock} guards the buffer, its stop-row count
/// and the space-available condition, and is never held during database I/O. When
/// the buffer is at its cap the accepting consumer waits on that condition for a
/// flush to free space instead of growing the buffer. Concurrent flushes
/// (scheduled vs. early) are serialized by {@code flushLock} instead.
@Singleton
@Slf4j
public class GtfsTripUpdateSink {

    private static final Duration RETRY_BACKOFF = Duration.ofSeconds(1);

    /// PostgreSQL SQL state for a statement cancelled at its query timeout (query_canceled).
    private static final String QUERY_CANCELED_SQL_STATE = "57014";

    private final TripUpdateRepository tripUpdateRepository;
    private final TripUpdateBatchMapper batchMapper;
    private final ClickHouseTripUpdateWriter clickHouseWriter;

    private final ReentrantLock bufferLock = new ReentrantLock();
    private final Condition spaceAvailable = bufferLock.newCondition();
    private final List<TripUpdateDto> buffer = new ArrayList<>();

    /// Stop-time rows currently held in {@link #buffer}. Guarded by {@code bufferLock}.
    private long bufferedStopRows;

    private final ReentrantLock flushLock = new ReentrantLock();

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    /// Set when a background flush has been requested. The background worker drains
    /// this flag in a loop so a request made while a flush is finishing is not lost.
    private final AtomicBoolean backgroundFlushRequested = new AtomicBoolean();

    /// Guards against running more than one background flush worker at a time.
    private final AtomicBoolean backgroundFlushRunning = new AtomicBoolean();

    /// Set while the buffer is above its limit, so the overflow is logged once per episode.
    private final AtomicBoolean limitExceededReported = new AtomicBoolean();

    private final DatabaseDeduplicationService deduplicationService;
    private final GtfsSinkMetrics metrics;
    private final LiveUpdateMetrics liveMetrics;

    private final boolean enabled;

    /// Hard cap on buffered updates. Reaching it triggers an early flush; an
    /// accepting consumer waits for space rather than exceeding it.
    private final int maxBufferSize;

    /// Hard cap on buffered stop-time rows. Reaching it triggers an early flush;
    /// an accepting consumer waits for space rather than exceeding it.
    private final int maxBufferStopRows;

    /// Maximum updates mapped and written in one chunk of a flush.
    private final int flushChunkMaxUpdates;

    /// Maximum stop-time rows mapped and written in one chunk of a flush.
    private final int flushChunkMaxStopRows;

    @Inject
    public GtfsTripUpdateSink(
            TripUpdateRepository tripUpdateRepository,
            TripUpdateBatchMapper batchMapper,
            ClickHouseTripUpdateWriter clickHouseWriter,
            DatabaseDeduplicationService deduplicationService,
            GtfsSinkMetrics metrics,
            LiveUpdateMetrics liveMetrics,
            @ConfigProperty(name = "gtfsynq.sink.enabled", defaultValue = "true") boolean enabled,
            @ConfigProperty(name = "gtfsynq.sink.max-buffer-size", defaultValue = "20000") int maxBufferSize,
            @ConfigProperty(name = "gtfsynq.sink.max-buffer-stop-rows", defaultValue = "200000") int maxBufferStopRows,
            @ConfigProperty(name = "gtfsynq.sink.flush-chunk-max-updates", defaultValue = "2000")
                    int flushChunkMaxUpdates,
            @ConfigProperty(name = "gtfsynq.sink.flush-chunk-max-stop-rows", defaultValue = "100000")
                    int flushChunkMaxStopRows) {
        this.tripUpdateRepository = tripUpdateRepository;
        this.batchMapper = batchMapper;
        this.clickHouseWriter = clickHouseWriter;
        this.deduplicationService = deduplicationService;
        this.metrics = metrics;
        this.liveMetrics = liveMetrics;
        this.enabled = enabled;
        this.maxBufferSize = Math.max(1, maxBufferSize);
        this.maxBufferStopRows = Math.max(1, maxBufferStopRows);
        this.flushChunkMaxUpdates = Math.max(1, flushChunkMaxUpdates);
        this.flushChunkMaxStopRows = Math.max(1, flushChunkMaxStopRows);
    }

    /// Accepts a feed entity and buffers it for later batch persistence.
    ///
    /// The Kafka record is acknowledged as soon as this method returns; the buffer is in-memory
    /// only. Deferred acknowledgement was removed because a stuck acknowledgement killed the
    /// consumer channel. When the buffer is at its hard cap, this method waits for a background
    /// flush to free space, applying backpressure to the consumer rather than growing the heap.
    /// A failed write requeues its batch and wakes this wait, so it retries until a write
    /// succeeds instead of sleeping forever.
    ///
    /// @param feedId feed identifier from Kafka key
    /// @param entityWithMeta decoded GTFS-RT feed entity with metadata
    public void accept(String feedId, FeedEntityWithMetadata entityWithMeta) {
        var entity = entityWithMeta.entity();

        if (!enabled || entity == null || !entity.hasTripUpdate()) {
            return;
        }

        var rawUpdateDto = TripUpdateDto.fromEntity(entity, feedId, entityWithMeta.feedTs());
        if (rawUpdateDto == null) {
            return;
        }

        liveMetrics.record(feedId, Kind.TRIP_UPDATE, Stage.BEFORE_DB, 1);
        liveMetrics.record(
                feedId,
                Kind.STOP_TIME_UPDATE,
                Stage.BEFORE_DB,
                rawUpdateDto.stopTimeUpdates().size());

        var cleanedUpdate = deduplicationService.cleanState(rawUpdateDto);
        if (cleanedUpdate == null) {
            metrics.recordDroppedDuplicate();
            return;
        }

        liveMetrics.record(feedId, Kind.TRIP_UPDATE, Stage.AFTER_DB, 1);
        liveMetrics.record(
                feedId,
                Kind.STOP_TIME_UPDATE,
                Stage.AFTER_DB,
                cleanedUpdate.stopTimeUpdates().size());

        var stopRows = cleanedUpdate.stopTimeUpdates().size();
        var bufferedSize = 0;
        var bufferedRows = 0L;
        var overLimit = false;
        bufferLock.lock();
        try {
            while (!buffer.isEmpty()
                    && (buffer.size() >= maxBufferSize || bufferedStopRows + stopRows > maxBufferStopRows)) {
                requestBackgroundFlush();
                try {
                    spaceAvailable.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting for sink buffer space", e);
                }
            }
            buffer.add(cleanedUpdate);
            bufferedStopRows += stopRows;
            bufferedSize = buffer.size();
            bufferedRows = bufferedStopRows;
            overLimit = bufferedSize >= maxBufferSize || bufferedRows >= maxBufferStopRows;
        } finally {
            bufferLock.unlock();
        }

        log.debug(
                "Buffered TripUpdate entity={} feed={} bufferSize={} bufferedStopRows={}",
                cleanedUpdate.tripDescriptor() != null
                        ? cleanedUpdate.tripDescriptor().entityId()
                        : null,
                feedId,
                bufferedSize,
                bufferedRows);

        // Backpressure: drain the buffer when it reaches either hard cap. The flush runs in the
        // background rather than on the consumer thread: an 18-second flush there delayed the batch
        // acknowledgement past the connector's 60-second threshold and killed the channel. The
        // consumer blocks in accept() only while the buffer is full, waiting for this background
        // flush to free space. The log line reports the episode, not each record: while the buffer
        // stays at its cap every record would otherwise write one line.
        if (overLimit) {
            if (limitExceededReported.compareAndSet(false, true)) {
                log.info(
                        "Buffer reached {} buffered updates and {} stop-time rows (limits {}/{}), flushing early",
                        bufferedSize,
                        bufferedRows,
                        maxBufferSize,
                        maxBufferStopRows);
            }
            requestBackgroundFlush();
        }
    }

    /// Flushes the current buffer on a schedule.
    @Scheduled(every = "{gtfsynq.sink.flush-interval}")
    public void scheduledFlush() {
        if (!enabled) {
            return;
        }

        flush();
    }

    /// Flushes any buffered updates immediately.
    public void flushNow() {
        if (!enabled) {
            return;
        }

        log.info("Manual flush requested for {} buffered TripUpdate records", buffer.size());
        flush();
    }

    /// Drains the buffer and persists the drained batch. A failed batch is
    /// re-queued at the head of the buffer so it is retried on the next flush,
    /// matching the previous behavior where the buffer was only cleared after
    /// a successful write.
    ///
    /// Each chunk uses its own pooled connection and transaction. A failed chunk rolls back as a
    /// unit and is retried; earlier successful chunks stay committed (the upserts are idempotent).
    ///
    /// {@code flushLock} is taken before the drain so that a drain and its
    /// write stay atomic with respect to other flushes. This preserves
    /// write ordering: without it, a slow flush could lose the race and write an
    /// older drained batch after a newer one, letting stale rows win the
    /// upsert on the hot/meta tables. Producers contend on {@code bufferLock}
    /// only to add to the buffer or to wait for space when it is at its cap.
    private void flush() {
        flushLock.lock();
        try {
            var batch = drain();
            if (batch.isEmpty()) {
                return;
            }

            try {
                flushBatch(batch);
            } catch (RuntimeException e) {
                handleFailure(batch, e);
            }
        } finally {
            flushLock.unlock();
            // Also wake waiters after a failed flush: they re-request a flush and surface the
            // failure to the next retry instead of sleeping forever with a full buffer.
            signalSpaceAvailable();
        }
    }

    /// Handles a failed flush.
    ///
    /// A data error is a property of one update, not of the batch: the database refuses a value
    /// the update carries, such as a feed id that is not in the feed enum. Requeueing the whole
    /// batch then wedges ingestion, because every later flush retries the same rejected update and
    /// no other update is ever written. Those failures are isolated one update at a time, so the
    /// rest of the batch is written and only the offending updates are dropped.
    ///
    /// Every other failure (connection loss, deadlock, disk full) is not attributable to an
    /// update, so the batch is requeued and retried as a whole.
    ///
    /// A write that exceeds its time budget is a property of the batch's size, not of any one
    /// update: the batch is halved and each half retried with a fresh budget, recursively, so
    /// one oversized write can no longer wedge ingestion forever. Only a single update that
    /// alone exceeds the budget falls through to the requeue path above.
    private void handleFailure(List<TripUpdateDto> batch, RuntimeException failure) {
        if (isTimeout(failure) && batch.size() > 1) {
            retryHalves(batch);
            return;
        }
        if (!isRejectedByDatabase(failure)) {
            requeue(batch);
            throw failure;
        }

        var rejected = 0;
        RuntimeException firstFailure = null;
        for (var update : batch) {
            try {
                flushBatch(List.of(update));
            } catch (RuntimeException e) {
                rejected++;
                if (firstFailure == null) {
                    firstFailure = e;
                }
            }
        }

        metrics.recordDroppedRejected(rejected);
        if (firstFailure != null) {
            log.error(
                    "Dropped {} of {} buffered updates the database rejected; the rest were written",
                    rejected,
                    batch.size(),
                    firstFailure);
        }
    }

    /// Retries a timed-out batch as two halves, each written with its own fresh time budget.
    ///
    /// A half that fails again goes back through {@link #handleFailure}: a data error is
    /// isolated per update, another timeout is halved again, and anything else is requeued for
    /// the next flush. Nothing is rethrown from here - the updates that could be written are
    /// written, and whatever could not sits requeued at the head of the buffer for the next
    /// flush instead of failing this one.
    private void retryHalves(List<TripUpdateDto> batch) {
        var mid = batch.size() / 2;
        var halves = List.of(batch.subList(0, mid), batch.subList(mid, batch.size()));
        RuntimeException firstFailure = null;
        for (var half : halves) {
            try {
                flushBatch(half);
            } catch (RuntimeException e) {
                if (firstFailure == null) {
                    firstFailure = e;
                }
                try {
                    handleFailure(half, e);
                } catch (RuntimeException requeued) {
                    // Requeued for the next flush; the other half still gets its chance.
                    log.debug("A half of a timed-out write was requeued for the next flush", requeued);
                }
            }
        }
        metrics.recordSplitWrite();
        log.warn(
                "Write of {} updates exceeded its time budget; retried as halves of {} and {} updates",
                batch.size(),
                halves.getFirst().size(),
                halves.getLast().size(),
                firstFailure);
    }

    /// Whether the failure is the database refusing a value, as opposed to an infrastructure fault.
    private static boolean isRejectedByDatabase(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                for (var current = sql; current != null; current = current.getNextException()) {
                    if (isDataSqlState(current.getSQLState())) {
                        return true;
                    }
                }
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /// Whether the failure is the write exceeding its time budget: the driver cancelling a
    /// running statement at the query timeout ({@link #QUERY_CANCELED_SQL_STATE}) or the budget
    /// expiring before a statement could start ({@link SQLTimeoutException}), walked through
    /// cause and next-exception chains like {@link #isRejectedByDatabase} does.
    private static boolean isTimeout(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                for (var current = sql; current != null; current = current.getNextException()) {
                    if (current instanceof SQLTimeoutException
                            || QUERY_CANCELED_SQL_STATE.equals(current.getSQLState())) {
                        return true;
                    }
                }
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /// SQL states that mean "this value is not acceptable": data exceptions (22xxx), integrity
    /// constraint violations (23xxx) and cardinality violations (21xxx).
    private static boolean isDataSqlState(String sqlState) {
        return sqlState != null
                && (sqlState.startsWith("22") || sqlState.startsWith("23") || sqlState.startsWith("21"));
    }

    /// Runs flushes off the consumer thread, coalescing concurrent requests.
    private void requestBackgroundFlush() {
        backgroundFlushRequested.set(true);
        startBackgroundFlushIfIdle();
    }

    private void startBackgroundFlushIfIdle() {
        if (!backgroundFlushRunning.compareAndSet(false, true)) {
            return;
        }
        CompletableFuture.runAsync(
                () -> {
                    try {
                        while (backgroundFlushRequested.getAndSet(false)) {
                            try {
                                flush();
                            } catch (RuntimeException e) {
                                log.warn("Background flush failed; the batch will be retried", e);
                                if (!pauseBeforeRetry()) {
                                    return;
                                }
                            }
                        }
                    } finally {
                        backgroundFlushRunning.set(false);
                        if (backgroundFlushRequested.get()) {
                            startBackgroundFlushIfIdle();
                        }
                    }
                },
                executor);
    }

    /// Spaces retries after a failed background flush so a fast connection error does not spin.
    private static boolean pauseBeforeRetry() {
        try {
            Thread.sleep(RETRY_BACKOFF);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /// Wakes consumers waiting for space in {@code accept()} after a flush freed it.
    private void signalSpaceAvailable() {
        bufferLock.lock();
        try {
            spaceAvailable.signalAll();
        } finally {
            bufferLock.unlock();
        }
    }

    void shutdown(@Observes ShutdownEvent event) {
        GracefulShutdown.shutdown(executor);
    }

    /// Swaps the buffer contents into a private batch under the buffer lock.
    /// The lock is released before any database work happens.
    private List<TripUpdateDto> drain() {
        bufferLock.lock();
        try {
            if (buffer.isEmpty()) {
                return List.of();
            }
            var batch = new ArrayList<>(buffer);
            buffer.clear();
            bufferedStopRows = 0;
            limitExceededReported.set(false);
            return batch;
        } finally {
            bufferLock.unlock();
        }
    }

    private void requeue(List<TripUpdateDto> batch) {
        bufferLock.lock();
        try {
            buffer.addAll(0, batch);
            for (var update : batch) {
                bufferedStopRows += update.stopTimeUpdates().size();
            }
        } finally {
            bufferLock.unlock();
        }
    }

    private void flushBatch(List<TripUpdateDto> batch) {
        var methodStart = System.nanoTime();
        var chunks = chunks(batch);
        var mapNanos = 0L;
        var descriptorsNanos = 0L;
        var stopTimesNanos = 0L;
        var hotTripRowsNanos = 0L;
        var hotStopTimesNanos = 0L;
        var descriptorCount = 0;
        var stopTimeCount = 0;

        for (var chunk : chunks) {
            var mapStart = System.nanoTime();
            var rows = batchMapper.map(chunk);
            mapNanos += System.nanoTime() - mapStart;

            metrics.recordDelaySources(rows.historyStopTimes());
            descriptorCount += rows.descriptors().size();
            stopTimeCount += rows.historyStopTimes().size();

            // One shared-connection transaction for descriptors, history, hot rows, and derived rows.
            var timings = tripUpdateRepository.write(rows);
            // A/B test: mirror the same chunk into ClickHouse after the PostgreSQL commit.
            // Best-effort inside the writer; PostgreSQL stays the system of record.
            clickHouseWriter.write(rows);
            descriptorsNanos += timings.descriptorsNanos();
            stopTimesNanos += timings.stopTimesNanos();
            hotTripRowsNanos += timings.hotTripRowsNanos();
            hotStopTimesNanos += timings.hotStopTimesNanos();
        }

        metrics.recordMap(mapNanos);
        metrics.recordEntities(descriptorCount, stopTimeCount);
        metrics.recordDescriptors(descriptorsNanos);
        metrics.recordStopTimes(stopTimesNanos);
        metrics.recordHotTrips(hotTripRowsNanos);
        metrics.recordHotStopTimes(hotStopTimesNanos);

        var totalNanos = System.nanoTime() - methodStart;
        metrics.recordTotal(totalNanos);

        log.info(
                "Flushed {} updates in {} chunks ({} descriptor upserts, {} stop-time rows) in {}ms (map={}ms,"
                        + " descriptors={}ms, stop-times={}ms, hot-trips={}ms, hot-stops={}ms)",
                batch.size(),
                chunks.size(),
                descriptorCount,
                stopTimeCount,
                totalNanos / 1_000_000,
                mapNanos / 1_000_000,
                descriptorsNanos / 1_000_000,
                stopTimesNanos / 1_000_000,
                hotTripRowsNanos / 1_000_000,
                hotStopTimesNanos / 1_000_000);
    }

    /// Splits a drained batch into bounded chunks so the mapper and repository hold
    /// only one chunk's rows at a time. All updates of one trip stay in the same
    /// chunk, because the mapper collapses rows per conflict key ("latest wins");
    /// letting one trip span two chunks would let an older feed timestamp in the
    /// later chunk overwrite the newer row. A chunk can therefore exceed the limits
    /// only when a single trip alone does.
    private List<List<TripUpdateDto>> chunks(List<TripUpdateDto> batch) {
        var byTrip = new LinkedHashMap<Object, List<TripUpdateDto>>();
        for (var update : batch) {
            byTrip.computeIfAbsent(tripGroupKey(update), key -> new ArrayList<>())
                    .add(update);
        }

        var chunks = new ArrayList<List<TripUpdateDto>>();
        var current = new ArrayList<TripUpdateDto>();
        var currentStopRows = 0;
        for (var group : byTrip.values()) {
            var groupStopRows = 0;
            for (var update : group) {
                groupStopRows += update.stopTimeUpdates().size();
            }
            if (!current.isEmpty()
                    && (current.size() + group.size() > flushChunkMaxUpdates
                            || currentStopRows + groupStopRows > flushChunkMaxStopRows)) {
                chunks.add(current);
                current = new ArrayList<>();
                currentStopRows = 0;
            }
            current.addAll(group);
            currentStopRows += groupStopRows;
        }
        if (!current.isEmpty()) {
            chunks.add(current);
        }
        return chunks;
    }

    /// The conflict-key identity of the rows an update contributes: its descriptor
    /// id, or the trip key its stop-time rows carry when a descriptor was
    /// deduplicated away. An update that carries neither contributes no rows and
    /// needs no shared grouping.
    private static Object tripGroupKey(TripUpdateDto update) {
        var descriptor = update.tripDescriptor();
        if (descriptor != null) {
            return descriptor.id();
        }
        var rows = update.stopTimeUpdates();
        if (!rows.isEmpty()) {
            return rows.getFirst().tripKey();
        }
        return new Object();
    }
}
