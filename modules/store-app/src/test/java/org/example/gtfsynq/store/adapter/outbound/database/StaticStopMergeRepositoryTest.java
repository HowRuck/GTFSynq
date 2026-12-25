package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.example.gtfsynq.store.adapter.outbound.database.StaticStopMergeRepository.StopPair;
import org.example.gtfsynq.store.service.StopClusterer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/// Runs the cross-feed stop match and the merge-table rewrite against a real PostgreSQL.
///
/// Opt-in: set {@code GTFSYNQ_TEST_JDBC_URL} (plus {@code GTFSYNQ_TEST_JDBC_USER} and
/// {@code GTFSYNQ_TEST_JDBC_PASSWORD}) to a scratch database that already has the Flyway
/// migrations applied. The test inserts rows under ids that start with {@code pgtest-} and
/// removes them afterwards, but the merge rewrite replaces the whole content of
/// {@code stop_clusters} / {@code static_stop_aliases}, so it must not be pointed at a database
/// whose merge data matters. The {@code entur} and {@code sncf} feeds are used because their
/// partitions exist since the partitioning migration.
@EnabledIfEnvironmentVariable(named = "GTFSYNQ_TEST_JDBC_URL", matches = ".+")
class StaticStopMergeRepositoryTest {

    private static final String FEED_A = "entur";
    private static final String FEED_B = "sncf";

    // About 15 m apart in Oslo; same normalized name, so the pair matches.
    private static final double OSLO_A_LAT = 59.9110;
    private static final double OSLO_A_LON = 10.7500;
    private static final double OSLO_B_LAT = 59.9111;
    private static final double OSLO_B_LON = 10.7501;

    private DataSource dataSource;
    private StaticStopMergeRepository repository;

    @BeforeEach
    void setUp() throws SQLException {
        var source = new PGSimpleDataSource();
        source.setUrl(System.getenv("GTFSYNQ_TEST_JDBC_URL"));
        source.setUser(System.getenv().getOrDefault("GTFSYNQ_TEST_JDBC_USER", "postgres"));
        source.setPassword(System.getenv().getOrDefault("GTFSYNQ_TEST_JDBC_PASSWORD", ""));
        dataSource = source;
        repository = new StaticStopMergeRepository(dataSource);
        cleanUp();
        insertFixtures();
    }

    @AfterEach
    void tearDown() throws SQLException {
        cleanUp();
    }

    @Test
    void candidatePairsAppliesTheDistanceAndNameGates() throws SQLException {
        var pairs = repository.candidatePairs(100, 0.6, List.of(0));

        assertThat(pairs)
                .as("only the close, similarly named cross-feed pair matches: the same-named stop in "
                        + "Paris fails the distance gate, the close stop with a different name fails "
                        + "the name gate, and the location_type=1 station is filtered out")
                .containsExactly(new StopPair(FEED_A, "pgtest-oslo-a", FEED_B, "pgtest-oslo-b"));
    }

    @Test
    void mergeRewritesClustersAliasesAndMergeState() throws SQLException {
        var pairs = repository.candidatePairs(100, 0.6, List.of(0));
        var members = StopClusterer.clusterKeys(pairs);
        var stats = repository.replaceMergeTables(members, pairs.size());

        assertThat(stats.pairs()).isEqualTo(1);
        try (var connection = dataSource.getConnection()) {
            var cluster = queryCluster(connection, StopClusterer.key(FEED_A, "pgtest-oslo-a"));
            assertThat(cluster).isNotNull();
            assertThat(cluster[1])
                    .as("the more-used, coded stop wins the canonical row")
                    .isEqualTo("pgtest-oslo-b");
            assertThat(cluster[2]).isEqualTo("2");

            assertThat(queryAlias(connection, FEED_A, "pgtest-oslo-a"))
                    .as("the matched feed-local stop points at the shared cluster, not canonical")
                    .containsExactly(StopClusterer.key(FEED_A, "pgtest-oslo-a"), "false");
            assertThat(queryAlias(connection, FEED_B, "pgtest-oslo-b"))
                    .containsExactly(StopClusterer.key(FEED_A, "pgtest-oslo-a"), "true");
            assertThat(queryAlias(connection, FEED_A, "pgtest-far"))
                    .as("an unmatched stop is its own singleton cluster")
                    .containsExactly(StopClusterer.key(FEED_A, "pgtest-far"), "true");
        }

        assertThat(repository.mergeNeeded())
                .as("after a successful merge every loaded feed's digest is recorded")
                .isFalse();
        execute("UPDATE static_feeds SET sha256 = 'pgtest-sha-a2' WHERE feed_id = '" + FEED_A + "'");
        assertThat(repository.mergeNeeded())
                .as("a new revision digest makes the next run dirty again")
                .isTrue();
    }

    private void insertFixtures() throws SQLException {
        execute("""
            INSERT INTO static_feeds (feed_id, sha256, bucket, object_key, size_bytes, ingested_at)
            VALUES ('%s', 'pgtest-sha-a', 'b', 'k-a', 1, now()),
                   ('%s', 'pgtest-sha-b', 'b', 'k-b', 1, now())
            """.formatted(FEED_A, FEED_B));
        execute("""
            INSERT INTO static_stops (feed_id, stop_id, stop_name, stop_lat, stop_lon, location_type, stop_code)
            VALUES ('%s', 'pgtest-oslo-a', 'Oslo Sentralstasjon', %s, %s, 0, NULL),
                   ('%s', 'pgtest-oslo-b', 'Oslo Sentralstasjon', %s, %s, 0, 'pgtest-code'),
                   ('%s', 'pgtest-far', 'Oslo Sentralstasjon', 48.8566, 2.3522, 0, NULL),
                   ('%s', 'pgtest-noname', 'Hamar Stasjon', %s, %s, 0, NULL),
                   ('%s', 'pgtest-station', 'Oslo Sentralstasjon', %s, %s, 1, NULL)
            """.formatted(
                        FEED_A,
                        OSLO_A_LAT,
                        OSLO_A_LON,
                        FEED_B,
                        OSLO_B_LAT,
                        OSLO_B_LON,
                        FEED_A,
                        FEED_B,
                        OSLO_B_LAT + 0.0001,
                        OSLO_B_LON + 0.0001,
                        FEED_A,
                        OSLO_A_LAT,
                        OSLO_A_LON));
        execute("""
            INSERT INTO static_stop_times (feed_id, trip_id, stop_sequence, stop_id)
            SELECT '%s', 'pgtest-trip-b', s, 'pgtest-oslo-b' FROM generate_series(1, 5) s
            """.formatted(FEED_B));
        execute("""
            INSERT INTO static_stop_times (feed_id, trip_id, stop_sequence, stop_id)
            VALUES ('%s', 'pgtest-trip-a', 1, 'pgtest-oslo-a')
            """.formatted(FEED_A));
    }

    private void cleanUp() throws SQLException {
        execute("DELETE FROM static_stop_times WHERE feed_id::text IN ('%s', '%s') AND trip_id LIKE 'pgtest-%%'"
                .formatted(FEED_A, FEED_B));
        execute("DELETE FROM static_stops WHERE feed_id::text IN ('%s', '%s') AND stop_id LIKE 'pgtest-%%'"
                .formatted(FEED_A, FEED_B));
        execute("DELETE FROM static_feeds WHERE feed_id::text IN ('%s', '%s')".formatted(FEED_A, FEED_B));
        execute("DELETE FROM static_stop_aliases WHERE stop_id LIKE 'pgtest-%%'");
        execute("DELETE FROM stop_clusters WHERE stop_uid LIKE '%%pgtest-%%'");
        execute("DELETE FROM stop_merge_state WHERE feed_id::text IN ('%s', '%s')".formatted(FEED_A, FEED_B));
        execute("DELETE FROM stop_merge_runs");
    }

    private String[] queryCluster(Connection connection, String stopUid) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT stop_uid, canonical_stop_id, feed_count FROM stop_clusters WHERE stop_uid = ?")) {
            statement.setString(1, stopUid);
            try (var rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new String[] {rs.getString(1), rs.getString(2), rs.getString(3)};
            }
        }
    }

    private String[] queryAlias(Connection connection, String feedId, String stopId) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT stop_uid, is_canonical FROM static_stop_aliases WHERE feed_id = CAST(? AS feed_id_enum) AND"
                        + " stop_id = ?")) {
            statement.setString(1, feedId);
            statement.setString(2, stopId);
            try (var rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new String[] {rs.getString(1), String.valueOf(rs.getBoolean(2))};
            }
        }
    }

    private void execute(String sql) throws SQLException {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
