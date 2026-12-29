package org.example.gtfsynq.store.adapter.outbound.clickhouse;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.shared.model.dto.TripDescriptorDto;
import org.example.gtfsynq.shared.model.dto.TripStopTimeUpdateDto;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRows;
import org.example.gtfsynq.store.service.metrics.ClickHouseWriteMetrics;

/// Dual-writes the realtime row streams into ClickHouse alongside the PostgreSQL write.
///
/// Called from the sink's flush loop immediately after {@code TripUpdateRepository.write}
/// committed the chunk, so ClickHouse only ever sees rows PostgreSQL accepted. The write is
/// best-effort: a ClickHouse failure is logged and swallowed because PostgreSQL stays the
/// system of record for the A/B test; the ClickHouse copy then simply lags until the next
/// flush rewrites the same trips.
///
/// Only the base tables are mirrored (descriptors, history, hot trips, hot stop times). The
/// derived tables ({@code rt_trip_live_key}, {@code rt_trip_latest_stop},
/// {@code rt_trip_terminal_stop}) deliberately have no ClickHouse counterpart: the api-app
/// ClickHouse backend derives that state at read time, which is the native pattern for a
/// columnar store and needs no delete-then-insert maintenance here. See the design notes in
/// clickhouse/schema.sql.
///
/// Batches of 10 000 rows follow insert-batch-size (ideal range 10K-100K); the sink's chunks
/// are bounded at 2 000 updates / 100 000 stop rows, so one chunk is one to a few inserts.
@ApplicationScoped
@Slf4j
public class ClickHouseTripUpdateWriter {

    private static final int BATCH_SIZE = 10_000;

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final String INSERT_DESCRIPTOR_SQL = """
        INSERT INTO gtfsynq.rt_trip_updates_meta
            (id, entity_id, feed_id, trip_id, route_id, start_date, start_time,
             start_time_overflow_days, feed_ts)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

    private static final String INSERT_HISTORY_SQL = """
        INSERT INTO gtfsynq.rt_stop_time_updates_ht
            (trip_update_id, feed_id, feed_ts, stop_sequence, stop_id, arrival_time,
             arrival_delay, scheduled_arrival_time, departure_time, departure_delay,
             scheduled_departure_time, schedule_relationship, assigned_stop_id, delay_seconds,
             effective_arrival_time, effective_departure_time, effective_arrival_delay,
             effective_departure_delay)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

    private static final String INSERT_HOT_TRIP_SQL = """
        INSERT INTO gtfsynq.rt_trip_updates_hot (trip_update_id, feed_id, feed_ts, last_seen_at)
        VALUES (?, ?, ?, now64(3))
        """;

    private static final String INSERT_HOT_STOP_SQL = """
        INSERT INTO gtfsynq.rt_stop_time_updates_hot
            (trip_update_id, feed_id, feed_ts, stop_sequence, stop_id, arrival_time,
             arrival_delay, scheduled_arrival_time, departure_time, departure_delay,
             scheduled_departure_time, schedule_relationship, assigned_stop_id, delay_seconds,
             effective_arrival_time, effective_departure_time, effective_arrival_delay,
             effective_departure_delay, last_seen_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now64(3))
        """;

    private final DataSource clickHouse;
    private final boolean enabled;
    private final ClickHouseWriteMetrics metrics;

    @Inject
    public ClickHouseTripUpdateWriter(
            @io.quarkus.agroal.DataSource("click-house") DataSource clickHouse,
            ClickHouseWriteMetrics metrics,
            @ConfigProperty(name = "gtfsynq.clickhouse.enabled", defaultValue = "false") boolean enabled) {
        this.clickHouse = clickHouse;
        this.metrics = metrics;
        this.enabled = enabled;
    }

    /// Mirrors one shaped batch. Never throws: the PostgreSQL write has already committed.
    public void write(TripUpdateRows rows) {
        if (!enabled || rows.isEmpty()) {
            return;
        }
        try (var connection = clickHouse.getConnection()) {
            phase(
                    connection,
                    "descriptors",
                    INSERT_DESCRIPTOR_SQL,
                    rows.descriptors(),
                    this::bindDescriptor,
                    "rt_trip_updates_meta");
            phase(
                    connection,
                    "history",
                    INSERT_HISTORY_SQL,
                    rows.historyStopTimes(),
                    this::bindStopTime,
                    "rt_stop_time_updates_ht");
            phase(
                    connection,
                    "hot_trips",
                    INSERT_HOT_TRIP_SQL,
                    rows.hotTripRows(),
                    this::bindHotTrip,
                    "rt_trip_updates_hot");
            phase(
                    connection,
                    "hot_stops",
                    INSERT_HOT_STOP_SQL,
                    rows.hotStopTimes(),
                    this::bindStopTime,
                    "rt_stop_time_updates_hot");
        } catch (SQLException e) {
            metrics.recordFailure("realtime_chunk");
            log.warn("ClickHouse dual-write of a realtime chunk failed; PostgreSQL keeps the data", e);
        }
    }

    /// Times one insert phase and records its row count.
    private <T> void phase(Connection connection, String op, String sql, List<T> items, Binder<T> binder, String table)
            throws SQLException {
        if (items.isEmpty()) {
            return;
        }
        var start = System.nanoTime();
        batch(connection, sql, items, binder);
        metrics.recordWrite(op, System.nanoTime() - start);
        metrics.recordRows(table, items.size());
    }

    private void bindDescriptor(PreparedStatement ps, TripDescriptorDto d) throws SQLException {
        ps.setLong(1, d.id());
        ps.setString(2, d.entityId());
        ps.setString(3, d.feedId());
        ps.setString(4, d.tripId());
        ps.setString(5, d.routeId());
        ps.setObject(6, d.startDate() == null ? null : java.sql.Date.valueOf(d.startDate()));
        ps.setString(7, d.startTime() == null ? null : d.startTime().format(TIME_FORMAT));
        ps.setObject(8, d.startTimeOverflowDays());
        ps.setTimestamp(9, Timestamp.from(d.feedTs()));
    }

    private void bindHotTrip(PreparedStatement ps, TripUpdateRows.HotTripRow row) throws SQLException {
        ps.setLong(1, row.tripUpdateId());
        ps.setString(2, row.feedId());
        ps.setTimestamp(3, Timestamp.from(row.feedTs()));
    }

    private void bindStopTime(PreparedStatement ps, TripStopTimeUpdateDto u) throws SQLException {
        ps.setLong(1, u.tripKey());
        ps.setString(2, u.feedId());
        ps.setTimestamp(3, Timestamp.from(u.feedTs()));
        setNullableInt(ps, 4, u.stopSequence());
        ps.setString(5, u.stopId());
        setNullableTimestamp(ps, 6, u.arrivalTime());
        setNullableInt(ps, 7, u.arrivalDelay());
        setNullableTimestamp(ps, 8, u.scheduledArrivalTime());
        setNullableTimestamp(ps, 9, u.departureTime());
        setNullableInt(ps, 10, u.departureDelay());
        setNullableTimestamp(ps, 11, u.scheduledDepartureTime());
        ps.setString(
                12,
                u.scheduleRelationship() == null
                        ? null
                        : u.scheduleRelationship().name());
        ps.setString(13, u.assignedStopId());
        setNullableInt(ps, 14, u.delaySeconds());
        setNullableTimestamp(ps, 15, u.effectiveArrivalTime());
        setNullableTimestamp(ps, 16, u.effectiveDepartureTime());
        setNullableInt(ps, 17, u.effectiveArrivalDelay());
        setNullableInt(ps, 18, u.effectiveDepartureDelay());
    }

    private static void setNullableInt(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static void setNullableTimestamp(PreparedStatement ps, int index, Instant value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.TIMESTAMP);
        } else {
            ps.setTimestamp(index, Timestamp.from(value));
        }
    }

    private <T> void batch(Connection connection, String sql, List<T> items, Binder<T> binder) throws SQLException {
        if (items.isEmpty()) {
            return;
        }
        try (var ps = connection.prepareStatement(sql)) {
            var pending = 0;
            for (var item : items) {
                binder.bind(ps, item);
                ps.addBatch();
                if (++pending >= BATCH_SIZE) {
                    ps.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                ps.executeBatch();
            }
        }
    }

    @FunctionalInterface
    private interface Binder<T> {
        void bind(PreparedStatement ps, T item) throws SQLException;
    }
}
