package org.example.gtfsynq.store.adapter.outbound.database;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.example.gtfsynq.store.service.StopClusterer;

/// Reads the cross-feed stop-match candidates from {@code static_stops} and replaces the merge
/// tables ({@code stop_clusters}, {@code static_stop_aliases}, {@code stop_merge_state}) plus
/// the derived read models ({@code stop_stations}, {@code stop_station_feeds}) in one
/// transaction, so readers never see a half-merged state.
///
/// A stop pair is a match candidate when the two stops belong to different feeds, are within the
/// configured radius (earthdistance, GiST-indexed) and their normalized names are similar enough
/// (pg_trgm). Clustering the pairs is the caller's job ({@link StopClusterer}); this repository
/// only persists the resulting member-to-cluster map and picks each cluster's canonical stop by
/// usage and field completeness.
@ApplicationScoped
@RequiredArgsConstructor
public class StaticStopMergeRepository {

    /// One matched cross-feed pair; the feeds differ and {@code feedA < feedB}.
    public record StopPair(String feedA, String stopA, String feedB, String stopB) {}

    /// Row counts of one completed merge run.
    public record MergeStats(int pairs, int clusters, int aliases) {}

    private static final String MERGE_NEEDED_SQL = """
        SELECT EXISTS (
            SELECT 1
            FROM static_feeds f
            LEFT JOIN stop_merge_state s ON s.feed_id = f.feed_id
            WHERE s.feed_id IS NULL OR s.sha256 <> f.sha256
        )
        """;

    /// Cross-feed pairs within the radius whose normalized names (lowercased, unaccented,
    /// punctuation collapsed) are at least the given pg_trgm similarity. The earth_box containment
    /// drives the GiST index on ll_to_earth(stop_lat, stop_lon); the exact earth_distance (meters,
    /// like the radius) and the name gate filter the few candidates the box returns.
    private static final String PAIRS_SQL = """
        SELECT a.feed_id::text, a.stop_id, b.feed_id::text, b.stop_id
        FROM static_stops a
        JOIN static_stops b
          ON a.feed_id < b.feed_id
         AND earth_box(ll_to_earth(a.stop_lat, a.stop_lon), ?) @> ll_to_earth(b.stop_lat, b.stop_lon)
         AND earth_distance(ll_to_earth(a.stop_lat, a.stop_lon), ll_to_earth(b.stop_lat, b.stop_lon)) <= ?
         AND similarity(
                trim(regexp_replace(unaccent(lower(a.stop_name)), '[^a-z0-9]+', ' ', 'g')),
                trim(regexp_replace(unaccent(lower(b.stop_name)), '[^a-z0-9]+', ' ', 'g'))
             ) >= ?
        WHERE a.stop_lat IS NOT NULL AND a.stop_lon IS NOT NULL
          AND b.stop_lat IS NOT NULL AND b.stop_lon IS NOT NULL
          AND (a.location_type IS NULL OR a.location_type = ANY(?))
          AND (b.location_type IS NULL OR b.location_type = ANY(?))
        """;

    private static final String MEMBERS_DDL = """
        CREATE TEMP TABLE stop_merge_members (
            feed_id TEXT NOT NULL,
            stop_id TEXT NOT NULL,
            cluster_key TEXT NOT NULL,
            PRIMARY KEY (feed_id, stop_id)
        ) ON COMMIT DROP
        """;

    private static final String MEMBERS_INSERT = """
        INSERT INTO stop_merge_members (feed_id, stop_id, cluster_key) VALUES (?, ?, ?)
        """;

    private static final String DELETE_ALIASES_SQL = "DELETE FROM static_stop_aliases";

    private static final String DELETE_CLUSTERS_SQL = "DELETE FROM stop_clusters";

    /// One canonical row per matched cluster: the member with the highest score, where usage in
    /// stop_times dominates and field completeness breaks ties. The usage subquery joins the
    /// small member set against idx_static_stop_times_stop, so it never scans stop_times.
    private static final String CLUSTERS_INSERT_SQL = """
        WITH scored AS (
            SELECT m.cluster_key,
                   s.feed_id,
                   s.stop_id,
                   s.stop_name,
                   s.stop_lat,
                   s.stop_lon,
                   3 * ln(1 + coalesce(u.n, 0))
                       + 2 * (coalesce(s.stop_code, '') <> '')::int
                       + 2 * (coalesce(s.platform_code, '') <> '')::int
                       + 1 * (coalesce(s.stop_desc, '') <> '')::int
                       + 1 * (coalesce(s.zone_id, '') <> '')::int
                       + 1 * (s.wheelchair_boarding IS NOT NULL)::int
                       + 0.05 * length(s.stop_name) AS score
            FROM stop_merge_members m
            JOIN static_stops s ON s.feed_id = m.feed_id::feed_id_enum AND s.stop_id = m.stop_id
            LEFT JOIN (
                SELECT st.feed_id, st.stop_id, count(*) AS n
                FROM static_stop_times st
                JOIN stop_merge_members m ON m.feed_id::feed_id_enum = st.feed_id AND m.stop_id = st.stop_id
                GROUP BY st.feed_id, st.stop_id
            ) u ON u.feed_id = s.feed_id AND u.stop_id = s.stop_id
        ),
        best AS (
            SELECT *, row_number() OVER (
                PARTITION BY cluster_key ORDER BY score DESC, feed_id::text, stop_id
            ) AS rn
            FROM scored
        ),
        counts AS (
            SELECT cluster_key,
                   count(DISTINCT feed_id) AS feed_count,
                   count(*) AS member_count
            FROM scored
            GROUP BY cluster_key
        )
        INSERT INTO stop_clusters (stop_uid, stop_name, stop_lat, stop_lon, canonical_feed, canonical_stop_id, feed_count, member_count, computed_at)
        SELECT b.cluster_key, b.stop_name, b.stop_lat, b.stop_lon, b.feed_id, b.stop_id, c.feed_count, c.member_count, now()
        FROM best b
        JOIN counts c ON c.cluster_key = b.cluster_key
        WHERE b.rn = 1
        """;

    /// Every stop that matched nothing is its own cluster, so the aliases below always resolve.
    private static final String SINGLETON_CLUSTERS_INSERT_SQL = """
        INSERT INTO stop_clusters (stop_uid, stop_name, stop_lat, stop_lon, canonical_feed, canonical_stop_id, feed_count, member_count, computed_at)
        SELECT s.feed_id::text || chr(31) || s.stop_id, s.stop_name, s.stop_lat, s.stop_lon,
               s.feed_id, s.stop_id, 1, 1, now()
        FROM static_stops s
        WHERE NOT EXISTS (
            SELECT 1 FROM stop_merge_members m
            WHERE m.feed_id::feed_id_enum = s.feed_id AND m.stop_id = s.stop_id
        )
        """;

    private static final String ALIASES_INSERT_SQL = """
        INSERT INTO static_stop_aliases (feed_id, stop_id, stop_uid, is_canonical)
        SELECT s.feed_id,
               s.stop_id,
               coalesce(m.cluster_key, s.feed_id::text || chr(31) || s.stop_id),
               (s.feed_id = c.canonical_feed AND s.stop_id = c.canonical_stop_id)
        FROM static_stops s
        LEFT JOIN stop_merge_members m ON m.feed_id::feed_id_enum = s.feed_id AND m.stop_id = s.stop_id
        LEFT JOIN stop_clusters c ON c.stop_uid = coalesce(m.cluster_key, s.feed_id::text || chr(31) || s.stop_id)
        """;

    /// Read models for the api-app cluster views, maintained in this same transaction so
    /// readers never see a half-merged state (see V20261229_01__stop_read_models.sql).
    private static final String DELETE_STATION_FEEDS_SQL = "DELETE FROM stop_station_feeds";

    private static final String DELETE_STATIONS_SQL = "DELETE FROM stop_stations";

    /// One row per station-level fold target: each cluster folds into its canonical stop's
    /// parent station cluster, and DISTINCT ON keeps the station's own row when several
    /// clusters fold into it, so the name and position shown are the station's.
    private static final String STATIONS_INSERT_SQL = """
        INSERT INTO stop_stations (
            stop_uid, stop_name, stop_lat, stop_lon,
            canonical_feed, canonical_stop_id, feed_count, member_count, computed_at
        )
        SELECT DISTINCT ON (d.display_uid)
               d.display_uid,
               d.stop_name, d.stop_lat, d.stop_lon,
               d.canonical_feed, d.canonical_stop_id, d.feed_count, d.member_count,
               now()
        FROM (
            SELECT c.stop_uid, c.stop_name, c.stop_lat, c.stop_lon,
                   c.canonical_feed, c.canonical_stop_id, c.feed_count, c.member_count,
                   COALESCE(pa.stop_uid, c.stop_uid) AS display_uid
            FROM stop_clusters c
            LEFT JOIN static_stops s
                   ON s.feed_id = c.canonical_feed AND s.stop_id = c.canonical_stop_id
            LEFT JOIN static_stop_aliases pa
                   ON pa.feed_id = s.feed_id AND pa.stop_id = s.parent_station
        ) d
        ORDER BY d.display_uid, (d.stop_uid = d.display_uid) DESC, d.stop_uid
        """;

    /// Station -> feeds of its member clusters, preserving the pre-fold feed-filter
    /// semantics ("a station whose member clusters include this feed").
    private static final String STATION_FEEDS_INSERT_SQL = """
        INSERT INTO stop_station_feeds (stop_uid, feed_id)
        SELECT DISTINCT d.display_uid, a.feed_id
        FROM (
            SELECT c.stop_uid,
                   COALESCE(pa.stop_uid, c.stop_uid) AS display_uid
            FROM stop_clusters c
            LEFT JOIN static_stops s
                   ON s.feed_id = c.canonical_feed AND s.stop_id = c.canonical_stop_id
            LEFT JOIN static_stop_aliases pa
                   ON pa.feed_id = s.feed_id AND pa.stop_id = s.parent_station
        ) d
        JOIN static_stop_aliases a ON a.stop_uid = d.stop_uid
        """;

    private static final String STATE_UPSERT_SQL = """
        INSERT INTO stop_merge_state (feed_id, sha256)
        SELECT feed_id, sha256 FROM static_feeds
        ON CONFLICT (feed_id) DO UPDATE SET sha256 = EXCLUDED.sha256, merged_at = now()
        """;

    private static final String STATE_PRUNE_SQL = """
        DELETE FROM stop_merge_state
        WHERE feed_id NOT IN (SELECT feed_id FROM static_feeds)
        """;

    private static final String RUN_INSERT_SQL = """
        INSERT INTO stop_merge_runs (finished_at, pairs, clusters, aliases, outcome)
        VALUES (now(), ?, (SELECT count(*) FROM stop_clusters), (SELECT count(*) FROM static_stop_aliases), ?)
        """;

    private final DataSource dataSource;

    /// True when some feed has a loaded revision whose digest was never merged.
    public boolean mergeNeeded() throws SQLException {
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(MERGE_NEEDED_SQL);
                var rs = statement.executeQuery()) {
            rs.next();
            return rs.getBoolean(1);
        }
    }

    /// The cross-feed match candidates: pairs of stops from different feeds within
    /// {@code radiusMeters} whose normalized names are at least {@code nameThreshold} similar.
    ///
    /// @param radiusMeters maximum distance between the two stops, in meters
    /// @param nameThreshold minimum pg_trgm similarity of the normalized stop names
    /// @param locationTypes location_type values taking part in matching; blank always counts
    public List<StopPair> candidatePairs(double radiusMeters, double nameThreshold, List<Integer> locationTypes)
            throws SQLException {
        var pairs = new ArrayList<StopPair>();
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(PAIRS_SQL)) {
            var types = connection.createArrayOf("integer", locationTypes.toArray());
            statement.setDouble(1, radiusMeters);
            statement.setDouble(2, radiusMeters);
            statement.setDouble(3, nameThreshold);
            statement.setArray(4, types);
            statement.setArray(5, types);
            try (var rs = statement.executeQuery()) {
                while (rs.next()) {
                    pairs.add(new StopPair(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)));
                }
            }
        }
        return pairs;
    }

    /// Replaces the merge tables with the clustering of the given matched pairs, in one
    /// transaction: the matched members are staged in a temp table, clusters and aliases are
    /// rewritten in full, and every loaded feed's digest is recorded as merged. On failure the
    /// transaction rolls back and the previous merge stays in place.
    ///
    /// @param memberClusterKeys map of member key ({@link StopClusterer#key}) to cluster key;
    /// only stops that matched at least once appear
    /// @param pairCount number of matched pairs the map was built from
    /// @return the row counts written
    public MergeStats replaceMergeTables(Map<String, String> memberClusterKeys, int pairCount) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.createStatement()) {
                    statement.execute(MEMBERS_DDL);
                }
                try (var insert = connection.prepareStatement(MEMBERS_INSERT)) {
                    for (var entry : memberClusterKeys.entrySet()) {
                        var key = entry.getKey();
                        var separator = key.indexOf(StopClusterer.KEY_SEPARATOR);
                        insert.setString(1, key.substring(0, separator));
                        insert.setString(2, key.substring(separator + 1));
                        insert.setString(3, entry.getValue());
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
                int clusters;
                int aliases;
                try (var statement = connection.createStatement()) {
                    statement.execute(DELETE_ALIASES_SQL);
                    statement.execute(DELETE_CLUSTERS_SQL);
                    statement.execute(CLUSTERS_INSERT_SQL);
                    statement.execute(SINGLETON_CLUSTERS_INSERT_SQL);
                    aliases = statement.executeUpdate(ALIASES_INSERT_SQL);
                    statement.execute(DELETE_STATION_FEEDS_SQL);
                    statement.execute(DELETE_STATIONS_SQL);
                    statement.execute(STATIONS_INSERT_SQL);
                    statement.execute(STATION_FEEDS_INSERT_SQL);
                    clusters = countRows(statement, "stop_clusters");
                }
                try (var statement = connection.prepareStatement(STATE_UPSERT_SQL)) {
                    statement.executeUpdate();
                }
                try (var statement = connection.createStatement()) {
                    statement.execute(STATE_PRUNE_SQL);
                }
                try (var statement = connection.prepareStatement(RUN_INSERT_SQL)) {
                    statement.setInt(1, pairCount);
                    statement.setString(2, "ok");
                    statement.executeUpdate();
                }
                connection.commit();
                return new MergeStats(pairCount, clusters, aliases);
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    static int countRows(java.sql.Statement statement, String table) throws SQLException {
        try (var rs = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
