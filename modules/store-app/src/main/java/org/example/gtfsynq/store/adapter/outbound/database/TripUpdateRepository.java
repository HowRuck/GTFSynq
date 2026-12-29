package org.example.gtfsynq.store.adapter.outbound.database;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.model.dto.TripDescriptorDto;
import org.example.gtfsynq.shared.model.dto.TripStopTimeUpdateDto;

/// High-throughput persistence for GTFS-RT TripUpdate entities.
///
/// This class executes pre-shaped batches and does no row-shaping of its own; the "latest wins"
/// collapsing required by the batch rewrite is applied upstream by {@link TripUpdateBatchMapper}.
@ApplicationScoped
public class TripUpdateRepository {

    private static final int BATCH_SIZE = 5000;

    private static final Duration DEFAULT_WRITE_TIMEOUT = Duration.ofSeconds(120);

    private static final String UPSERT_TRIP_DESCRIPTORS_SQL = """
        INSERT INTO rt_trip_updates_meta (
            entity_id,
            feed_id,
            id,
            trip_id,
            route_id,
            start_date,
            start_time,
            start_time_overflow_days,
            feed_ts
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (id) DO UPDATE SET
            entity_id = EXCLUDED.entity_id,
            feed_id = EXCLUDED.feed_id,
            trip_id = EXCLUDED.trip_id,
            route_id = EXCLUDED.route_id,
            start_date = EXCLUDED.start_date,
            start_time = EXCLUDED.start_time,
            start_time_overflow_days = EXCLUDED.start_time_overflow_days,
            feed_ts = EXCLUDED.feed_ts
        """;

    /// Duplicate probe for the history append, kept as its own constant so a test can EXPLAIN it.
    ///
    /// The row-comparison form is load-bearing. Written as three separate equality conditions,
    /// the planner may serve the probe from the hypertable's time-column index and filter the
    /// tens of thousands of rows that share one poll's feed_ts - seen on production at ~56,000
    /// rows filtered and ~10 ms per probe, which pushed every flush past its write budget and
    /// wedged ingestion. A row comparison can only be served by an index whose leading columns
    /// match the row's, which here is the primary key, so the probe is one index lookup.
    static final String HISTORY_ROW_PROBE_SQL = """
        SELECT 1 FROM rt_stop_time_updates_ht
        WHERE (trip_update_id, feed_ts, stop_sequence) = (?, ?, ?)\
        """;

    /// History append. The NOT EXISTS pre-filter keeps re-delivered or unchanged stop-time rows
    /// out of the WAL entirely: a plain INSERT ... ON CONFLICT DO NOTHING still WAL-logs the tuple
    /// speculatively before the conflict is detected, and this hypertable is the largest WAL
    /// contributor. ON CONFLICT stays as a backstop against concurrent writers.
    private static final String APPEND_STOP_TIME_UPDATES_SQL = """
        INSERT INTO rt_stop_time_updates_ht (
            trip_update_id,
            feed_id,
            feed_ts,
            stop_sequence,
            stop_id,
            arrival_time,
            arrival_delay,
            scheduled_arrival_time,
            departure_time,
            departure_delay,
            scheduled_departure_time,
            schedule_relationship,
            assigned_stop_id,
            delay_seconds,
            effective_arrival_time,
            effective_departure_time,
            effective_arrival_delay,
            effective_departure_delay
        )
        SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
        WHERE NOT EXISTS (
            %s
        )
        ON CONFLICT (trip_update_id, feed_ts, stop_sequence) DO NOTHING
        """.formatted(HISTORY_ROW_PROBE_SQL);

    private static final String UPSERT_HOT_TRIPS_SQL = """
        INSERT INTO rt_trip_updates_hot (
            trip_update_id,
            feed_id,
            feed_ts
        ) VALUES (?, ?, ?)
        ON CONFLICT (trip_update_id) DO UPDATE SET
            feed_id = EXCLUDED.feed_id,
            feed_ts = EXCLUDED.feed_ts,
            last_seen_at = NOW()
        """;

    private static final String UPSERT_HOT_STOP_TIME_UPDATES_SQL = """
        INSERT INTO rt_stop_time_updates_hot (
            trip_update_id,
            feed_id,
            feed_ts,
            stop_sequence,
            stop_id,
            arrival_time,
            arrival_delay,
            scheduled_arrival_time,
            departure_time,
            departure_delay,
            scheduled_departure_time,
            schedule_relationship,
            assigned_stop_id,
            delay_seconds,
            effective_arrival_time,
            effective_departure_time,
            effective_arrival_delay,
            effective_departure_delay
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (trip_update_id, stop_sequence) DO UPDATE SET
            feed_id = EXCLUDED.feed_id,
            feed_ts = EXCLUDED.feed_ts,
            stop_id = EXCLUDED.stop_id,
            arrival_time = EXCLUDED.arrival_time,
            arrival_delay = EXCLUDED.arrival_delay,
            scheduled_arrival_time = EXCLUDED.scheduled_arrival_time,
            departure_time = EXCLUDED.departure_time,
            departure_delay = EXCLUDED.departure_delay,
            scheduled_departure_time = EXCLUDED.scheduled_departure_time,
            schedule_relationship = EXCLUDED.schedule_relationship,
            assigned_stop_id = EXCLUDED.assigned_stop_id,
            delay_seconds = EXCLUDED.delay_seconds,
            effective_arrival_time = EXCLUDED.effective_arrival_time,
            effective_departure_time = EXCLUDED.effective_departure_time,
            effective_arrival_delay = EXCLUDED.effective_arrival_delay,
            effective_departure_delay = EXCLUDED.effective_departure_delay,
            last_seen_at = NOW()
        """;

    /// Current descriptor key for each hot trip, read by the station board instead of probing the
    /// descriptor history once per static stop-time row. Written after the hot parent exists so
    /// the foreign key holds; retention removes the mapping through the parent's delete cascade.
    private static final String UPSERT_LIVE_KEYS_SQL = """
        INSERT INTO rt_trip_live_key (
            trip_update_id,
            feed_id,
            trip_id,
            start_date,
            updated_at
        )
        SELECT h.trip_update_id,
               m.feed_id,
               m.trip_id,
               m.start_date,
               NOW()
        FROM rt_trip_updates_hot h
        JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
        WHERE h.trip_update_id = ANY(?::bigint[])
        ON CONFLICT (trip_update_id) DO UPDATE SET
            feed_id = EXCLUDED.feed_id,
            trip_id = EXCLUDED.trip_id,
            start_date = EXCLUDED.start_date,
            updated_at = NOW()
        """;

    /// Upserts the route resolution of the trips this batch touched: the effective route id, route
    /// type and agency name each hot row would otherwise resolve at read time through
    /// COALESCE(t.route_id, m.route_id) and COALESCE(r.agency_id, ''), expressions no index can
    /// serve. The api-app filters the live trip list on these plain columns instead (see the
    /// rt_trip_route_resolution migration for the full reasoning).
    ///
    /// Kept identical to the expressions the api-app used to apply at read time, so moving the
    /// derivation to write time cannot change which trips a filter matches. There is no delete
    /// pair: every hot row resolves to exactly one row, the primary-key conflict refreshes it, and
    /// deleting the hot parent during retention removes it through the foreign-key cascade.
    private static final String UPSERT_ROUTE_RESOLUTION_SQL = """
        INSERT INTO rt_trip_route_resolution (
            trip_update_id,
            feed_id,
            effective_route_id,
            route_type,
            agency_name,
            resolved_at
        )
        SELECT h.trip_update_id,
               h.feed_id,
               COALESCE(t.route_id, m.route_id),
               r.route_type,
               a.agency_name,
               NOW()
        FROM rt_trip_updates_hot h
        JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
        LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
        LEFT JOIN static_routes r
               ON r.feed_id = h.feed_id AND r.route_id = COALESCE(t.route_id, m.route_id)
        LEFT JOIN static_agency a
               ON a.feed_id = h.feed_id AND a.agency_id = COALESCE(r.agency_id, '')
        WHERE h.trip_update_id = ANY(?::bigint[])
        ON CONFLICT (trip_update_id) DO UPDATE SET
            feed_id = EXCLUDED.feed_id,
            effective_route_id = EXCLUDED.effective_route_id,
            route_type = EXCLUDED.route_type,
            agency_name = EXCLUDED.agency_name,
            resolved_at = NOW()
        """;

    /// When a stop's event happens, for the hot stop rows aliased {@code s}: the time the sink
    /// stored (the published one, else the static plan shifted by the delay), then the feed's own
    /// scheduled columns. {@code NULL} means the row says nothing about time.
    ///
    /// Kept identical to the expression the api-app used to apply at read time, so moving the
    /// derivation to write time cannot change which stop counts as reached.
    private static final String STOP_EVENT_TIME = """
        COALESCE(
            s.effective_arrival_time,
            s.effective_departure_time,
            s.arrival_time,
            s.departure_time,
            s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
            s.scheduled_departure_time + make_interval(secs => s.departure_delay),
            s.scheduled_arrival_time,
            s.scheduled_departure_time)\
        """;

    /// Drops the latest-stop rows for the trips this batch touched. Paired with
    /// {@link #INSERT_LATEST_STOPS_SQL} as a delete-then-insert so that a trip which no longer has
    /// any reached stop - every stop sequence invalidated by a newer static revision - loses its
    /// marker instead of keeping a stale one.
    private static final String DELETE_LATEST_STOPS_SQL = """
        DELETE FROM rt_trip_latest_stop
        WHERE trip_update_id = ANY(?::bigint[])
        """;

    /// Rebuilds the latest reached stop for the trips this batch touched, so the live map reads one
    /// row per trip instead of re-deriving it on every refresh.
    ///
    /// The two derived values match what the marker query used to compute per request:
    /// - {@code stop_time} is the reached stop's event time;
    /// - {@code delay_seconds} is that stop's own delay, else the highest stop sequence that
    /// reports a delay - the lowest sequence is often a stale value for a stop the trip has
    /// already passed.
    ///
    /// A stop sequence that no longer exists in the trip's static schedule is skipped, the same
    /// guard the read path applied: an older static revision can leave a sequence behind that the
    /// current one has dropped.
    ///
    /// The row also carries the cursor that makes this materialization time-aware:
    /// - {@code stop_sequence} is {@code NULL} while the trip has not reached its first stop yet;
    /// - {@code next_stop_time} is the earliest event time among the stops after the reached one
    /// that are still in the future, or {@code infinity} once no later stop can be reached. A
    /// scheduled job uses it to rebuild the row when its next stop comes due even if the feed
    /// publishes nothing new, because deduplication drops unchanged updates before they get here.
    private static final String INSERT_LATEST_STOPS_SQL = """
        INSERT INTO rt_trip_latest_stop (
            trip_update_id,
            feed_id,
            stop_sequence,
            stop_id,
            stop_time,
            delay_seconds,
            next_stop_time,
            updated_at
        )
        SELECT h.trip_update_id,
               h.feed_id,
               ls.stop_sequence,
               ls.stop_id,
               ls.stop_time,
               COALESCE(
                   ls.stop_delay,
                   (SELECT s.delay_seconds
                    FROM rt_stop_time_updates_hot s
                    WHERE s.trip_update_id = h.trip_update_id
                      AND s.delay_seconds IS NOT NULL
                      AND (${stop_time} IS NULL OR ${stop_time} <= now())
                    ORDER BY s.stop_sequence DESC
                    LIMIT 1)),
               COALESCE(nx.next_stop_time, 'infinity'::timestamptz),
               NOW()
        FROM rt_trip_updates_hot h
        LEFT JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
        LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
        LEFT JOIN LATERAL (
            SELECT s.stop_sequence,
                   COALESCE(s.assigned_stop_id, s.stop_id) AS stop_id,
                   ${stop_time} AS stop_time,
                   s.delay_seconds AS stop_delay
            FROM rt_stop_time_updates_hot s
            LEFT JOIN static_stop_times st
                   ON st.feed_id = s.feed_id
                  AND st.trip_id = m.trip_id
                  AND st.stop_sequence = s.stop_sequence
            WHERE s.trip_update_id = h.trip_update_id
              AND (t.trip_id IS NULL OR st.stop_sequence IS NOT NULL)
              AND (${stop_time} IS NULL OR ${stop_time} <= now())
            ORDER BY s.stop_sequence DESC
            LIMIT 1
        ) ls ON TRUE
        LEFT JOIN LATERAL (
            SELECT min(${stop_time}) AS next_stop_time
            FROM rt_stop_time_updates_hot s
            LEFT JOIN static_stop_times st
                   ON st.feed_id = s.feed_id
                  AND st.trip_id = m.trip_id
                  AND st.stop_sequence = s.stop_sequence
            WHERE s.trip_update_id = h.trip_update_id
              AND (t.trip_id IS NULL OR st.stop_sequence IS NOT NULL)
              AND ${stop_time} > now()
              AND (ls.stop_sequence IS NULL OR s.stop_sequence > ls.stop_sequence)
        ) nx ON TRUE
        WHERE h.trip_update_id = ANY(?::bigint[])
          AND (ls.stop_sequence IS NOT NULL OR nx.next_stop_time IS NOT NULL)
        ON CONFLICT (trip_update_id) DO UPDATE SET
            feed_id = EXCLUDED.feed_id,
            stop_sequence = EXCLUDED.stop_sequence,
            stop_id = EXCLUDED.stop_id,
            stop_time = EXCLUDED.stop_time,
            delay_seconds = EXCLUDED.delay_seconds,
            next_stop_time = EXCLUDED.next_stop_time,
            updated_at = NOW()
        """.replace("${stop_time}", STOP_EVENT_TIME);

    /// Drops the terminal-stop rows for the trips this batch touched. Paired with
    /// {@link #INSERT_TERMINAL_STOPS_SQL} as a delete-then-insert, mirroring the latest-stop pair,
    /// so a trip whose schedule no longer has any stop time loses its terminal row instead of
    /// keeping a stale one.
    private static final String DELETE_TERMINAL_STOPS_SQL = """
        DELETE FROM rt_trip_terminal_stop
        WHERE trip_update_id = ANY(?::bigint[])
        """;

    /// Rebuilds the terminal stop of the trips this batch touched: the final stop of the trip's
    /// static schedule and that stop's planned-time offset, so the marker query reads one row per
    /// trip instead of probing static_stop_times per hot row on every refresh.
    ///
    /// The derived values match what the marker query used to compute per request:
    /// - {@code last_stop_sequence} is the highest stop sequence of the trip's static schedule;
    /// - {@code last_stop_offset} is the terminal stop's event time as an interval since midnight
    ///   of the service day - COALESCE(arrival_time, departure_time) plus its overflow days, the
    ///   same expression the read-time lateral computed. The reader adds it to the trip's
    ///   start_date and resolves the agency timezone, which keeps that join in the read where the
    ///   agency row already is. The offset is NULL when the terminal stop publishes no time; the
    ///   row is still inserted because the sequence alone already tells a finished trip from a
    ///   running one.
    ///
    /// The descriptor join is inner on purpose: a hot row without a descriptor does not occur (the
    /// store writes both in one transaction), and without a trip id there is no schedule to find a
    /// terminal stop in - the read path treated that case as "no terminal stop" too.
    ///
    /// Only the batch write rebuilds these rows. Unlike the latest-stop cursor, the terminal stop
    /// does not depend on now(), so the scheduled advancer never refreshes it; it changes only
    /// when the trip's static schedule does, which {@link #deleteTerminalStopsByFeed(String)}
    /// handles by dropping the feed's rows for the next update to rebuild.
    private static final String INSERT_TERMINAL_STOPS_SQL = """
        INSERT INTO rt_trip_terminal_stop (
            trip_update_id,
            feed_id,
            last_stop_sequence,
            last_stop_offset,
            updated_at
        )
        SELECT h.trip_update_id,
               h.feed_id,
               term.last_stop_sequence,
               term.last_stop_offset,
               NOW()
        FROM rt_trip_updates_hot h
        JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
        CROSS JOIN LATERAL (
            SELECT st.stop_sequence AS last_stop_sequence,
                   COALESCE(st.arrival_time, st.departure_time)::interval
                       + make_interval(days => COALESCE(
                             st.arrival_time_overflow_days,
                             st.departure_time_overflow_days,
                             0)) AS last_stop_offset
            FROM static_stop_times st
            WHERE st.feed_id = h.feed_id
              AND st.trip_id = m.trip_id
            ORDER BY st.stop_sequence DESC
            LIMIT 1
        ) term
        WHERE h.trip_update_id = ANY(?::bigint[])
        ON CONFLICT (trip_update_id) DO UPDATE SET
            feed_id = EXCLUDED.feed_id,
            last_stop_sequence = EXCLUDED.last_stop_sequence,
            last_stop_offset = EXCLUDED.last_stop_offset,
            updated_at = NOW()
        """;

    /// Selects the latest-stop rows whose next stop time has come due. The rows are locked only
    /// after their parents in {@link #LOCK_DUE_TRIP_PARENTS_SQL}: the retention job deletes
    /// {@code rt_trip_updates_hot} first and its cascade then locks the latest-stop rows, so
    /// locking the child first here deadlocks with it. {@code next_stop_time < 'infinity'} also
    /// matches the partial index on the cursor column, so finished trips never enter the scan.
    private static final String SELECT_DUE_LATEST_STOPS_SQL = """
        SELECT trip_update_id
        FROM rt_trip_latest_stop
        WHERE next_stop_time <= now()
          AND next_stop_time < 'infinity'::timestamptz
        ORDER BY next_stop_time
        LIMIT ?
        """;

    /// Locks the parents of due latest-stop rows in ascending id order before any child row is
    /// touched. {@code SKIP LOCKED} leaves a row being pruned (or updated by a concurrent writer)
    /// for the next run instead of waiting for it while already holding a child lock.
    private static final String LOCK_DUE_TRIP_PARENTS_SQL = """
        SELECT trip_update_id
        FROM rt_trip_updates_hot
        WHERE trip_update_id = ANY(?::bigint[])
        ORDER BY trip_update_id
        FOR KEY SHARE SKIP LOCKED
        """;

    /// Locks the due child rows after their parents are held, matching the parent-then-child lock
    /// order of the cascade delete and keeping concurrent advancer instances off the same rows.
    private static final String LOCK_DUE_LATEST_STOPS_SQL = """
        SELECT trip_update_id
        FROM rt_trip_latest_stop
        WHERE trip_update_id = ANY(?::bigint[])
          AND next_stop_time <= now()
          AND next_stop_time < 'infinity'::timestamptz
        ORDER BY trip_update_id
        FOR UPDATE SKIP LOCKED
        """;

    /// Locks one bounded chunk of expired parents in id order, skipping rows another transaction
    /// holds, so the retention delete cannot cycle with a writer that locks parents in a
    /// different index order.
    private static final String SELECT_EXPIRED_TRIP_UPDATES_SQL = """
        SELECT trip_update_id
        FROM rt_trip_updates_hot
        WHERE last_seen_at < ?
        ORDER BY trip_update_id
        LIMIT ?
        FOR UPDATE SKIP LOCKED
        """;

    private static final String DELETE_TRIP_UPDATES_BY_IDS_SQL = """
        DELETE FROM rt_trip_updates_hot
        WHERE trip_update_id = ANY(?::bigint[])
        """;

    private static final int DESCRIPTOR_BATCH_SIZE = 5000;
    private static final int MAX_DESCRIPTOR_BATCHES_PER_RUN = 20;
    private static final Duration DESCRIPTOR_BATCH_TIMEOUT = Duration.ofSeconds(30);

    /// Locks one bounded chunk of expired descriptors in feed/time order. The batch writer upserts
    /// the descriptor before inserting its hot parent, so a concurrent write either holds this row
    /// lock and is skipped, or waits for the delete and then writes the descriptor before the parent.
    /// The hot anti-join is repeated in the delete: no foreign key enforces that read-safety guard.
    private static final String SELECT_EXPIRED_TRIP_DESCRIPTORS_SQL = """
        SELECT m.id
        FROM rt_trip_updates_meta m
        WHERE m.feed_ts < ?
          AND NOT EXISTS (
              SELECT 1
              FROM rt_trip_updates_hot h
              WHERE h.trip_update_id = m.id
          )
        ORDER BY m.feed_ts, m.id
        LIMIT ?
        FOR UPDATE OF m SKIP LOCKED
        """;

    private static final String DELETE_TRIP_DESCRIPTORS_BY_IDS_SQL = """
        DELETE FROM rt_trip_updates_meta m
        WHERE m.id = ANY(?::bigint[])
          AND NOT EXISTS (
              SELECT 1
              FROM rt_trip_updates_hot h
              WHERE h.trip_update_id = m.id
          )
        """;

    private final DataSource dataSource;
    private final Duration writeTimeout;

    @Inject
    public TripUpdateRepository(
            DataSource dataSource,
            @ConfigProperty(name = "gtfsynq.sink.write-timeout", defaultValue = "120s") Duration writeTimeout) {
        this.dataSource = dataSource;
        this.writeTimeout = writeTimeout;
    }

    /// Creates a repository with the default realtime write timeout, for callers without CDI.
    public TripUpdateRepository(DataSource dataSource) {
        this(dataSource, DEFAULT_WRITE_TIMEOUT);
    }

    /// Persists one shaped batch using a single pooled connection and transaction.
    ///
    /// The descriptor, history, hot-table, and derived-row writes commit together, so a descriptor
    /// cannot become visible without its hot parent while descriptor retention is running. When the
    /// caller already owns a transaction, this method joins it and leaves commit and rollback to the
    /// caller; otherwise it commits before returning and rolls back the whole batch on failure.
    ///
    /// @param rows the row streams to write, as produced by {@link TripUpdateBatchMapper}
    /// @return per-phase DB timings for metrics
    public FlushTimings write(TripUpdateRows rows) {
        if (rows.isEmpty()) {
            return new FlushTimings(0, 0, 0, 0, 0);
        }

        try (Connection connection = dataSource.getConnection();
                var timeout = WriteTimeout.start(connection, writeTimeout)) {
            var previousAutoCommit = connection.getAutoCommit();
            if (previousAutoCommit) {
                connection.setAutoCommit(false);
            }
            try {
                var start = System.nanoTime();
                batchUpdate(
                        connection, UPSERT_TRIP_DESCRIPTORS_SQL, rows.descriptors(), this::bindTripDescriptor, timeout);
                var descriptorsNanos = System.nanoTime() - start;

                start = System.nanoTime();
                batchUpdate(
                        connection,
                        APPEND_STOP_TIME_UPDATES_SQL,
                        rows.historyStopTimes(),
                        this::bindHistoryStopTimeUpdateParameters,
                        timeout);
                var stopTimesNanos = System.nanoTime() - start;

                start = System.nanoTime();
                batchUpdate(connection, UPSERT_HOT_TRIPS_SQL, rows.hotTripRows(), this::bindHotTripRow, timeout);
                var hotTripRowsNanos = System.nanoTime() - start;

                start = System.nanoTime();
                batchUpdate(
                        connection,
                        UPSERT_HOT_STOP_TIME_UPDATES_SQL,
                        rows.hotStopTimes(),
                        this::bindStopTimeUpdateParameters,
                        timeout);
                var hotStopTimesNanos = System.nanoTime() - start;

                start = System.nanoTime();
                refreshLatestStops(connection, rows, timeout);
                var latestStopsNanos = System.nanoTime() - start;

                if (previousAutoCommit) {
                    connection.commit();
                }
                return new FlushTimings(
                        descriptorsNanos, stopTimesNanos, hotTripRowsNanos, hotStopTimesNanos, latestStopsNanos);
            } catch (SQLException e) {
                if (previousAutoCommit) {
                    connection.rollback();
                }
                throw e;
            } catch (RuntimeException | Error e) {
                if (previousAutoCommit) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        e.addSuppressed(rollbackFailure);
                    }
                }
                throw e;
            } finally {
                if (previousAutoCommit) {
                    connection.setAutoCommit(true);
                }
            }
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    /// Rebuilds the derived rows ({@code rt_trip_live_key}, {@code rt_trip_route_resolution},
    /// {@code rt_trip_latest_stop} and {@code rt_trip_terminal_stop}) for the trips this batch touched.
    ///
    /// These statements run on the batch's own connection, so the rebuild stays in whatever
    /// transaction the caller opened and never checks out a second connection. The trips are
    /// deduplicated because a batch carries one stop row per (trip, sequence), not per trip, and
    /// the hot trip rows are included because a trip-level update can arrive without any stop-time
    /// row while still needing its derived row refreshed.
    ///
    /// @param connection the connection the batch is being written on
    /// @param rows       the batch, whose hot trip and hot stop rows name the trips to rebuild
    /// @param timeout    the write's time budget
    private void refreshLatestStops(Connection connection, TripUpdateRows rows, WriteTimeout timeout)
            throws SQLException {
        var tripUpdateIds = new LinkedHashSet<Long>();
        rows.hotStopTimes().forEach(row -> tripUpdateIds.add(row.tripKey()));
        rows.hotTripRows().forEach(row -> tripUpdateIds.add(row.tripUpdateId()));
        if (tripUpdateIds.isEmpty()) {
            return;
        }

        var ids = tripUpdateIds.toArray(Long[]::new);
        rebuildLiveKeys(connection, ids, timeout);
        rebuildRouteResolution(connection, ids, timeout);
        rebuildLatestStops(connection, ids, timeout);
        rebuildTerminalStops(connection, ids, timeout);
    }

    /// Rebuilds the latest-stop rows whose next stop time has passed.
    ///
    /// The materialization is derived against {@code now()}, so a row's reached stop goes stale
    /// when the clock crosses the event time of its next stop. Deduplication drops unchanged feed
    /// updates before they reach the database, so no write would otherwise rebuild the row and the
    /// marker would stay frozen on the stop the trip had reached when it was last written. This
    /// method advances the due cursors in one transaction. It locks the parent rows before the
    /// latest-stop rows, the same order the retention cascade delete takes, so the two jobs cannot
    /// deadlock; {@code SKIP LOCKED} keeps concurrent advancer instances off the same rows and
    /// leaves rows being pruned for the next run.
    ///
    /// @param limit the maximum number of due rows to rebuild in this call
    /// @return how many rows were advanced
    public int advanceDueLatestStops(int limit) {
        try (Connection connection = dataSource.getConnection()) {
            var previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                var due = new ArrayList<Long>();
                try (PreparedStatement select = connection.prepareStatement(SELECT_DUE_LATEST_STOPS_SQL)) {
                    select.setInt(1, limit);
                    try (var resultSet = select.executeQuery()) {
                        while (resultSet.next()) {
                            due.add(resultSet.getLong(1));
                        }
                    }
                }
                if (due.isEmpty()) {
                    connection.commit();
                    return 0;
                }

                var parentIds = queryIds(connection, LOCK_DUE_TRIP_PARENTS_SQL, due.toArray(Long[]::new));
                if (parentIds.length == 0) {
                    connection.commit();
                    return 0;
                }

                var lockedIds = queryIds(connection, LOCK_DUE_LATEST_STOPS_SQL, parentIds);
                if (lockedIds.length == 0) {
                    connection.commit();
                    return 0;
                }

                rebuildLatestStops(connection, lockedIds, WriteTimeout.UNBOUNDED);
                connection.commit();
                return lockedIds.length;
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    /// Runs an id-returning locking query, binding the id array as parameter 1.
    private Long[] queryIds(Connection connection, String sql, Long[] ids) throws SQLException {
        var array = connection.createArrayOf("bigint", ids);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, array);
            try (var resultSet = statement.executeQuery()) {
                var result = new ArrayList<Long>();
                while (resultSet.next()) {
                    result.add(resultSet.getLong(1));
                }
                return result.toArray(Long[]::new);
            }
        } finally {
            array.free();
        }
    }

    /// Upserts the current descriptor keys after their hot parents have been written. There is no
    /// delete pair: the primary-key conflict refreshes an existing mapping, and deleting the hot
    /// parent during retention removes it through the foreign-key cascade.
    private void rebuildLiveKeys(Connection connection, Long[] tripUpdateIds, WriteTimeout timeout)
            throws SQLException {
        var array = connection.createArrayOf("bigint", tripUpdateIds);
        try (PreparedStatement insert = connection.prepareStatement(UPSERT_LIVE_KEYS_SQL)) {
            insert.setArray(1, array);
            timeout.beforeExecute(insert);
            insert.executeUpdate();
        } finally {
            array.free();
        }
    }

    /// Upserts the route resolution after the hot parents and descriptors have been written, so
    /// the joins the derivation reads see this batch's own rows.
    private void rebuildRouteResolution(Connection connection, Long[] tripUpdateIds, WriteTimeout timeout)
            throws SQLException {
        var array = connection.createArrayOf("bigint", tripUpdateIds);
        try (PreparedStatement insert = connection.prepareStatement(UPSERT_ROUTE_RESOLUTION_SQL)) {
            insert.setArray(1, array);
            timeout.beforeExecute(insert);
            insert.executeUpdate();
        } finally {
            array.free();
        }
    }

    /// Deletes and re-inserts the derived rows for the given trip update ids on one connection.
    private void rebuildLatestStops(Connection connection, Long[] tripUpdateIds, WriteTimeout timeout)
            throws SQLException {
        var array = connection.createArrayOf("bigint", tripUpdateIds);
        try {
            try (PreparedStatement delete = connection.prepareStatement(DELETE_LATEST_STOPS_SQL)) {
                delete.setArray(1, array);
                timeout.beforeExecute(delete);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(INSERT_LATEST_STOPS_SQL)) {
                insert.setArray(1, array);
                timeout.beforeExecute(insert);
                insert.executeUpdate();
            }
        } finally {
            array.free();
        }
    }

    /// Deletes and re-inserts the terminal-stop rows for the given trip update ids on one
    /// connection. Called only from the batch write path: the terminal stop does not depend on
    /// now(), so the scheduled advancer never rebuilds it.
    private void rebuildTerminalStops(Connection connection, Long[] tripUpdateIds, WriteTimeout timeout)
            throws SQLException {
        var array = connection.createArrayOf("bigint", tripUpdateIds);
        try {
            try (PreparedStatement delete = connection.prepareStatement(DELETE_TERMINAL_STOPS_SQL)) {
                delete.setArray(1, array);
                timeout.beforeExecute(delete);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(INSERT_TERMINAL_STOPS_SQL)) {
                insert.setArray(1, array);
                timeout.beforeExecute(insert);
                insert.executeUpdate();
            }
        } finally {
            array.free();
        }
    }

    /// Drops the derived latest-stop rows of one feed, for when its static schedule has been
    /// replaced.
    ///
    /// Each row carries a reached stop that was validated against the static revision current at
    /// the time. A sequence the new revision no longer contains would otherwise keep a marker
    /// pointing at a stop the trip no longer visits, so the rows are dropped and rebuilt by the
    /// next update of each trip - for a live trip, its next feed poll.
    ///
    /// @param feedId the feed whose static revision was just rewritten
    /// @return how many rows were dropped
    public int deleteLatestStopsByFeed(String feedId) {
        var sql = """
            DELETE FROM rt_trip_latest_stop
            WHERE feed_id = ?
            """;

        try (Connection connection = dataSource.getConnection();
                var preparedStatement = connection.prepareStatement(sql)) {
            preparedStatement.setObject(1, feedId, Types.OTHER);
            return preparedStatement.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    /// Drops the derived terminal-stop rows of one feed, for when its static schedule has been
    /// replaced.
    ///
    /// Each row carries the final stop of the revision current at the time. A new revision can
    /// move that stop or re-time it, so the rows are dropped and rebuilt by the next update of
    /// each trip - for a live trip, its next feed poll - the same reasoning as
    /// {@link #deleteLatestStopsByFeed(String)}.
    ///
    /// @param feedId the feed whose static revision was just rewritten
    /// @return how many rows were dropped
    public int deleteTerminalStopsByFeed(String feedId) {
        var sql = """
            DELETE FROM rt_trip_terminal_stop
            WHERE feed_id = ?
            """;

        try (Connection connection = dataSource.getConnection();
                var preparedStatement = connection.prepareStatement(sql)) {
            preparedStatement.setObject(1, feedId, Types.OTHER);
            return preparedStatement.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    /// Drops the derived route-resolution rows of one feed, for when its static schedule has been
    /// replaced.
    ///
    /// Each row resolves the trip's effective route, route type and agency against the revision
    /// current at the time. A new revision can move a trip to another route or agency, so the rows
    /// are dropped and rebuilt by the next update of each trip - for a live trip, its next feed
    /// poll - the same reasoning as {@link #deleteLatestStopsByFeed(String)}. Until then the trip
    /// is absent from agency, route and route-type filtered lists rather than listed under a
    /// resolution the new revision no longer holds.
    ///
    /// @param feedId the feed whose static revision was just rewritten
    /// @return how many rows were dropped
    public int deleteRouteResolutionByFeed(String feedId) {
        var sql = """
            DELETE FROM rt_trip_route_resolution
            WHERE feed_id = ?
            """;

        try (Connection connection = dataSource.getConnection();
                var preparedStatement = connection.prepareStatement(sql)) {
            preparedStatement.setObject(1, feedId, Types.OTHER);
            return preparedStatement.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    /// Deletes expired hot rows in bounded, ordered chunks. Locking the parents in id order with
    /// {@code SKIP LOCKED} before the cascade touches their children avoids both long locks on
    /// the hot table and lock-order cycles with the batch writer and latest-stop advancer.
    public int deleteAllByLastSeenAtBefore(LocalDateTime lastSeenAt) {
        var total = 0;
        try (Connection connection = dataSource.getConnection()) {
            var previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                while (true) {
                    var ids = new ArrayList<Long>();
                    try (PreparedStatement select = connection.prepareStatement(SELECT_EXPIRED_TRIP_UPDATES_SQL)) {
                        select.setObject(1, lastSeenAt);
                        select.setInt(2, BATCH_SIZE);
                        try (var resultSet = select.executeQuery()) {
                            while (resultSet.next()) {
                                ids.add(resultSet.getLong(1));
                            }
                        }
                    }
                    if (ids.isEmpty()) {
                        connection.commit();
                        break;
                    }

                    var array = connection.createArrayOf("bigint", ids.toArray(Long[]::new));
                    try (PreparedStatement delete = connection.prepareStatement(DELETE_TRIP_UPDATES_BY_IDS_SQL)) {
                        delete.setArray(1, array);
                        total += delete.executeUpdate();
                    } finally {
                        array.free();
                    }
                    connection.commit();
                }
                return total;
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    /// Deletes expired descriptor history in bounded, ordered chunks. Every chunk commits
    /// independently within a 30-second wall-clock budget, and the number of chunks per call is
    /// capped so a large backlog is worked down by later scheduled runs instead of holding one
    /// connection and generating WAL indefinitely. Descriptors still referenced by a hot row remain
    /// for a later run after that reference ends.
    public int deleteExpiredDescriptorsBefore(Instant feedTs) {
        var total = 0;
        try (Connection connection = dataSource.getConnection()) {
            var previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                for (var batch = 0; batch < MAX_DESCRIPTOR_BATCHES_PER_RUN; batch++) {
                    try (var timeout = WriteTimeout.start(connection, DESCRIPTOR_BATCH_TIMEOUT)) {
                        var ids = new ArrayList<Long>();
                        try (PreparedStatement select =
                                connection.prepareStatement(SELECT_EXPIRED_TRIP_DESCRIPTORS_SQL)) {
                            select.setTimestamp(1, Timestamp.from(feedTs));
                            select.setInt(2, DESCRIPTOR_BATCH_SIZE);
                            timeout.beforeExecute(select);
                            try (var resultSet = select.executeQuery()) {
                                while (resultSet.next()) {
                                    ids.add(resultSet.getLong(1));
                                }
                            }
                        }
                        if (ids.isEmpty()) {
                            connection.commit();
                            break;
                        }

                        var array = connection.createArrayOf("bigint", ids.toArray(Long[]::new));
                        try (PreparedStatement delete =
                                connection.prepareStatement(DELETE_TRIP_DESCRIPTORS_BY_IDS_SQL)) {
                            delete.setArray(1, array);
                            timeout.beforeExecute(delete);
                            total += delete.executeUpdate();
                        } finally {
                            array.free();
                        }
                        connection.commit();
                    }
                }
                return total;
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw new PersistenceException(SqlLogSanitizer.sanitize(e));
        }
    }

    private void bindHotTripRow(PreparedStatement preparedStatement, TripUpdateRows.HotTripRow row)
            throws SQLException {
        preparedStatement.setLong(1, row.tripUpdateId());
        preparedStatement.setObject(2, row.feedId(), Types.OTHER);
        preparedStatement.setTimestamp(3, Timestamp.from(row.feedTs()));
    }

    private void bindTripDescriptor(PreparedStatement preparedStatement, TripDescriptorDto descriptor)
            throws SQLException {
        preparedStatement.setString(1, descriptor.entityId());
        preparedStatement.setObject(2, descriptor.feedId(), Types.OTHER);
        preparedStatement.setLong(3, descriptor.id());
        preparedStatement.setString(4, descriptor.tripId());
        preparedStatement.setString(5, descriptor.routeId());
        preparedStatement.setDate(6, descriptor.startDate() == null ? null : Date.valueOf(descriptor.startDate()));
        preparedStatement.setTime(7, descriptor.startTime() == null ? null : Time.valueOf(descriptor.startTime()));
        preparedStatement.setObject(8, descriptor.startTimeOverflowDays(), Types.SMALLINT);
        preparedStatement.setTimestamp(9, Timestamp.from(descriptor.feedTs()));
    }

    /// Binds TripStopTimeUpdateDto parameters to a prepared statement
    ///
    /// @param preparedStatement the prepared statement
    /// @param update            the trip stop time update DTO
    /// @throws SQLException if a database access error occurs
    private void bindStopTimeUpdateParameters(PreparedStatement preparedStatement, TripStopTimeUpdateDto update)
            throws SQLException {

        preparedStatement.setLong(1, update.tripKey());
        preparedStatement.setObject(2, update.feedId(), Types.OTHER);
        preparedStatement.setTimestamp(3, Timestamp.from(update.feedTs()));
        setNullableInteger(preparedStatement, 4, update.stopSequence());
        preparedStatement.setString(5, update.stopId());
        preparedStatement.setTimestamp(6, update.arrivalTime() == null ? null : Timestamp.from(update.arrivalTime()));
        setNullableInteger(preparedStatement, 7, update.arrivalDelay());
        preparedStatement.setTimestamp(
                8, update.scheduledArrivalTime() == null ? null : Timestamp.from(update.scheduledArrivalTime()));
        preparedStatement.setTimestamp(
                9, update.departureTime() == null ? null : Timestamp.from(update.departureTime()));
        setNullableInteger(preparedStatement, 10, update.departureDelay());
        preparedStatement.setTimestamp(
                11, update.scheduledDepartureTime() == null ? null : Timestamp.from(update.scheduledDepartureTime()));
        preparedStatement.setObject(
                12, update.scheduleRelationship() == null ? null : update.scheduleRelationship(), Types.OTHER);
        preparedStatement.setString(13, update.assignedStopId());
        setNullableInteger(preparedStatement, 14, update.delaySeconds());
        preparedStatement.setTimestamp(
                15, update.effectiveArrivalTime() == null ? null : Timestamp.from(update.effectiveArrivalTime()));
        preparedStatement.setTimestamp(
                16, update.effectiveDepartureTime() == null ? null : Timestamp.from(update.effectiveDepartureTime()));
        setNullableInteger(preparedStatement, 17, update.effectiveArrivalDelay());
        setNullableInteger(preparedStatement, 18, update.effectiveDepartureDelay());
    }

    /// Binder for {@link #APPEND_STOP_TIME_UPDATES_SQL}: the 18 insert values, then the three
    /// probe values of the NOT EXISTS filter against the history hypertable.
    private void bindHistoryStopTimeUpdateParameters(PreparedStatement preparedStatement, TripStopTimeUpdateDto update)
            throws SQLException {
        bindStopTimeUpdateParameters(preparedStatement, update);
        preparedStatement.setLong(19, update.tripKey());
        preparedStatement.setTimestamp(20, Timestamp.from(update.feedTs()));
        setNullableInteger(preparedStatement, 21, update.stopSequence());
    }

    private void setNullableInteger(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private <T> void batchUpdate(
            Connection connection, String sql, List<T> items, BatchBinder<T> binder, WriteTimeout timeout)
            throws SQLException {
        if (items == null || items.isEmpty()) {
            return;
        }

        try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {
            var pending = 0;
            for (var item : items) {
                binder.bind(preparedStatement, item);
                preparedStatement.addBatch();
                if (++pending >= BATCH_SIZE) {
                    timeout.beforeExecute(preparedStatement);
                    preparedStatement.executeBatch();
                    preparedStatement.clearBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                timeout.beforeExecute(preparedStatement);
                preparedStatement.executeBatch();
            }
        }
    }

    @FunctionalInterface
    private interface BatchBinder<T> {
        void bind(PreparedStatement preparedStatement, T item) throws SQLException;
    }

    /// Per-phase database timings for one {@link #write} call, in nanoseconds.
    public record FlushTimings(
            long descriptorsNanos,
            long stopTimesNanos,
            long hotTripRowsNanos,
            long hotStopTimesNanos,
            long latestStopsNanos) {}
}
