package org.example.gtfsynq.store.adapter.outbound.clickhouse;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.store.service.metrics.ClickHouseWriteMetrics;

/// Mirrors the static GTFS tables into ClickHouse after a revision commit, plus the one-time
/// startup backfill.
///
/// The mirror reads the committed rows back from PostgreSQL (via {@link ClickHouseCopy}), so
/// the ClickHouse copy is exactly what the partition swap published - no re-derivation, no
/// changes to the delicate staging/swap write path. Every static row carries the revision's
/// {@code loaded_at} as its ReplacingMergeTree version, and the {@code static_feeds} marker row
/// is written last: until the marker moves, queries keep resolving the previous revision, whose
/// rows are still present, so a reader never sees a half-mirrored feed.
///
/// Runs on a virtual thread: mirroring a large feed's stop_times can take minutes and must not
/// block the Kafka consumer thread that committed the revision.
@ApplicationScoped
@Slf4j
public class ClickHouseStaticMirror {

    /// Static tables mirrored per feed, in load order; the {@code static_feeds} marker is
    /// mirrored separately and last.
    private static final List<String> STATIC_TABLES = List.of(
            "static_agency",
            "static_stops",
            "static_routes",
            "static_trips",
            "static_stop_times",
            "static_calendar",
            "static_calendar_dates");

    private final ClickHouseCopy copy;
    private final DataSource postgres;
    private final DataSource clickHouse;
    private final ClickHouseWriteMetrics metrics;
    private final boolean enabled;
    private final boolean backfillRealtime;

    @Inject
    public ClickHouseStaticMirror(
            ClickHouseCopy copy,
            DataSource postgres,
            @io.quarkus.agroal.DataSource("click-house") DataSource clickHouse,
            ClickHouseWriteMetrics metrics,
            @ConfigProperty(name = "gtfsynq.clickhouse.enabled", defaultValue = "false") boolean enabled,
            @ConfigProperty(name = "gtfsynq.clickhouse.backfill-realtime", defaultValue = "true")
                    boolean backfillRealtime) {
        this.copy = copy;
        this.postgres = postgres;
        this.clickHouse = clickHouse;
        this.metrics = metrics;
        this.enabled = enabled;
        this.backfillRealtime = backfillRealtime;
    }

    /// Mirrors one feed's current revision asynchronously. Best-effort, like every dual-write.
    public void mirrorFeedAsync(String feedId) {
        if (!enabled) {
            return;
        }
        Thread.ofVirtual().name("clickhouse-static-" + feedId).start(() -> mirrorFeed(feedId));
    }

    /// Mirrors one feed's current revision synchronously (used by the backfill).
    public void mirrorFeed(String feedId) {
        if (!enabled) {
            return;
        }
        try {
            var start = System.nanoTime();
            var revision = currentRevision(feedId);
            if (revision == null) {
                return;
            }
            var extra = new LinkedHashMap<String, Object>();
            extra.put("loaded_at", revision.loadedAt());
            var rows = 0;
            for (var table : STATIC_TABLES) {
                rows += copy.copyWhere(
                        table, "gtfsynq." + table, "feed_id = CAST(? AS feed_id_enum)", List.of(feedId), extra);
            }
            // The marker moves last, flipping readers to the new revision in one step.
            copy.copyWhere(
                    "static_feeds",
                    "gtfsynq.static_feeds",
                    "feed_id = CAST(? AS feed_id_enum)",
                    List.of(feedId),
                    Map.of());
            metrics.recordWrite("static_feed", System.nanoTime() - start);
            metrics.recordRows("static_feed", rows);
            log.info("Mirrored static feed {} to ClickHouse ({} rows, revision {})", feedId, rows, revision.sha256());
        } catch (SQLException e) {
            metrics.recordFailure("static_feed");
            log.warn("Could not mirror static feed {} to ClickHouse", feedId, e);
        }
    }

    /// One-time backfill at startup: the feed-id enum and every static feed whose digest
    /// differs from the ClickHouse copy (or is missing there entirely).
    public void backfill() {
        if (!enabled) {
            return;
        }
        mirrorFeedIds();
        try (var readConnection = postgres.getConnection();
                var read = readConnection.createStatement();
                var rs = read.executeQuery("SELECT feed_id::text, sha256 FROM static_feeds")) {
            var pgFeeds = new LinkedHashMap<String, String>();
            while (rs.next()) {
                pgFeeds.put(rs.getString(1), rs.getString(2));
            }
            var chFeeds = new LinkedHashMap<String, String>();
            try (var chConnection = clickHouse.getConnection();
                    var chStatement = chConnection.createStatement();
                    var chRs = chStatement.executeQuery("SELECT feed_id, sha256 FROM gtfsynq.static_feeds FINAL")) {
                while (chRs.next()) {
                    chFeeds.put(chRs.getString(1), chRs.getString(2));
                }
            }
            for (var entry : pgFeeds.entrySet()) {
                if (!entry.getValue().equals(chFeeds.get(entry.getKey()))) {
                    log.info("Backfilling static feed {} into ClickHouse", entry.getKey());
                    mirrorFeed(entry.getKey());
                }
            }
        } catch (SQLException e) {
            log.warn("ClickHouse static backfill failed", e);
        }
    }

    /// Replaces the ClickHouse feed-id list with the Postgres enum values, so {@code feedIds()}
    /// can list them exactly like {@code enum_range()} does.
    private void mirrorFeedIds() {
        try (var readConnection = postgres.getConnection();
                var read = readConnection.createStatement();
                var rs = read.executeQuery("SELECT unnest(enum_range(NULL::feed_id_enum))::text")) {
            var ids = new java.util.ArrayList<String>();
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
            try (var chConnection = clickHouse.getConnection();
                    var statement = chConnection.createStatement()) {
                statement.execute("TRUNCATE TABLE gtfsynq.feed_ids");
                try (var insert = chConnection.prepareStatement("INSERT INTO gtfsynq.feed_ids (feed_id) VALUES (?)")) {
                    for (var id : ids) {
                        insert.setString(1, id);
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
            }
        } catch (SQLException e) {
            log.warn("Could not mirror the feed id enum to ClickHouse", e);
        }
    }

    /// One-time backfill of the realtime tables, only into empty ClickHouse tables, so the
    /// A/B comparison has data before any new feed poll arrives. New chunks keep flowing
    /// through the dual-write either way. Gated by gtfsynq.clickhouse.backfill-realtime.
    public void backfillRealtime() {
        if (!enabled || !backfillRealtime) {
            return;
        }
        for (var table : List.of(
                "rt_trip_updates_meta", "rt_stop_time_updates_ht", "rt_trip_updates_hot", "rt_stop_time_updates_hot")) {
            try {
                if (countRows(table) > 0) {
                    continue;
                }
                var start = System.nanoTime();
                var rows = copy.copyAll(table, "gtfsynq." + table);
                metrics.recordWrite("realtime_backfill", System.nanoTime() - start);
                metrics.recordRows(table, rows);
                log.info("Backfilled {} rows of {} into ClickHouse", rows, table);
            } catch (SQLException e) {
                metrics.recordFailure("realtime_backfill");
                log.warn("Could not backfill {} into ClickHouse", table, e);
            }
        }
    }

    private long countRows(String table) throws SQLException {
        try (var connection = clickHouse.getConnection();
                var statement = connection.createStatement();
                var rs = statement.executeQuery("SELECT count() FROM gtfsynq." + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private record Revision(String sha256, Timestamp loadedAt) {}

    private Revision currentRevision(String feedId) throws SQLException {
        try (var connection = postgres.getConnection();
                var statement = connection.prepareStatement(
                        "SELECT sha256, loaded_at FROM static_feeds WHERE feed_id = CAST(? AS feed_id_enum)")) {
            statement.setString(1, feedId);
            try (var rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Revision(rs.getString(1), rs.getTimestamp(2));
            }
        }
    }
}
