package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.AgencyRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.CalendarDateRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.CalendarRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.RouteRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopTimeRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.TripRow;
import org.example.gtfsynq.store.service.StaticRevisionEpochs;
import org.example.gtfsynq.store.service.metrics.StaticPersistenceMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/// Characterization test for the static revision load: open, stream, commit, partition swap,
/// unchanged redelivery and aborted-load rollback. It pins the behavior the writer's
/// incident-driven design depends on (staging schema, COPY path, swap retries, rollback on
/// close), so refactors of {@link StaticFeedWriter} stay verifiable.
///
/// Opt-in: set {@code GTFSYNQ_TEST_JDBC_URL} (plus {@code GTFSYNQ_TEST_JDBC_USER} and
/// {@code GTFSYNQ_TEST_JDBC_PASSWORD}) to a scratch database that already has the Flyway
/// migrations applied. The test uses the {@code sncf} feed, which no other test touches, and
/// restores the migration-created per-feed partitions in cleanup, because a committed swap
/// detaches and drops them.
@EnabledIfEnvironmentVariable(named = "GTFSYNQ_TEST_JDBC_URL", matches = ".+")
class StaticFeedLoadTest {

    private static final String FEED = "sncf";

    private static final String DIGEST_A = "0123456789abcdef".repeat(4);

    private static final String DIGEST_B = "fedcba9876543210".repeat(4);

    private DataSource dataSource;

    private StaticFeedRepository repository;

    @BeforeEach
    void setUp() throws SQLException {
        var source = new PGSimpleDataSource();
        source.setUrl(System.getenv("GTFSYNQ_TEST_JDBC_URL"));
        source.setUser(System.getenv().getOrDefault("GTFSYNQ_TEST_JDBC_USER", "postgres"));
        source.setPassword(System.getenv().getOrDefault("GTFSYNQ_TEST_JDBC_PASSWORD", ""));
        dataSource = source;
        repository = new StaticFeedRepository(
                dataSource,
                new StaticPersistenceMetrics(new SimpleMeterRegistry()),
                new StaticRevisionEpochs(feedId -> null));
        cleanUp();
    }

    @AfterEach
    void tearDown() throws SQLException {
        cleanUp();
    }

    @Test
    void loadsStreamsAndSwapsANewRevision() throws SQLException {
        var rowsByTable = loadRevision(DIGEST_A);

        assertThat(rowsByTable.size()).as("one row per static table").isEqualTo(7);
        rowsByTable.forEach((table, rows) ->
                assertThat(rows).as("one row streamed to " + table).isEqualTo(1L));
        for (var table : StaticTable.values()) {
            assertThat(single("SELECT count(*)::text FROM " + table.tableName() + " WHERE feed_id = '" + FEED + "'"))
                    .as("the swapped partition serves " + table.tableName())
                    .isEqualTo("1");
        }
        assertThat(single("SELECT sha256 || '|' || route_count || '|' || stop_count || '|' || trip_count"
                        + " FROM static_feeds WHERE feed_id = '" + FEED + "'"))
                .as("the revision marker carries the digest and the per-table counts")
                .isEqualTo(DIGEST_A + "|1|1|1");
        assertThat(single("SELECT arrival_time::text FROM static_stop_times WHERE feed_id = '" + FEED + "'"))
                .as("the COPY path lands the stop-time row with its parsed time")
                .isEqualTo("08:00:00");
    }

    @Test
    void redeliveryOfTheLoadedDigestIsRecognisedAsUnchanged() throws SQLException {
        loadRevision(DIGEST_A);

        try (var writer = repository.openRevision(event(DIGEST_A))) {
            assertThat(writer.unchanged())
                    .as("the loaded digest opens an unchanged writer")
                    .isTrue();
            writer.onAgency(List.of(agencyRow()));
            assertThat(writer.rows())
                    .as("rows handed to an unchanged writer are dropped")
                    .isEqualTo(0);
            writer.commit();
        }

        assertThat(single("SELECT count(*)::text FROM static_agency WHERE feed_id = '" + FEED + "'"))
                .as("the redelivery rewrites nothing")
                .isEqualTo("1");
        assertThat(single("SELECT sha256 FROM static_feeds WHERE feed_id = '" + FEED + "'"))
                .as("the revision marker is untouched")
                .isEqualTo(DIGEST_A);
    }

    @Test
    void anAbortedLoadRollsBackAndKeepsThePreviousRevision() throws SQLException {
        loadRevision(DIGEST_A);

        try (var writer = repository.openRevision(event(DIGEST_B))) {
            assertThat(writer.unchanged())
                    .as("a new digest opens a staging load")
                    .isFalse();
            writer.onAgency(List.of(agencyRow()));
            // No commit: close() must roll back and drop the staging schema.
        }

        assertThat(single("SELECT sha256 FROM static_feeds WHERE feed_id = '" + FEED + "'"))
                .as("the aborted load leaves the previous revision marker in place")
                .isEqualTo(DIGEST_A);
        assertThat(single("SELECT count(*)::text FROM static_agency WHERE feed_id = '" + FEED + "'"))
                .as("the aborted load leaves the previous revision's rows in place")
                .isEqualTo("1");
        assertThat(single("SELECT count(*)::text FROM pg_namespace WHERE nspname = 'static_stage_" + FEED + "_"
                        + DIGEST_B.substring(0, 12) + "'"))
                .as("the aborted load's staging schema is dropped")
                .isEqualTo("0");
    }

    /// Streams one row per table through a fresh revision and commits it, returning the
    /// writer's per-table row summary captured before close.
    private Map<String, Long> loadRevision(String digest) throws SQLException {
        try (var writer = repository.openRevision(event(digest))) {
            assertThat(writer.unchanged())
                    .as("a fresh digest opens a staging load")
                    .isFalse();
            writer.onAgency(List.of(agencyRow()));
            writer.onStops(List.of(stopRow()));
            writer.onRoutes(List.of(routeRow()));
            writer.onTrips(List.of(tripRow()));
            writer.onStopTimes(List.of(stopTimeRow()));
            writer.onCalendar(List.of(calendarRow()));
            writer.onCalendarDates(List.of(calendarDateRow()));
            var rowsByTable = writer.rowsByTable();
            assertThat(writer.rows()).as("one row per table streamed").isEqualTo(7);
            writer.commit();
            return rowsByTable;
        }
    }

    private static StaticFeedIngested event(String digest) {
        return StaticFeedIngested.newBuilder()
                .setFeedId(FEED)
                .setBucket("gtfsynq-static")
                .setObjectKey("pgtest/static-feed.zip")
                .setSourceUrl("http://example.com/feed.zip")
                .setSizeBytes(1024)
                .setSha256(digest)
                .setIngestedAtEpochSeconds(1_760_000_000L)
                .build();
    }

    private static AgencyRow agencyRow() {
        return new AgencyRow(
                "pgtest-agency", "PGTest Agency", "http://example.com", "Europe/Warsaw", null, null, null, null, null);
    }

    private static StopRow stopRow() {
        return new StopRow(
                "pgtest-stop",
                "PGTest Stop",
                "52.23",
                "21.01",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static RouteRow routeRow() {
        return new RouteRow(
                "pgtest-route",
                "R1",
                "PGTest Route",
                "3",
                null,
                null,
                null,
                null,
                null,
                null,
                "pgtest-agency",
                null,
                null,
                null);
    }

    private static TripRow tripRow() {
        return new TripRow(
                "pgtest-route",
                "pgtest-svc",
                "pgtest-trip",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static StopTimeRow stopTimeRow() {
        return new StopTimeRow(
                "pgtest-trip",
                "08:00:00",
                "08:01:00",
                "pgtest-stop",
                "1",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static CalendarRow calendarRow() {
        return new CalendarRow("pgtest-svc", "1", "1", "1", "1", "1", "0", "0", "20260101", "20261231");
    }

    private static CalendarDateRow calendarDateRow() {
        return new CalendarDateRow("pgtest-svc", "20260115", "1");
    }

    /// Restores the scratch database: detaches any staging partitions bound to the test feed,
    /// drops their schemas, recreates the migration-created per-feed partitions a committed
    /// swap detached and dropped, and removes the revision marker.
    private void cleanUp() throws SQLException {
        var schemas = new LinkedHashSet<String>();
        for (var table : StaticTable.values()) {
            var name = table.tableName();
            for (var partition : stagingPartitions(name)) {
                execute("ALTER TABLE public." + name + " DETACH PARTITION " + partition[0] + "." + partition[1]);
                schemas.add(partition[0]);
            }
        }
        schemas.add("static_stage_" + FEED + "_" + DIGEST_A.substring(0, 12));
        schemas.add("static_stage_" + FEED + "_" + DIGEST_B.substring(0, 12));
        for (var schema : schemas) {
            execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
        for (var table : StaticTable.values()) {
            var name = table.tableName();
            execute("DROP TABLE IF EXISTS public." + name + "_p_" + FEED);
            execute("CREATE TABLE public." + name + "_p_" + FEED + " PARTITION OF public." + name + " FOR VALUES IN ('"
                    + FEED + "')");
        }
        execute("DELETE FROM static_feeds WHERE feed_id = '" + FEED + "'");
    }

    /// Partitions of one public static table that live in a staging schema and are bound to
    /// the test feed, as [schema, table] pairs.
    private List<String[]> stagingPartitions(String table) throws SQLException {
        var sql = """
            SELECT n2.nspname, c.relname
            FROM pg_inherits i
            JOIN pg_class c ON c.oid = i.inhrelid
            JOIN pg_namespace n2 ON n2.oid = c.relnamespace
            JOIN pg_class p ON p.oid = i.inhparent
            JOIN pg_namespace n ON n.oid = p.relnamespace
            WHERE n.nspname = 'public' AND p.relname = ?
              AND n2.nspname LIKE 'static!_stage!_%' ESCAPE '!'
              AND pg_get_expr(c.relpartbound, c.oid) LIKE ?
            """;
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(sql)) {
            statement.setString(1, table);
            statement.setString(2, "%" + FEED + "%");
            try (var rs = statement.executeQuery()) {
                var partitions = new ArrayList<String[]>();
                while (rs.next()) {
                    partitions.add(new String[] {rs.getString(1), rs.getString(2)});
                }
                return partitions;
            }
        }
    }

    private String single(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).as("no row for: " + sql).isTrue();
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
