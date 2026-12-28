package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeEvent;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.example.gtfsynq.shared.model.dto.TripDescriptorDto;
import org.example.gtfsynq.shared.model.dto.TripStopTimeUpdateDto;
import org.example.gtfsynq.store.adapter.outbound.database.StopSequenceResolver.StopSelection;
import org.example.gtfsynq.store.adapter.outbound.database.StopSequenceResolver.TripKey;
import org.example.gtfsynq.store.adapter.outbound.database.TripUpdateRows.HotTripRow;
import org.example.gtfsynq.store.service.metrics.StaticLookupMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/// Runs the static lookup and the realtime write against a real PostgreSQL.
///
/// Opt-in: set {@code GTFSYNQ_TEST_JDBC_URL} (plus {@code GTFSYNQ_TEST_JDBC_USER} and
/// {@code GTFSYNQ_TEST_JDBC_PASSWORD}) to a scratch database that already has the Flyway migrations
/// applied, for example a throwaway TimescaleDB container. The test inserts rows under ids that start
/// with {@code pgtest-} and removes them afterwards, but it must not be pointed at a database whose
/// data matters.
@EnabledIfEnvironmentVariable(named = "GTFSYNQ_TEST_JDBC_URL", matches = ".+")
class PostgresQueriesTest {

    private static final String FEED = "entur";

    private static final Instant FEED_TS = Instant.parse("2026-11-01T12:00:00Z");

    private DataSource dataSource;

    @BeforeEach
    void setUp() throws SQLException {
        var source = new PGSimpleDataSource();
        source.setUrl(System.getenv("GTFSYNQ_TEST_JDBC_URL"));
        source.setUser(System.getenv().getOrDefault("GTFSYNQ_TEST_JDBC_USER", "postgres"));
        source.setPassword(System.getenv().getOrDefault("GTFSYNQ_TEST_JDBC_PASSWORD", ""));
        dataSource = source;
        cleanUp();
        execute("""
            INSERT INTO static_agency (feed_id, agency_id, agency_name, agency_url, agency_timezone)
            VALUES ('entur', 'pgtest-agency', 'Test', 'http://x', 'Europe/Warsaw')\
            """, """
            INSERT INTO static_routes (feed_id, route_id, route_type, agency_id)
            VALUES ('entur', 'pgtest-route', 2, 'pgtest-agency'),
                   ('entur', 'pgtest-route-no-agency', 2, NULL)\
            """, """
            INSERT INTO static_trips (feed_id, trip_id, route_id, service_id)
            VALUES ('entur', 'pgtest-t1', 'pgtest-route', 's'),
                   ('entur', 'pgtest-t2', 'pgtest-route-no-agency', 's')\
            """, """
            INSERT INTO static_stop_times
                (feed_id, trip_id, stop_sequence, stop_id,
                 arrival_time, arrival_time_overflow_days, departure_time, departure_time_overflow_days)
            VALUES ('entur', 'pgtest-t1', 1, 'pgtest-a', '10:00', 0, '10:01', 0),
                   ('entur', 'pgtest-t1', 2, 'pgtest-b', '10:30', 0, '10:31', 0),
                   ('entur', 'pgtest-t1', 3, 'pgtest-c', '01:00', 1, '01:00', 1),
                   ('entur', 'pgtest-t2', 1, 'pgtest-a', '09:00', 0, '09:00', 0)\
            """);
    }

    @AfterEach
    void cleanUp() throws SQLException {
        execute(
                "DELETE FROM rt_trip_updates_hot WHERE trip_update_id IN"
                        + " (SELECT id FROM rt_trip_updates_meta WHERE entity_id LIKE 'pgtest-%')",
                "DELETE FROM rt_stop_time_updates_ht WHERE trip_update_id IN"
                        + " (SELECT id FROM rt_trip_updates_meta WHERE entity_id LIKE 'pgtest-%')",
                "DELETE FROM rt_trip_updates_meta WHERE entity_id LIKE 'pgtest-%'",
                "DELETE FROM static_stop_times WHERE trip_id LIKE 'pgtest-%'",
                "DELETE FROM static_trips WHERE trip_id LIKE 'pgtest-%'",
                "DELETE FROM static_routes WHERE route_id LIKE 'pgtest-%'",
                "DELETE FROM static_agency WHERE agency_id LIKE 'pgtest-%'");
    }

    @Test
    void loadsOnlyTheSelectedStopsWithTheirScheduleAndZone() {
        var lookup = new StaticStopTimeLookup(
                dataSource, new StaticLookupMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
        var t1 = new TripKey(FEED, "pgtest-t1");

        var loaded = lookup.load(Map.of(t1, new StopSelection(Set.of("pgtest-b"), Set.of(3))));

        var stops = loaded.get(t1);
        assertThat(stops.stream().map(s -> s.sequence()).toList())
                .as("unselected stop 1 stays out")
                .isEqualTo(List.of(2, 3));
        assertThat(stops.getFirst().stopId()).isEqualTo("pgtest-b");
        assertThat(stops.getFirst().arrivalTime()).isEqualTo(java.time.LocalTime.of(10, 30));
        assertThat(stops.get(1).arrivalOverflowDays())
                .as("a GTFS time past midnight keeps its overflow")
                .isEqualTo((short) 1);
        assertThat(stops.getFirst().timezone()).isEqualTo("Europe/Warsaw");
    }

    @Test
    void givesATripWithoutAMatchingAgencyTheFeedsFirstAgencyZone() {
        var lookup = new StaticStopTimeLookup(
                dataSource, new StaticLookupMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
        var t2 = new TripKey(FEED, "pgtest-t2");

        var loaded = lookup.load(Map.of(t2, new StopSelection(Set.of("pgtest-a"), Set.of())));

        assertThat(loaded.get(t2).isEmpty()).isFalse();
        assertThat(loaded.get(t2).getFirst().timezone() == null)
                .as("falls back to a feed zone, never null")
                .isFalse();
    }

    @Test
    void readsNothingForAnEmptySelection() {
        var lookup = new StaticStopTimeLookup(
                dataSource, new StaticLookupMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));

        var loaded = lookup.load(Map.of(new TripKey(FEED, "pgtest-t1"), new StopSelection(Set.of(), Set.of())));

        assertThat(loaded).isEqualTo(Map.of());
    }

    @Test
    void writesAndRewritesTheEffectiveColumnsToTheHistoryAndHotTables() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-t1")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-entity",
                FEED_TS);
        var row = TripStopTimeUpdateDto.fromProto(
                        descriptor.id(),
                        FEED,
                        FEED_TS,
                        StopTimeUpdate.newBuilder()
                                .setStopSequence(1)
                                .setStopId("pgtest-a")
                                .setArrival(StopTimeEvent.newBuilder().setTime(FEED_TS.getEpochSecond()))
                                .build())
                .withEffectiveValues(120, FEED_TS, FEED_TS.plusSeconds(60), 120, 200);
        var rows = new TripUpdateRows(
                List.of(descriptor),
                List.of(row),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(row));

        repository.write(rows);
        // The same trip again with another delay exercises the hot table's ON CONFLICT DO UPDATE.
        repository.write(new TripUpdateRows(
                List.of(descriptor),
                List.of(),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(row.withEffectiveValues(300, FEED_TS, FEED_TS.plusSeconds(60), 300, 310))));

        assertThat(single("SELECT delay_seconds || '|' || effective_departure_delay FROM rt_stop_time_updates_ht"
                        + " WHERE trip_update_id = " + descriptor.id()))
                .as("history keeps the first write")
                .isEqualTo("120|200");
        assertThat(single("SELECT effective_arrival_delay || '|' || effective_departure_delay FROM"
                        + " rt_stop_time_updates_hot WHERE trip_update_id = " + descriptor.id()))
                .as("hot is overwritten by the second write")
                .isEqualTo("300|310");
        assertThat(single("SELECT arrival_delay::text FROM rt_stop_time_updates_hot WHERE trip_update_id = "
                        + descriptor.id()))
                .as("published columns stay as sent")
                .isNull();
    }

    @Test
    void advancesTheLatestStopCursorWhenItsNextStopComesDue() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var now = Instant.now();
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-t1")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-cursor",
                FEED_TS);
        var reached = stopTimeUpdate(descriptor.id(), 1, "pgtest-a", now.minusSeconds(300));
        var upcoming = stopTimeUpdate(descriptor.id(), 2, "pgtest-b", now.plusSeconds(3600));
        repository.write(new TripUpdateRows(
                List.of(descriptor),
                List.of(reached, upcoming),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(reached, upcoming)));

        assertThat(latestStop(descriptor.id()))
                .as("the reachable stop is materialized as the current marker")
                .isEqualTo("1|pgtest-a");
        assertThat(single("SELECT (next_stop_time > now())::text FROM rt_trip_latest_stop WHERE trip_update_id = "
                        + descriptor.id()))
                .as("the cursor points at the next stop's future event time")
                .isEqualTo("true");

        execute(
                "UPDATE rt_stop_time_updates_hot SET arrival_time = now() - interval '5 seconds'"
                        + " WHERE trip_update_id = " + descriptor.id() + " AND stop_sequence = 2",
                "UPDATE rt_trip_latest_stop SET next_stop_time = now() - interval '1 second'"
                        + " WHERE trip_update_id = " + descriptor.id());

        assertThat(repository.advanceDueLatestStops(100) >= 1)
                .as("the due row must be selected for advancement")
                .isTrue();
        assertThat(latestStop(descriptor.id()))
                .as("the marker moved to the stop that is now reached")
                .isEqualTo("2|pgtest-b");
        assertThat(single("SELECT next_stop_time::text FROM rt_trip_latest_stop WHERE trip_update_id = "
                        + descriptor.id()))
                .as("a trip with no later stop never becomes due again")
                .isEqualTo("infinity");
    }

    @Test
    void skipsALatestStopWhoseParentIsLockedForPruningInsteadOfLockingChildFirst() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var now = Instant.now();
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-t1")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-cursor-lock",
                FEED_TS);
        var reached = stopTimeUpdate(descriptor.id(), 1, "pgtest-a", now.minusSeconds(300));
        var upcoming = stopTimeUpdate(descriptor.id(), 2, "pgtest-b", now.plusSeconds(3600));
        repository.write(new TripUpdateRows(
                List.of(descriptor),
                List.of(reached, upcoming),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(reached, upcoming)));
        execute(
                "UPDATE rt_stop_time_updates_hot SET arrival_time = now() - interval '5 seconds'"
                        + " WHERE trip_update_id = " + descriptor.id() + " AND stop_sequence = 2",
                "UPDATE rt_trip_latest_stop SET next_stop_time = now() - interval '1 second'"
                        + " WHERE trip_update_id = " + descriptor.id());

        try (Connection cleanup = dataSource.getConnection()) {
            cleanup.setAutoCommit(false);
            try (var statement = cleanup.createStatement();
                    var rs = statement.executeQuery("SELECT 1 FROM rt_trip_updates_hot WHERE trip_update_id = "
                            + descriptor.id() + " FOR UPDATE")) {
                assertThat(rs.next()).as("the parent row exists to lock").isTrue();
            }

            repository.advanceDueLatestStops(100);

            assertThat(latestStop(descriptor.id()))
                    .as("a row whose parent is locked by retention is skipped rather than locked child-first")
                    .isEqualTo("1|pgtest-a");
            cleanup.rollback();
        }

        assertThat(repository.advanceDueLatestStops(100) >= 1)
                .as("the row is advanced after the parent lock is released")
                .isTrue();
        assertThat(latestStop(descriptor.id()))
                .as("the marker moves once pruning releases the parent")
                .isEqualTo("2|pgtest-b");
    }

    @Test
    void materializesAFutureOnlyTripCursorAndAdvancesItWhenTheFirstStopIsReached() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var now = Instant.now();
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-t1")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-future",
                FEED_TS);
        var upcoming = stopTimeUpdate(descriptor.id(), 1, "pgtest-a", now.plusSeconds(3600));
        repository.write(new TripUpdateRows(
                List.of(descriptor),
                List.of(upcoming),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(upcoming)));

        assertThat(single("SELECT COALESCE(stop_sequence::text, 'null') || '|' || (next_stop_time > now())::text"
                        + " FROM rt_trip_latest_stop WHERE trip_update_id = " + descriptor.id()))
                .as("a trip that has not reached its first stop keeps a cursor row with no reached stop")
                .isEqualTo("null|true");

        execute(
                "UPDATE rt_stop_time_updates_hot SET arrival_time = now() - interval '5 seconds'"
                        + " WHERE trip_update_id = " + descriptor.id(),
                "UPDATE rt_trip_latest_stop SET next_stop_time = now() - interval '1 second'"
                        + " WHERE trip_update_id = " + descriptor.id());
        repository.advanceDueLatestStops(100);

        assertThat(latestStop(descriptor.id()))
                .as("the first stop becomes the reached stop")
                .isEqualTo("1|pgtest-a");
    }

    @Test
    void materializesTheTerminalStopOnWrite() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-t1")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-terminal",
                FEED_TS);
        var row = stopTimeUpdate(descriptor.id(), 1, "pgtest-a", Instant.now().minusSeconds(300));
        repository.write(new TripUpdateRows(
                List.of(descriptor),
                List.of(row),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(row)));

        assertThat(single("SELECT last_stop_sequence || '|' || last_stop_offset::text"
                        + " FROM rt_trip_terminal_stop WHERE trip_update_id = " + descriptor.id()))
                .as("the terminal stop is the schedule's last stop, with its overnight offset")
                .isEqualTo("3|1 day 01:00:00");

        // A trip whose schedule has no stop times gets no terminal row; the marker query treats
        // that as "no terminal stop", exactly like the read-time lateral did.
        var unscheduled = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-unscheduled")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-terminal-unscheduled",
                FEED_TS);
        repository.write(new TripUpdateRows(
                List.of(unscheduled), List.of(), List.of(new HotTripRow(unscheduled.id(), FEED, FEED_TS)), List.of()));
        assertThat(single("SELECT count(*) FROM rt_trip_terminal_stop WHERE trip_update_id = " + unscheduled.id()))
                .as("a trip without a static schedule has no terminal row")
                .isEqualTo("0");

        assertThat(repository.deleteTerminalStopsByFeed(FEED))
                .as("the by-feed drop removes the feed's rows")
                .isEqualTo(1);
        assertThat(single("SELECT count(*) FROM rt_trip_terminal_stop WHERE trip_update_id = " + descriptor.id()))
                .as("the dropped row stays dropped until the trip's next update")
                .isEqualTo("0");
    }

    @Test
    void materializesTheLiveTripKeyOnWrite() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-t1")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-live-key",
                FEED_TS);
        var row = stopTimeUpdate(descriptor.id(), 1, "pgtest-a", Instant.now().minusSeconds(300));
        var rows = new TripUpdateRows(
                List.of(descriptor),
                List.of(row),
                List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)),
                List.of(row));

        repository.write(rows);
        repository.write(new TripUpdateRows(
                List.of(descriptor), List.of(), List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)), List.of()));

        assertThat(single("SELECT feed_id::text || '|' || trip_id || '|' || start_date::text"
                        + " FROM rt_trip_live_key WHERE trip_update_id = " + descriptor.id()))
                .as("the current descriptor key is inserted and refreshed on conflict")
                .isEqualTo("entur|pgtest-t1|2026-11-01");

        execute("DELETE FROM rt_trip_updates_hot WHERE trip_update_id = " + descriptor.id());
        assertThat(single("SELECT count(*) FROM rt_trip_live_key WHERE trip_update_id = " + descriptor.id()))
                .as("pruning the hot parent cascades to the mapping")
                .isEqualTo("0");
    }

    @Test
    void rollsBackDescriptorWhenHotParentWriteFails() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-atomic-write")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-atomic-write",
                FEED_TS);

        assertThatThrownBy(() -> repository.write(new TripUpdateRows(
                        List.of(descriptor),
                        List.of(),
                        List.of(new HotTripRow(descriptor.id(), null, FEED_TS)),
                        List.of())))
                .as("a hot-parent constraint failure fails the write")
                .isInstanceOf(PersistenceException.class);
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + descriptor.id()))
                .as("the descriptor upsert rolls back with the failed hot parent")
                .isEqualTo("0");

        repository.write(new TripUpdateRows(
                List.of(descriptor), List.of(), List.of(new HotTripRow(descriptor.id(), FEED, FEED_TS)), List.of()));

        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + descriptor.id()))
                .as("a retry can write the descriptor after the rollback")
                .isEqualTo("1");
        assertThat(single("SELECT count(*) FROM rt_trip_updates_hot WHERE trip_update_id = " + descriptor.id()))
                .as("the retry writes the hot parent in the same transaction")
                .isEqualTo("1");
    }

    @Test
    void deletesOnlyExpiredDescriptorsThatAreNotReferencedByHotRows() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var expired = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-retention-expired")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-retention-expired",
                FEED_TS);
        var recent = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-retention-recent")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-retention-recent",
                FEED_TS);
        var expiredHot = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-retention-expired-hot")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-retention-expired-hot",
                FEED_TS);
        repository.write(new TripUpdateRows(List.of(expired), List.of(), List.of(), List.of()));
        repository.write(new TripUpdateRows(List.of(recent), List.of(), List.of(), List.of()));
        repository.write(new TripUpdateRows(
                List.of(expiredHot), List.of(), List.of(new HotTripRow(expiredHot.id(), FEED, FEED_TS)), List.of()));
        execute(
                "UPDATE rt_trip_updates_meta SET feed_ts = now() - interval '31 days' WHERE id IN (" + expired.id()
                        + ", " + expiredHot.id() + ")",
                "UPDATE rt_trip_updates_meta SET feed_ts = now() WHERE id = " + recent.id());
        var cutoff = Instant.now().minus(Duration.ofDays(30));

        assertThat(repository.deleteExpiredDescriptorsBefore(cutoff)).isEqualTo(1);
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + expired.id()))
                .as("an expired descriptor without a hot reference is deleted")
                .isEqualTo("0");
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + recent.id()))
                .as("a recent descriptor remains")
                .isEqualTo("1");
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + expiredHot.id()))
                .as("an expired descriptor referenced by a hot row remains")
                .isEqualTo("1");

        execute("DELETE FROM rt_trip_updates_hot WHERE trip_update_id = " + expiredHot.id());

        assertThat(repository.deleteExpiredDescriptorsBefore(cutoff)).isEqualTo(1);
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + expiredHot.id()))
                .as("a later run deletes the descriptor after its hot reference disappears")
                .isEqualTo("0");
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + recent.id()))
                .as("the recent descriptor is still untouched")
                .isEqualTo("1");
    }

    @Test
    void skipsExpiredDescriptorsLockedByAConcurrentWriter() throws SQLException {
        var repository = new TripUpdateRepository(dataSource);
        var descriptor = TripDescriptorDto.fromEntity(
                TripDescriptor.newBuilder()
                        .setTripId("pgtest-retention-locked")
                        .setStartDate("20261101")
                        .build(),
                FEED,
                "pgtest-retention-locked",
                FEED_TS);
        repository.write(new TripUpdateRows(List.of(descriptor), List.of(), List.of(), List.of()));
        execute("UPDATE rt_trip_updates_meta SET feed_ts = now() - interval '31 days' WHERE id = " + descriptor.id());
        var cutoff = Instant.now().minus(Duration.ofDays(30));

        try (Connection writer = dataSource.getConnection()) {
            writer.setAutoCommit(false);
            try (var statement = writer.createStatement();
                    var rs = statement.executeQuery(
                            "SELECT 1 FROM rt_trip_updates_meta WHERE id = " + descriptor.id() + " FOR UPDATE")) {
                assertThat(rs.next()).as("the writer holds the descriptor lock").isTrue();
            }

            assertThat(repository.deleteExpiredDescriptorsBefore(cutoff)).isEqualTo(0);
            assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + descriptor.id()))
                    .as("a locked descriptor is left for a later run")
                    .isEqualTo("1");
            writer.rollback();
        }

        assertThat(repository.deleteExpiredDescriptorsBefore(cutoff)).isEqualTo(1);
        assertThat(single("SELECT count(*) FROM rt_trip_updates_meta WHERE id = " + descriptor.id()))
                .as("the descriptor is deleted after the writer releases its lock")
                .isEqualTo("0");
    }

    @Test
    void capsDescriptorCleanupAndFinishesTheBacklogOnTheNextRun() throws SQLException {
        execute("""
            INSERT INTO rt_trip_updates_meta (id, entity_id, feed_id, feed_ts)
            SELECT 920000000 + g,
                   'pgtest-retention-bulk-' || g,
                   'entur',
                   now() - interval '31 days'
            FROM generate_series(1, 100001) g\
            """);
        var repository = new TripUpdateRepository(dataSource);
        var cutoff = Instant.now().minus(Duration.ofDays(30));
        var remaining = "SELECT count(*) FROM rt_trip_updates_meta WHERE id BETWEEN 920000001 AND 920100001";

        assertThat(repository.deleteExpiredDescriptorsBefore(cutoff)).isEqualTo(100000);
        assertThat(single(remaining))
                .as("one run deletes at most twenty 5,000-row batches")
                .isEqualTo("1");

        assertThat(repository.deleteExpiredDescriptorsBefore(cutoff)).isEqualTo(1);
        assertThat(single(remaining)).as("the next run finishes the backlog").isEqualTo("0");
    }

    @Test
    void theHistoryDuplicateProbeIsServedByThePrimaryKey() throws SQLException {
        // One poll's worth of rows sharing a feed_ts: a probe served by the time-column index
        // would filter all of them per row, which is what wedged production.
        execute("INSERT INTO rt_stop_time_updates_ht (trip_update_id, feed_id, feed_ts, stop_sequence, stop_id)"
                + " SELECT 900000000 + g, 'entur', '2026-11-01 12:00:00+00', (g % 50) + 1, 'pgtest-fill-' || g"
                + " FROM generate_series(1, 20000) g");
        try {
            var probe = TripUpdateRepository.HISTORY_ROW_PROBE_SQL;
            assertThat(probe.contains("(trip_update_id, feed_ts, stop_sequence) = (?, ?, ?)"))
                    .as("the probe must stay a row comparison, which only the primary key can serve: " + probe)
                    .isTrue();

            var plan = new StringBuilder();
            try (Connection connection = dataSource.getConnection();
                    var statement = connection.prepareStatement("EXPLAIN (ANALYZE, BUFFERS) " + probe)) {
                statement.setLong(1, 900000001L);
                statement.setTimestamp(2, Timestamp.from(FEED_TS));
                statement.setInt(3, 2);
                try (var rs = statement.executeQuery()) {
                    while (rs.next()) {
                        plan.append(rs.getString(1)).append('\n');
                    }
                }
            }
            assertThat(plan.toString().contains("pkey"))
                    .as("the probe plan uses the primary key:\n" + plan)
                    .isTrue();
            assertThat(plan.toString().contains("Rows Removed by Filter"))
                    .as("the probe filters no rows away:\n" + plan)
                    .isFalse();
        } finally {
            execute("DELETE FROM rt_stop_time_updates_ht WHERE trip_update_id BETWEEN 900000000 AND 900020000");
        }
    }

    private TripStopTimeUpdateDto stopTimeUpdate(long tripKey, int stopSequence, String stopId, Instant arrival) {
        var row = TripStopTimeUpdateDto.fromProto(
                tripKey,
                FEED,
                FEED_TS,
                StopTimeUpdate.newBuilder()
                        .setStopSequence(stopSequence)
                        .setStopId(stopId)
                        .setArrival(StopTimeEvent.newBuilder().setTime(arrival.getEpochSecond()))
                        .build());
        return row;
    }

    private String latestStop(long tripUpdateId) throws SQLException {
        return single("SELECT COALESCE(stop_sequence::text, 'null') || '|' || COALESCE(stop_id, 'null')"
                + " FROM rt_trip_latest_stop WHERE trip_update_id = " + tripUpdateId);
    }

    private String single(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).as("no row for: " + sql).isEqualTo(true);
            return rs.getString(1);
        }
    }

    private void execute(String... statements) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            for (var sql : statements) {
                statement.execute(sql);
            }
        }
    }
}
