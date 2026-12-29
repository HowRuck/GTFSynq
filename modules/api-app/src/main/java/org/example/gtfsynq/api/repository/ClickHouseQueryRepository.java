package org.example.gtfsynq.api.repository;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.backend.QueryBackend;
import org.example.gtfsynq.api.dto.FeedHealthDto;
import org.example.gtfsynq.api.dto.OverviewDto;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.RouteDto;
import org.example.gtfsynq.api.dto.StaticFeedDto;
import org.example.gtfsynq.api.dto.StationBoardEntryDto;
import org.example.gtfsynq.api.dto.StopClusterDto;
import org.example.gtfsynq.api.dto.StopDto;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.example.gtfsynq.api.dto.TripDto;
import org.example.gtfsynq.api.dto.TripMarkerDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;
import org.example.gtfsynq.api.dto.ValidationSampleDto;
import org.example.gtfsynq.api.observability.Timed;

/// ClickHouse implementation of the read API for the A/B test (docs/clickhouse-evaluation.md).
///
/// {@link GtfsQueryRepository} (PostgreSQL) is the semantic reference; this class answers the same
/// questions with flat ClickHouse-native SQL plus small batched enrichment queries assembled in
/// Java - the pattern {@link TripStopMerge} already uses. The Postgres query shapes exist for
/// Postgres planner and index reasons and are deliberately NOT replicated: no UNION ALL filter
/// branches, no reltuples-driven page-form choice, no LATERAL probes, no MATERIALIZED CTEs, no
/// WITH RECURSIVE, no jsonb_agg/array_agg nesting, no correlated subqueries (ClickHouse 26.11
/// rejects them for joined columns anyway). Per-method comments note each simplification.
///
/// Store differences every query reproduces deliberately:
///
/// * ReplacingMergeTree dedups only at merge time, so every read of those tables uses
///   {@code FINAL}; static tables additionally keep every loaded revision, so their reads filter
///   to the current one with {@link #currentRevision(String)} (Postgres replaces a feed's rows on
///   reload).
/// * Every statement carries {@code SETTINGS join_use_nulls=1} so unmatched outer joins yield
///   NULL like standard SQL instead of type defaults.
/// * rt_trip_live_key, rt_trip_latest_stop and rt_trip_terminal_stop do not exist here; the same
///   state is derived per query with window functions and argMax aggregates over the base tables,
///   mirroring store-app's TripUpdateRepository derivations.
/// * Postgres resolves {@code local timestamp AT TIME ZONE agency_timezone} per row; ClickHouse
///   requires constant zone arguments, so those conversions (live trip scheduled start/end, marker
///   ended-grace, station board gap fill) run in Java with the same ZoneId rules the Postgres
///   repository uses for scheduledStops. Time columns are read as seconds (toInt32) so values past
///   24:00:00 survive JDBC, which maps Time to java.sql.Time and would wrap them.
/// * The ClickHouse static_feeds has no route/stop/trip counters and no HTTP validator columns:
///   overview() counts the current static revisions directly and staticFeeds() returns null
///   validators for static rows.
@ApplicationScoped
@Timed
public class ClickHouseQueryRepository implements QueryBackend {

    private static final int MAX_PAGE_SIZE = 200;

    /// Upper bound that keeps OFFSET pagination bounded (and avoids int overflow).
    private static final int MAX_PAGE = 100_000;

    private static final int MIN_SEARCH_LENGTH = 3;

    private static final int MAX_SEARCH_LENGTH = 100;

    private static final long OVERVIEW_CACHE_NANOS = TimeUnit.SECONDS.toNanos(10);

    /// Appended to every statement: unmatched outer-join cells become NULL (standard SQL and
    /// PostgreSQL behaviour) instead of the column type's default value.
    private static final String NULL_JOINS = " SETTINGS join_use_nulls=1";

    /// When a stop's event happens, for the hot stop rows aliased {@code s}: identical to the
    /// STOP_EVENT_TIME expression store-app uses to materialize rt_trip_latest_stop in Postgres.
    /// A NULL delay propagates through the addition exactly like the strict make_interval() does.
    private static final String STOP_EVENT_TIME = """
        coalesce(s.effective_arrival_time, s.effective_departure_time, s.arrival_time, s.departure_time,
                 s.scheduled_arrival_time + s.arrival_delay,
                 s.scheduled_departure_time + s.departure_delay,
                 s.scheduled_arrival_time, s.scheduled_departure_time)\
        """;

    /// The descriptor search predicate. The Postgres ILIKE with an escaped %term% pattern is a
    /// plain case-insensitive substring match, which positionCaseInsensitiveUTF8 expresses without
    /// any escaping (the UTF8 variant folds non-ASCII like the Postgres locale-aware ILIKE).
    private static final String SEARCH_CONDITION =
            "positionCaseInsensitiveUTF8(concat(ifNull(m.entity_id, ''), ' ', ifNull(m.trip_id, ''), ' ',"
                    + " ifNull(m.route_id, '')), ?) > 0";

    /// The flat FROM of every live trip query: hot row, descriptor and the static display joins at
    /// the current revision. The effective route is coalesce(t.route_id, m.route_id) - the static
    /// schedule's route when the trip exists there, else the published one - and the agency behind
    /// it is coalesce(r.agency_id, '') (NULL agency_id means the feed's single '' agency). That is
    /// the resolution the Postgres filter branches collectively apply, so filters on these joined
    /// values replace its eight UNION ALL branches and reltuples-driven page-form choice.
    private static final String LIVE_FROM =
            """
            FROM gtfsynq.rt_trip_updates_hot AS h FINAL
            JOIN gtfsynq.rt_trip_updates_meta AS m FINAL ON m.id = h.trip_update_id
            LEFT JOIN gtfsynq.static_trips AS t FINAL
                   ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id AND %1$s
            LEFT JOIN gtfsynq.static_routes AS r FINAL
                   ON r.feed_id = h.feed_id AND r.route_id = coalesce(t.route_id, m.route_id) AND %2$s
            LEFT JOIN gtfsynq.static_agency AS a FINAL
                   ON a.feed_id = h.feed_id AND a.agency_id = coalesce(r.agency_id, '') AND %3$s
            """.formatted(currentRevision("t"), currentRevision("r"), currentRevision("a"));

    /// The columns of a live trip page row that the flat joins provide directly. The per-trip
    /// values that would fan out (stop count, delay, latest stop, scheduled start/end) are fetched
    /// separately by {@link #enrichLive}.
    private static final String LIVE_PAGE_SELECT = """
        SELECT h.trip_update_id AS trip_update_id, h.feed_id AS feed_id, h.feed_ts AS feed_ts,
               h.last_seen_at AS last_seen_at, m.entity_id AS entity_id, m.trip_id AS trip_id,
               m.route_id AS route_id, m.start_date AS start_date,
               toInt32(m.start_time) AS start_time_seconds,
               m.start_time_overflow_days AS start_time_overflow_days,
               t.trip_short_name AS trip_short_name, r.route_short_name AS route_short_name,
               r.route_long_name AS route_long_name, r.route_type AS route_type,
               a.agency_name AS agency_name, ifNull(a.agency_timezone, 'UTC') AS agency_timezone
        """;

    private static final Map<String, String> ROUTE_SORTS = Map.of(
            "routeId", "route_id",
            "shortName", "route_short_name",
            "longName", "route_long_name",
            "routeType", "route_type");

    private static final Map<String, String> STOP_SORTS =
            Map.of("stopId", "stop_id", "stopName", "stop_name", "locationType", "location_type");

    private static final Map<String, String> STOP_CLUSTER_SORTS = Map.of(
            "stopName", "c.stop_name",
            "canonicalFeed", "c.canonical_feed",
            "canonicalStopId", "c.canonical_stop_id",
            "feedCount", "c.feed_count",
            "memberCount", "c.member_count");

    private static final Map<String, String> TRIP_SORTS =
            Map.of("tripId", "trip_id", "routeId", "route_id", "serviceId", "service_id");

    private static final Map<String, String> LIVE_SORTS = Map.of(
            "lastSeenAt", "h.last_seen_at",
            "feedTs", "h.feed_ts",
            "tripId", "m.trip_id",
            "routeId", "m.route_id");

    private static final Map<String, String> FEED_SORTS = Map.of(
            "feedId", "feed_id",
            "country", "country",
            "kind", "kind",
            "pollStatus", "poll_status",
            "size", "size_bytes",
            "ingestedAt", "ingested_at",
            "loadedAt", "loaded_at");

    private final DataSource clickHouse;

    /// How long a trip stays on the map after reaching its final stop.
    private final long endedGraceSeconds;

    private volatile OverviewDto cachedOverview;

    private volatile long cachedOverviewAt;

    @Inject
    public ClickHouseQueryRepository(
            @io.quarkus.agroal.DataSource("click-house") DataSource clickHouse,
            @ConfigProperty(name = "gtfsynq.api.markers.ended-grace", defaultValue = "5m") Duration endedGrace) {
        this.clickHouse = clickHouse;
        this.endedGraceSeconds = Math.max(0, endedGrace.toSeconds());
    }

    /// Filter keeping only the current revision of a static table: a feed's rows belong to the
    /// max(loaded_at) revision recorded in static_feeds. Postgres deletes the previous revision
    /// on reload, so its queries need no such filter. The read itself dedups with FINAL, so a
    /// revision copied twice (a restart between the table copies and the marker write) cannot
    /// double-count.
    private static String currentRevision(String alias) {
        var prefix = alias.isEmpty() ? "" : alias + ".";
        return "(" + prefix + "feed_id, " + prefix + "loaded_at) IN "
                + "(SELECT feed_id, max(loaded_at) FROM gtfsynq.static_feeds FINAL GROUP BY feed_id)";
    }

    /// Health state of a feed from its last poll, on the columns of the given alias (empty for
    /// unqualified); the rules match the overview health tiles and the Postgres FEED_STATE.
    private static String feedState(String alias) {
        var p = alias.isEmpty() ? "" : alias + ".";
        return "CASE WHEN " + p + "last_status IS NULL THEN 'unknown'"
                + " WHEN " + p + "last_status IN ('HTTP_ERROR', 'ERROR') THEN 'error'"
                + " WHEN " + p + "last_status = 'RATE_LIMITED' OR " + p
                + "last_polled_at < now() - INTERVAL 15 MINUTE THEN 'warning' ELSE 'healthy' END";
    }

    @Override
    public OverviewDto overview() {
        var now = System.nanoTime();
        var cached = cachedOverview;
        if (cached != null && now - cachedOverviewAt < OVERVIEW_CACHE_NANOS) {
            return cached;
        }

        // Simplification: the ClickHouse static_feeds carries no maintained route/stop/trip
        // counters, so the current revisions are counted directly instead of summed from
        // static_feeds; every ReplacingMergeTree read uses FINAL. maxOrNull keeps the
        // empty-hot-table case NULL like Postgres, where max() over zero rows returns the
        // type default (the epoch) instead.
        var rev = currentRevision("");
        var sql = """
            SELECT (SELECT uniqExact(feed_id) FROM gtfsynq.static_feeds FINAL),
                   (SELECT count() FROM gtfsynq.static_routes FINAL WHERE %1$s),
                   (SELECT count() FROM gtfsynq.static_stops FINAL WHERE %1$s),
                   (SELECT count() FROM gtfsynq.static_trips FINAL WHERE %1$s),
                   (SELECT count() FROM gtfsynq.rt_trip_updates_hot FINAL),
                   (SELECT count() FROM gtfsynq.rt_stop_time_updates_hot FINAL),
                   (SELECT maxOrNull(last_seen_at) FROM gtfsynq.rt_trip_updates_hot FINAL)
            """.formatted(rev);
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql + NULL_JOINS);
                var rs = statement.executeQuery()) {
            rs.next();
            var result = new OverviewDto(
                    rs.getLong(1),
                    rs.getLong(2),
                    rs.getLong(3),
                    rs.getLong(4),
                    rs.getLong(5),
                    rs.getLong(6),
                    rs.getObject(7, OffsetDateTime.class),
                    feedHealth(connection, "static"),
                    feedHealth(connection, "realtime"));
            cachedOverview = result;
            cachedOverviewAt = now;
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load overview", e);
        }
    }

    /// Counts the feeds of one kind by the state of their last poll. Static feeds are the loaded
    /// revisions joined to their latest poll (LIMIT 1 BY feed_id replaces the Postgres LATERAL);
    /// realtime feeds are their own poll rows, deduplicated with FINAL like the Postgres primary
    /// key read.
    private static FeedHealthDto feedHealth(Connection connection, String kind) throws SQLException {
        var sql = switch (kind) {
            case "static" -> """
                SELECT %s AS state, count()
                FROM (SELECT DISTINCT feed_id FROM gtfsynq.static_feeds FINAL) f
                LEFT JOIN (
                    SELECT feed_id, last_status, last_polled_at
                    FROM gtfsynq.feed_poll_state FINAL
                    WHERE kind = 'static'
                    ORDER BY last_polled_at DESC
                    LIMIT 1 BY feed_id
                ) p ON p.feed_id = f.feed_id
                GROUP BY state
                """.formatted(feedState("p"));
            case "realtime" -> """
                SELECT %s AS state, count()
                FROM gtfsynq.feed_poll_state FINAL
                WHERE kind = 'realtime'
                GROUP BY state
                """.formatted(feedState(""));
            default -> throw new IllegalArgumentException("Unknown feed kind " + kind);
        };
        Map<String, Long> counts = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql + NULL_JOINS);
                var rs = statement.executeQuery()) {
            while (rs.next()) {
                counts.put(rs.getString(1), rs.getLong(2));
            }
        }
        return FeedHealthDto.of(counts);
    }

    @Override
    public List<String> feedIds() {
        // Probe the mirrored enum values instead of scanning the (potentially large) hot table,
        // exactly like the Postgres enum_range() probe.
        var sql = """
            SELECT DISTINCT f.feed_id
            FROM gtfsynq.feed_ids AS f FINAL
            WHERE EXISTS (SELECT 1 FROM gtfsynq.static_feeds AS s FINAL WHERE s.feed_id = f.feed_id)
               OR EXISTS (SELECT 1 FROM gtfsynq.rt_trip_updates_hot AS h FINAL WHERE h.feed_id = f.feed_id)
            ORDER BY f.feed_id
            """;
        List<String> feedIds = new ArrayList<>();
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql + NULL_JOINS);
                var rs = statement.executeQuery()) {
            while (rs.next()) {
                feedIds.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list feeds", e);
        }
        return feedIds;
    }

    @Override
    public PageResponse<StaticFeedDto> staticFeeds(int page, int size) {
        return staticFeeds(page, size, false, null, null, null, null, null);
    }

    /// Pages the feed list with one flat query over static_feeds + feed_poll_state (LIMIT 1 BY
    /// replaces the Postgres latest-poll LATERAL), then enriches the page rows in Java with three
    /// batched queries - agency names, latest ingestion run, violation samples - instead of the
    /// Postgres jsonb_agg/array_agg lateral nesting. Simplification: the ClickHouse static_feeds
    /// has no validator columns, so static rows return null validators.
    @Override
    public PageResponse<StaticFeedDto> staticFeeds(
            int page,
            int size,
            boolean includeRealtime,
            String feedId,
            String search,
            String kind,
            String sort,
            String direction) {
        var rows = feedRows(includeRealtime, kind);

        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("feed_id = ?");
            parameters.add(feedId);
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add("positionCaseInsensitive(feed_id, ?) > 0");
            parameters.add(searchTerm);
        }
        if (hasText(kind)) {
            conditions.add("kind = ?");
            parameters.add(kind);
        }
        var where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        var order = orderBy(sortColumn(FEED_SORTS, sort, "loaded_at"), direction, "feed_id ASC");

        var pageRows = page(
                "SELECT * FROM (" + rows + ") feeds" + where,
                "SELECT count() FROM (" + rows + ") feeds" + where,
                parameters,
                order,
                page,
                size,
                ClickHouseQueryRepository::feedRow,
                true);
        return new PageResponse<>(
                enrichFeeds(pageRows.items()),
                pageRows.page(),
                pageRows.size(),
                pageRows.total(),
                pageRows.totalPages());
    }

    /// The rows the feed list pages over: the static archive rows with their latest poll, plus the
    /// polled realtime feeds when they are asked for. Agency names, ingestion runs and validation
    /// samples are not joined here - enrichFeeds fetches them for the page rows only.
    private static String feedRows(boolean includeRealtime, String kind) {
        var rows = """
            SELECT f.feed_id AS feed_id, fr.country AS country, f.sha256 AS sha256, f.bucket AS bucket,
                   f.object_key AS object_key, f.source_url AS source_url,
                   CAST(NULL AS Nullable(String)) AS object_etag,
                   CAST(NULL AS Nullable(String)) AS source_etag,
                   CAST(NULL AS Nullable(String)) AS source_last_modified,
                   f.size_bytes AS size_bytes, f.ingested_at AS ingested_at, f.loaded_at AS loaded_at,
                   'static' AS kind, CAST(p.last_status AS Nullable(String)) AS poll_status,
                   CAST(p.last_polled_at AS Nullable(DateTime64(3))) AS last_polled_at
            FROM gtfsynq.static_feeds AS f FINAL
            LEFT JOIN gtfsynq.feeds AS fr FINAL ON fr.feed_id = f.feed_id
            LEFT JOIN (
                SELECT feed_id, last_status, last_polled_at
                FROM gtfsynq.feed_poll_state FINAL
                WHERE kind = 'static'
                ORDER BY last_polled_at DESC
                LIMIT 1 BY feed_id
            ) p ON p.feed_id = f.feed_id
            """;
        // Polled GTFS-RT feeds have no stored archive: bucket and object key are empty, sha256 is
        // the digest of the last body, ingested_at is the last poll that brought a new body and
        // loaded_at the last poll of any outcome.
        if (includeRealtime || "realtime".equals(kind)) {
            rows += """
                UNION ALL
                SELECT r.feed_id AS feed_id, fr.country AS country, coalesce(r.sha256, '') AS sha256,
                       '' AS bucket, '' AS object_key,
                       CAST(r.source_url AS Nullable(String)) AS source_url,
                       CAST(NULL AS Nullable(String)) AS object_etag, r.source_etag AS source_etag,
                       r.source_last_modified AS source_last_modified,
                       r.size_bytes AS size_bytes,
                       coalesce(r.last_changed_at, r.last_polled_at) AS ingested_at,
                       r.last_polled_at AS loaded_at,
                       'realtime' AS kind, CAST(r.last_status AS Nullable(String)) AS poll_status,
                       CAST(r.last_polled_at AS Nullable(DateTime64(3))) AS last_polled_at
                FROM gtfsynq.feed_poll_state AS r FINAL
                LEFT JOIN gtfsynq.feeds AS fr FINAL ON fr.feed_id = r.feed_id
                WHERE r.kind = 'realtime'
                """;
        }
        return rows;
    }

    /// One paged feed row before enrichment.
    private record FeedRow(
            String feedId,
            String country,
            String sha256,
            String bucket,
            String objectKey,
            String sourceUrl,
            String objectEtag,
            String sourceEtag,
            String sourceLastModified,
            long sizeBytes,
            OffsetDateTime ingestedAt,
            OffsetDateTime loadedAt,
            String kind,
            String pollStatus,
            OffsetDateTime lastPolledAt) {}

    private static FeedRow feedRow(ResultSet rs) throws SQLException {
        return new FeedRow(
                rs.getString("feed_id"),
                rs.getString("country"),
                rs.getString("sha256"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getString("source_url"),
                rs.getString("object_etag"),
                rs.getString("source_etag"),
                rs.getString("source_last_modified"),
                rs.getLong("size_bytes"),
                offsetDateTime(rs, "ingested_at"),
                offsetDateTime(rs, "loaded_at"),
                rs.getString("kind"),
                rs.getString("poll_status"),
                offsetDateTime(rs, "last_polled_at"));
    }

    /// The latest ingestion run of a feed, as fetched by enrichFeeds.
    private record RunInfo(
            long runId,
            String stage,
            OffsetDateTime startedAt,
            OffsetDateTime finishedAt,
            String outcome,
            Long violations,
            Long skippedRows,
            Long warnings) {}

    /// Assembles the page DTOs from the flat rows plus three batched enrichment queries, each
    /// restricted to the page's ids: agency names (ordered by agency_id like the Postgres
    /// array_agg), the latest ingestion run per feed (row_number window for the Postgres
    /// latest-run lateral), and that run's violation samples (ordered by file, line).
    private List<StaticFeedDto> enrichFeeds(List<FeedRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        try (Connection connection = clickHouse.getConnection()) {
            var feedIds = rows.stream()
                    .filter(row -> "static".equals(row.kind()))
                    .map(FeedRow::feedId)
                    .distinct()
                    .toList();

            Map<String, List<String>> agencyNames = new HashMap<>();
            Map<String, RunInfo> runs = new HashMap<>();
            if (!feedIds.isEmpty()) {
                var inList = placeholders(feedIds.size());
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT feed_id, agency_name FROM gtfsynq.static_agency FINAL WHERE "
                                + currentRevision("") + " AND feed_id IN (" + inList + ")"
                                + " ORDER BY feed_id, agency_id" + NULL_JOINS)) {
                    bindStrings(statement, feedIds);
                    try (ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            agencyNames
                                    .computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                                    .add(rs.getString(2));
                        }
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT feed_id, run_id, stage, started_at, finished_at, outcome,
                           violations, skipped_rows, warnings
                    FROM (
                        SELECT feed_id, run_id, stage, started_at, finished_at, outcome,
                               violations, skipped_rows, warnings,
                               row_number() OVER (PARTITION BY feed_id ORDER BY started_at DESC) AS rn
                        FROM gtfsynq.static_ingestion_runs FINAL
                        WHERE feed_id IN (%s)
                    ) WHERE rn = 1
                    """.formatted(inList) + NULL_JOINS)) {
                    bindStrings(statement, feedIds);
                    try (ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            runs.put(
                                    rs.getString(1),
                                    new RunInfo(
                                            rs.getLong(2),
                                            rs.getString(3),
                                            offsetDateTime(rs, "started_at"),
                                            offsetDateTime(rs, "finished_at"),
                                            rs.getString(6),
                                            nullableLong(rs, "violations"),
                                            nullableLong(rs, "skipped_rows"),
                                            nullableLong(rs, "warnings")));
                        }
                    }
                }
            }

            Map<Long, List<ValidationSampleDto>> samples = new HashMap<>();
            var runIds = runs.values().stream().map(RunInfo::runId).toList();
            if (!runIds.isEmpty()) {
                try (PreparedStatement statement =
                        connection.prepareStatement("SELECT run_id, file, line, field, message, type, severity"
                                + " FROM gtfsynq.static_ingestion_violations WHERE run_id IN ("
                                + placeholders(runIds.size()) + ") ORDER BY run_id, file, line" + NULL_JOINS)) {
                    bindLongs(statement, runIds);
                    try (ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            samples.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                                    .add(new ValidationSampleDto(
                                            rs.getString(2),
                                            rs.getLong(3),
                                            rs.getString(4),
                                            rs.getString(5),
                                            rs.getString(6),
                                            rs.getString(7)));
                        }
                    }
                }
            }

            var items = new ArrayList<StaticFeedDto>(rows.size());
            for (var row : rows) {
                // Realtime rows carry no archive, agencies or ingestion run (the Postgres
                // realtime branch selects NULL for all of them).
                var isStatic = "static".equals(row.kind());
                var run = isStatic ? runs.get(row.feedId()) : null;
                items.add(new StaticFeedDto(
                        row.feedId(),
                        row.country(),
                        row.sha256(),
                        row.bucket(),
                        row.objectKey(),
                        row.sourceUrl(),
                        row.objectEtag(),
                        row.sourceEtag(),
                        row.sourceLastModified(),
                        row.sizeBytes(),
                        row.ingestedAt(),
                        row.loadedAt(),
                        isStatic ? agencyNames.getOrDefault(row.feedId(), List.of()) : List.of(),
                        row.kind(),
                        row.pollStatus(),
                        row.lastPolledAt(),
                        run == null ? null : run.stage(),
                        run == null ? null : run.startedAt(),
                        run == null ? null : run.finishedAt(),
                        run == null ? null : run.outcome(),
                        run == null ? null : run.violations(),
                        run == null ? null : run.skippedRows(),
                        run == null ? null : run.warnings(),
                        run == null ? List.of() : samples.getOrDefault(run.runId(), List.of())));
            }
            return items;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    @Override
    public List<String> agencyNames(String feedId) {
        var filter = hasText(feedId) ? " AND feed_id = ?" : "";
        var sql = "SELECT DISTINCT agency_name FROM gtfsynq.static_agency FINAL WHERE " + currentRevision("") + filter
                + " ORDER BY agency_name" + NULL_JOINS;
        List<String> names = new ArrayList<>();
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql)) {
            if (hasText(feedId)) {
                statement.setString(1, feedId);
            }
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list agencies", e);
        }
        return names;
    }

    @Override
    public PageResponse<RouteDto> routes(
            String feedId, String search, Integer routeType, int page, int size, String sort, String direction) {
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("feed_id = ?");
            parameters.add(feedId);
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add("positionCaseInsensitiveUTF8(concat(route_id, ' ', ifNull(route_short_name, ''), ' ',"
                    + " ifNull(route_long_name, '')), ?) > 0");
            parameters.add(searchTerm);
        }
        if (routeType != null) {
            conditions.add("route_type = ?");
            parameters.add(routeType);
        }

        var and = conditions.isEmpty() ? "" : " AND " + String.join(" AND ", conditions);
        var rev = currentRevision("");
        var select = "SELECT feed_id, route_id, route_short_name, route_long_name, route_type, route_color,"
                + " route_text_color FROM gtfsynq.static_routes FINAL WHERE " + rev + and;
        var count = "SELECT count() FROM gtfsynq.static_routes FINAL WHERE " + rev + and;
        var order = orderBy(sortColumn(ROUTE_SORTS, sort, "route_id"), direction, "route_id ASC");
        return page(
                select,
                count,
                parameters,
                order,
                page,
                size,
                rs -> new RouteDto(
                        rs.getString("feed_id"),
                        rs.getString("route_id"),
                        rs.getString("route_short_name"),
                        rs.getString("route_long_name"),
                        rs.getInt("route_type"),
                        rs.getString("route_color"),
                        rs.getString("route_text_color")),
                true);
    }

    @Override
    public PageResponse<StopDto> stops(
            String feedId, String search, Integer locationType, int page, int size, String sort, String direction) {
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("feed_id = ?");
            parameters.add(feedId);
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add("positionCaseInsensitiveUTF8(concat(stop_id, ' ', stop_name), ?) > 0");
            parameters.add(searchTerm);
        }
        if (locationType != null) {
            conditions.add("location_type = ?");
            parameters.add(locationType);
        }

        var and = conditions.isEmpty() ? "" : " AND " + String.join(" AND ", conditions);
        var rev = currentRevision("");
        var select = "SELECT feed_id, stop_id, stop_name, stop_lat, stop_lon, location_type, parent_station"
                + " FROM gtfsynq.static_stops FINAL WHERE " + rev + and;
        var count = "SELECT count() FROM gtfsynq.static_stops FINAL WHERE " + rev + and;
        var order = orderBy(sortColumn(STOP_SORTS, sort, "stop_name"), direction, "stop_id ASC");
        return page(
                select,
                count,
                parameters,
                order,
                page,
                size,
                rs -> new StopDto(
                        rs.getString("feed_id"),
                        rs.getString("stop_id"),
                        rs.getString("stop_name"),
                        nullableDouble(rs, "stop_lat"),
                        nullableDouble(rs, "stop_lon"),
                        nullableInt(rs, "location_type"),
                        rs.getString("parent_station")),
                true);
    }

    /// The merged view of stops across feeds: one flat GROUP BY query over stop_clusters and
    /// static_stop_aliases (both fully replaced per merge run, so no revision filter), filters as
    /// plain WHERE conditions. The station-level fold uses a row_number() window instead of the
    /// Postgres DISTINCT ON over a nested aggregate - same rule (per display station keep the
    /// station's own row, else the smallest stop_uid), filters still applied before the fold.
    @Override
    public PageResponse<StopClusterDto> stopClusters(
            String feedId,
            String search,
            Integer minMemberCount,
            Integer maxMemberCount,
            Integer minFeedCount,
            boolean stationLevel,
            int page,
            int size,
            String sort,
            String direction) {
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            // A feed filter keeps only clusters that contain a stop of that feed.
            conditions.add("c.stop_uid IN (SELECT stop_uid FROM gtfsynq.static_stop_aliases WHERE feed_id = ?)");
            parameters.add(feedId);
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add("positionCaseInsensitiveUTF8(concat(c.stop_uid, ' ', c.stop_name, ' ',"
                    + " c.canonical_stop_id), ?) > 0");
            parameters.add(searchTerm);
        }
        if (minMemberCount != null) {
            conditions.add("c.member_count >= ?");
            parameters.add(minMemberCount);
        }
        if (maxMemberCount != null) {
            conditions.add("c.member_count <= ?");
            parameters.add(maxMemberCount);
        }
        if (minFeedCount != null) {
            conditions.add("c.feed_count >= ?");
            parameters.add(minFeedCount);
        }

        var aggregate = """
            SELECT c.stop_uid AS stop_uid, c.stop_name AS stop_name, c.stop_lat AS stop_lat,
                   c.stop_lon AS stop_lon, c.canonical_feed AS canonical_feed,
                   c.canonical_stop_id AS canonical_stop_id, c.feed_count AS feed_count,
                   count(a.stop_id) AS member_count
            FROM gtfsynq.stop_clusters c
            LEFT JOIN gtfsynq.static_stop_aliases a ON a.stop_uid = c.stop_uid
            GROUP BY c.stop_uid, c.stop_name, c.stop_lat, c.stop_lon, c.canonical_feed, c.canonical_stop_id, c.feed_count
            """;
        var order = orderBy(sortColumn(STOP_CLUSTER_SORTS, sort, "c.stop_name"), direction, "c.stop_uid ASC");
        RowMapper<StopClusterDto> mapper = rs -> new StopClusterDto(
                rs.getString("stop_uid"),
                rs.getString("stop_name"),
                nullableDouble(rs, "stop_lat"),
                nullableDouble(rs, "stop_lon"),
                rs.getString("canonical_feed"),
                rs.getString("canonical_stop_id"),
                rs.getInt("feed_count"),
                rs.getLong("member_count"));
        if (!stationLevel) {
            var where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
            return page(
                    "SELECT * FROM (" + aggregate + ") c" + where,
                    "SELECT count() FROM (" + aggregate + ") c" + where,
                    parameters,
                    order,
                    page,
                    size,
                    mapper,
                    true);
        }
        // Station level: fold each cluster into its canonical stop's parent station cluster. The
        // filters apply before the fold, so a name only a platform carries still finds its
        // station; the window keeps the station's own row when several clusters fold into it, so
        // the name and position shown are the station's. The where is embedded because the page
        // helper would append it after the fold, and the count repeats the folded query.
        var where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        var folded = """
            SELECT d.display_uid AS stop_uid, d.stop_name AS stop_name, d.stop_lat AS stop_lat,
                   d.stop_lon AS stop_lon, d.canonical_feed AS canonical_feed,
                   d.canonical_stop_id AS canonical_stop_id, d.feed_count AS feed_count,
                   d.member_count AS member_count
            FROM (
                SELECT c.stop_uid AS stop_uid, c.stop_name AS stop_name, c.stop_lat AS stop_lat,
                       c.stop_lon AS stop_lon, c.canonical_feed AS canonical_feed,
                       c.canonical_stop_id AS canonical_stop_id, c.feed_count AS feed_count,
                       c.member_count AS member_count,
                       coalesce(pa.stop_uid, c.stop_uid) AS display_uid,
                       row_number() OVER (
                           PARTITION BY coalesce(pa.stop_uid, c.stop_uid)
                           ORDER BY (c.stop_uid = coalesce(pa.stop_uid, c.stop_uid)) DESC, c.stop_uid) AS rn
                FROM (%1$s) c
                LEFT JOIN gtfsynq.static_stops AS s FINAL
                       ON s.feed_id = c.canonical_feed AND s.stop_id = c.canonical_stop_id AND %2$s
                LEFT JOIN gtfsynq.static_stop_aliases pa
                       ON pa.feed_id = s.feed_id AND pa.stop_id = s.parent_station
                %3$s
            ) d
            WHERE d.rn = 1
            """.formatted(aggregate, currentRevision("s"), where);
        return page(
                "SELECT * FROM (" + folded + ") c",
                "SELECT count() FROM (" + folded + ") c",
                parameters,
                order,
                page,
                size,
                mapper,
                true);
    }

    @Override
    public PageResponse<TripDto> trips(
            String feedId, String search, Integer directionId, int page, int size, String sort, String direction) {
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("feed_id = ?");
            parameters.add(feedId);
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add("positionCaseInsensitiveUTF8(concat(trip_id, ' ', route_id, ' ', service_id), ?) > 0");
            parameters.add(searchTerm);
        }
        if (directionId != null) {
            conditions.add("direction_id = ?");
            parameters.add(directionId);
        }

        var and = conditions.isEmpty() ? "" : " AND " + String.join(" AND ", conditions);
        var rev = currentRevision("");
        var select =
                "SELECT feed_id, trip_id, route_id, service_id, direction_id FROM gtfsynq.static_trips FINAL WHERE "
                        + rev + and;
        var count = "SELECT count() FROM gtfsynq.static_trips FINAL WHERE " + rev + and;
        var order = orderBy(sortColumn(TRIP_SORTS, sort, "trip_id"), direction, "trip_id ASC");
        return page(
                select,
                count,
                parameters,
                order,
                page,
                size,
                rs -> new TripDto(
                        rs.getString("feed_id"),
                        rs.getString("trip_id"),
                        rs.getString("route_id"),
                        rs.getString("service_id"),
                        nullableInt(rs, "direction_id")),
                true);
    }

    /// Pages the live trip updates with ONE flat query over {@link #LIVE_FROM}: route, route-type and
    /// agency filters apply to the joined effective values, replacing the Postgres eight-branch
    /// UNION ALL filter and its reltuples-driven page-form choice (Postgres index machinery).
    /// Per-trip values that would fan out the query (stop count, delay, latest stop, scheduled
    /// start/end) are batch-fetched by {@link #enrichLive} and assembled in Java; the total comes
    /// from a separate count over the same filtered FROM.
    @Override
    public PageResponse<TripUpdateDto> liveTripUpdates(
            String feedId,
            String search,
            String agency,
            String route,
            Integer routeType,
            int page,
            int size,
            String sort,
            String direction,
            boolean includeTotal) {
        var searchTerm = normalizedSearch(search);
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("h.feed_id = ?");
            parameters.add(feedId);
        }
        if (searchTerm != null) {
            conditions.add(SEARCH_CONDITION);
            parameters.add(searchTerm);
        }
        if (hasText(route)) {
            conditions.add("positionCaseInsensitiveUTF8(coalesce(t.route_id, m.route_id), ?) > 0");
            parameters.add(route);
        }
        if (routeType != null) {
            conditions.add("r.route_type = ?");
            parameters.add(routeType);
        }
        if (hasText(agency)) {
            conditions.add("a.agency_name = ?");
            parameters.add(agency);
        }
        var where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        var order = orderBy(sortColumn(LIVE_SORTS, sort, "h.last_seen_at"), direction, "h.trip_update_id DESC");
        var pageIndex = Math.clamp(page, 0, MAX_PAGE);
        var pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);

        try (Connection connection = clickHouse.getConnection()) {
            long total = -1;
            if (includeTotal) {
                try (PreparedStatement statement =
                        connection.prepareStatement("SELECT count() " + LIVE_FROM + where + NULL_JOINS)) {
                    bind(statement, parameters);
                    try (ResultSet rs = statement.executeQuery()) {
                        rs.next();
                        total = rs.getLong(1);
                    }
                }
            }

            var sql = LIVE_PAGE_SELECT + LIVE_FROM + where + " ORDER BY " + order + " LIMIT ? OFFSET ?" + NULL_JOINS;
            var rows = new ArrayList<LiveRow>(pageSize);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, parameters);
                statement.setInt(parameters.size() + 1, pageSize);
                statement.setLong(parameters.size() + 2, (long) pageIndex * pageSize);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        rows.add(liveRow(rs));
                    }
                }
            }

            var items = assembleLive(connection, rows);
            var totalPages = includeTotal ? (int) Math.min((total + pageSize - 1) / pageSize, (long) MAX_PAGE + 1) : -1;
            return new PageResponse<>(items, pageIndex, pageSize, total, totalPages);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// One flat live page row: everything the joins of {@link #LIVE_FROM} provide directly.
    private record LiveRow(
            long tripUpdateId,
            String feedId,
            OffsetDateTime feedTs,
            OffsetDateTime lastSeenAt,
            String entityId,
            String tripId,
            String routeId,
            LocalDate startDate,
            Integer startSeconds,
            Integer startOverflow,
            String tripShortName,
            String routeShortName,
            String routeLongName,
            Integer routeType,
            String agencyName,
            String agencyTimezone) {}

    private static LiveRow liveRow(ResultSet rs) throws SQLException {
        return new LiveRow(
                rs.getLong("trip_update_id"),
                rs.getString("feed_id"),
                offsetDateTime(rs, "feed_ts"),
                offsetDateTime(rs, "last_seen_at"),
                rs.getString("entity_id"),
                rs.getString("trip_id"),
                rs.getString("route_id"),
                rs.getObject("start_date", LocalDate.class),
                nullableInt(rs, "start_time_seconds"),
                nullableInt(rs, "start_time_overflow_days"),
                rs.getString("trip_short_name"),
                rs.getString("route_short_name"),
                rs.getString("route_long_name"),
                nullableInt(rs, "route_type"),
                rs.getString("agency_name"),
                rs.getString("agency_timezone"));
    }

    /// The per-trip values batch-fetched by {@link #enrichLive}.
    private record LiveEnrichment(
            long stopTimeUpdateCount,
            Integer currentDelay,
            String latestStopName,
            Double latestStopLat,
            Double latestStopLon,
            LocalDateTime firstWall,
            LocalDateTime lastWall) {}

    /// Batch-fetches, for the whole page in one query, the per-trip values the flat page query cannot
    /// join without fanning out: stop count, current delay (highest stop sequence reporting one),
    /// latest stop with its static coordinates, and the first/last scheduled stop as wall clocks
    /// (resolved to instants by the caller - ClickHouse requires constant zone arguments, the same
    /// conversion Postgres applies with AT TIME ZONE). One grouped aggregate plus one argMin/argMax
    /// aggregate replace the Postgres per-row correlated scalar subqueries, which ClickHouse
    /// rejects for joined columns. argMin/argMax skip NULL values, exact here for valid GTFS data:
    /// terminal stops always publish times, and a NULL start_date nulls every candidate.
    private Map<Long, LiveEnrichment> enrichLive(Connection connection, List<LiveRow> rows) throws SQLException {
        if (rows.isEmpty()) {
            return Map.of();
        }
        var ids = rows.stream().map(LiveRow::tripUpdateId).toList();
        var idList = placeholders(ids.size());
        var sql = """
            SELECT x.trip_update_id AS trip_update_id, x.stop_time_update_count AS stop_time_update_count,
                   x.current_delay AS current_delay, s.stop_name AS latest_stop_name,
                   s.stop_lat AS latest_stop_lat, s.stop_lon AS latest_stop_lon,
                   e.first_stop_wall_clock AS first_stop_wall_clock, e.last_stop_wall_clock AS last_stop_wall_clock
            FROM (
                SELECT h.trip_update_id AS trip_update_id, h.feed_id AS feed_id,
                       count(s.stop_sequence) AS stop_time_update_count,
                       argMaxIf(s.delay_seconds, s.stop_sequence, s.delay_seconds IS NOT NULL) AS current_delay,
                       argMax(coalesce(s.assigned_stop_id, s.stop_id), s.stop_sequence) AS latest_stop_id
                FROM (
                    SELECT trip_update_id AS trip_update_id, feed_id AS feed_id
                    FROM gtfsynq.rt_trip_updates_hot FINAL WHERE trip_update_id IN (%1$s)
                ) h
                LEFT JOIN gtfsynq.rt_stop_time_updates_hot AS s FINAL ON s.trip_update_id = h.trip_update_id
                GROUP BY h.trip_update_id, h.feed_id
            ) x
            LEFT JOIN gtfsynq.static_stops AS s FINAL ON s.feed_id = x.feed_id AND s.stop_id = x.latest_stop_id AND %2$s
            LEFT JOIN (
                SELECT h.trip_update_id AS trip_update_id,
                       argMin(toDateTime(m.start_date)
                                  + toIntervalSecond(toInt32(coalesce(st.departure_time, st.arrival_time)))
                                  + toIntervalDay(ifNull(CASE WHEN st.departure_time IS NOT NULL
                                                             THEN st.departure_time_overflow_days
                                                             ELSE st.arrival_time_overflow_days END, 0)),
                              st.stop_sequence) AS first_stop_wall_clock,
                       argMax(toDateTime(m.start_date)
                                  + toIntervalSecond(toInt32(coalesce(st.arrival_time, st.departure_time)))
                                  + toIntervalDay(ifNull(coalesce(st.arrival_time_overflow_days,
                                                                 st.departure_time_overflow_days), 0)),
                              st.stop_sequence) AS last_stop_wall_clock
                FROM (
                    SELECT trip_update_id AS trip_update_id, feed_id AS feed_id
                    FROM gtfsynq.rt_trip_updates_hot FINAL WHERE trip_update_id IN (%1$s)
                ) h
                JOIN gtfsynq.rt_trip_updates_meta AS m FINAL ON m.id = h.trip_update_id
                JOIN gtfsynq.static_stop_times AS st FINAL ON st.feed_id = h.feed_id AND st.trip_id = m.trip_id AND %3$s
                GROUP BY h.trip_update_id
            ) e ON e.trip_update_id = x.trip_update_id
            """.formatted(idList, currentRevision("s"), currentRevision("st"));
        var result = new HashMap<Long, LiveEnrichment>();
        try (PreparedStatement statement = connection.prepareStatement(sql + NULL_JOINS)) {
            // The id list appears in the stats subquery and in the endpoints subquery.
            bindLongs(statement, ids);
            bindLongs(statement, ids, ids.size());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    result.put(
                            rs.getLong("trip_update_id"),
                            new LiveEnrichment(
                                    rs.getLong("stop_time_update_count"),
                                    nullableInt(rs, "current_delay"),
                                    rs.getString("latest_stop_name"),
                                    nullableDouble(rs, "latest_stop_lat"),
                                    nullableDouble(rs, "latest_stop_lon"),
                                    rs.getObject("first_stop_wall_clock", LocalDateTime.class),
                                    rs.getObject("last_stop_wall_clock", LocalDateTime.class)));
                }
            }
        }
        return result;
    }

    /// Assembles the page DTOs from the flat rows and their enrichment. The scheduled start is the
    /// published start, else the first static stop's departure; the end is the last static stop's
    /// planned time - both resolved in the agency time zone like the Postgres AT TIME ZONE.
    private List<TripUpdateDto> assembleLive(Connection connection, List<LiveRow> rows) throws SQLException {
        if (rows.isEmpty()) {
            return List.of();
        }
        var enrichment = enrichLive(connection, rows);
        var items = new ArrayList<TripUpdateDto>(rows.size());
        for (var row : rows) {
            var e = enrichment.get(row.tripUpdateId());
            var zone = zoneOf(row.agencyTimezone());
            var scheduledStart = row.startDate() != null && row.startSeconds() != null
                    ? zoned(row.startDate(), row.startSeconds(), row.startOverflow(), zone)
                    : e == null || e.firstWall() == null
                            ? null
                            : e.firstWall().atZone(zone).toOffsetDateTime();
            var lastStop = e == null || e.lastWall() == null
                    ? null
                    : e.lastWall().atZone(zone).toOffsetDateTime();
            items.add(new TripUpdateDto(
                    row.tripUpdateId(),
                    row.feedId(),
                    row.feedTs(),
                    row.lastSeenAt(),
                    row.entityId(),
                    row.tripId(),
                    row.routeId(),
                    row.startDate(),
                    row.startSeconds() == null ? null : LocalTime.ofSecondOfDay(row.startSeconds()),
                    e == null ? 0 : (int) e.stopTimeUpdateCount(),
                    e == null ? null : e.currentDelay(),
                    row.tripShortName(),
                    row.routeShortName(),
                    row.routeLongName(),
                    row.agencyName(),
                    row.routeType(),
                    e == null ? null : e.latestStopLat(),
                    e == null ? null : e.latestStopLon(),
                    e == null ? null : e.latestStopName(),
                    scheduledStart,
                    lastStop));
        }
        return items;
    }

    /// Loads one live trip update by its hot-table id: the same flat query and enrichment as the
    /// page, restricted to the id (the UI needs the full row when a marker is clicked).
    @Override
    public Optional<TripUpdateDto> liveTripUpdate(long tripUpdateId) {
        var sql = LIVE_PAGE_SELECT + LIVE_FROM + " WHERE h.trip_update_id = ?" + NULL_JOINS;
        try (Connection connection = clickHouse.getConnection()) {
            var rows = new ArrayList<LiveRow>(1);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, tripUpdateId);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        rows.add(liveRow(rs));
                    }
                }
            }
            var items = assembleLive(connection, rows);
            return items.isEmpty() ? Optional.empty() : Optional.of(items.get(0));
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// One marker per live trip positioned at the most advanced stop it has reached. The reached and
    /// terminal stops are derived at read time with window functions (Postgres materializes them
    /// in rt_trip_latest_stop / rt_trip_terminal_stop), mirroring store-app's TripUpdateRepository
    /// derivations exactly: the static-revision guard, the kept NULL-time stops, the delay
    /// fallback. The ended-grace comparison runs in Java (it needs the agency time zone per row);
    /// the filter itself is unchanged.
    @Override
    public List<TripMarkerDto> liveTripMarkers() {
        var event = STOP_EVENT_TIME;
        var sql = """
            SELECT h.feed_id AS feed_id, h.trip_update_id AS trip_update_id, ls.stop_sequence AS stop_sequence,
                   ls.stop_id AS stop_id, ls.stop_time AS stop_time, ls.delay_seconds AS current_delay,
                   latest.stop_lat AS stop_lat, latest.stop_lon AS stop_lon, latest.stop_name AS stop_name,
                   r.route_short_name AS route_short_name, r.route_type AS route_type, t.trip_short_name AS trip_short_name,
                   m.route_id AS route_id, m.trip_id AS trip_id, m.entity_id AS entity_id, m.start_date AS start_date,
                   term.last_stop_sequence AS last_stop_sequence, term.last_stop_offset_seconds AS last_stop_offset_seconds,
                   ifNull(a.agency_timezone, 'UTC') AS agency_timezone
            FROM gtfsynq.rt_trip_updates_hot AS h FINAL
            LEFT JOIN gtfsynq.rt_trip_updates_meta AS m FINAL ON m.id = h.trip_update_id
            LEFT JOIN gtfsynq.static_trips AS t FINAL ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id AND %1$s
            LEFT JOIN gtfsynq.static_routes AS r FINAL ON r.feed_id = h.feed_id AND r.route_id = coalesce(t.route_id, m.route_id) AND %2$s
            LEFT JOIN gtfsynq.static_agency AS a FINAL ON a.feed_id = h.feed_id AND a.agency_id = coalesce(r.agency_id, '') AND %3$s
            JOIN (
                SELECT trip_update_id AS trip_update_id, stop_sequence AS stop_sequence, stop_id AS stop_id,
                       stop_time AS stop_time, coalesce(stop_delay, fb.fallback_delay) AS delay_seconds
                FROM (
                    SELECT s.trip_update_id AS trip_update_id, s.stop_sequence AS stop_sequence,
                           coalesce(s.assigned_stop_id, s.stop_id) AS stop_id, %4$s AS stop_time,
                           s.delay_seconds AS stop_delay,
                           row_number() OVER (PARTITION BY s.trip_update_id ORDER BY s.stop_sequence DESC) AS rn
                    FROM gtfsynq.rt_trip_updates_hot AS h2 FINAL
                    LEFT JOIN gtfsynq.rt_trip_updates_meta AS m2 FINAL ON m2.id = h2.trip_update_id
                    JOIN gtfsynq.rt_stop_time_updates_hot AS s FINAL ON s.trip_update_id = h2.trip_update_id
                    LEFT JOIN gtfsynq.static_trips AS t2 FINAL ON t2.feed_id = h2.feed_id AND t2.trip_id = m2.trip_id AND %7$s
                    LEFT JOIN gtfsynq.static_stop_times AS st2 FINAL ON st2.feed_id = s.feed_id AND st2.trip_id = m2.trip_id
                          AND st2.stop_sequence = s.stop_sequence AND %5$s
                    WHERE (t2.trip_id IS NULL OR st2.stop_sequence IS NOT NULL)
                      AND (%4$s IS NULL OR %4$s <= now64(3))
                ) reached
                LEFT JOIN (
                    SELECT trip_update_id AS trip_update_id,
                           argMaxIf(delay_seconds, stop_sequence,
                                    delay_seconds IS NOT NULL AND (%4$s IS NULL OR %4$s <= now64(3))) AS fallback_delay
                    FROM gtfsynq.rt_stop_time_updates_hot AS s FINAL
                    GROUP BY trip_update_id
                ) fb ON fb.trip_update_id = reached.trip_update_id
                WHERE reached.rn = 1
            ) ls ON ls.trip_update_id = h.trip_update_id
            LEFT JOIN gtfsynq.static_stops AS latest FINAL ON latest.feed_id = h.feed_id AND latest.stop_id = ls.stop_id AND %6$s
            LEFT JOIN (
                SELECT trip_update_id AS trip_update_id, last_stop_sequence AS last_stop_sequence,
                       last_stop_offset_seconds AS last_stop_offset_seconds
                FROM (
                    SELECT h2.trip_update_id AS trip_update_id, st2.stop_sequence AS last_stop_sequence,
                           toInt32(coalesce(st2.arrival_time, st2.departure_time))
                               + 86400 * ifNull(coalesce(st2.arrival_time_overflow_days, st2.departure_time_overflow_days), 0)
                                   AS last_stop_offset_seconds,
                           row_number() OVER (PARTITION BY h2.trip_update_id ORDER BY st2.stop_sequence DESC) AS rn
                    FROM gtfsynq.rt_trip_updates_hot AS h2 FINAL
                    JOIN gtfsynq.rt_trip_updates_meta AS m2 FINAL ON m2.id = h2.trip_update_id
                    JOIN gtfsynq.static_stop_times AS st2 FINAL ON st2.feed_id = h2.feed_id AND st2.trip_id = m2.trip_id AND %5$s
                ) WHERE rn = 1
            ) term ON term.trip_update_id = h.trip_update_id
            WHERE ls.stop_sequence IS NOT NULL
              AND latest.stop_lat IS NOT NULL AND latest.stop_lon IS NOT NULL
            """.formatted(
                        currentRevision("t"),
                        currentRevision("r"),
                        currentRevision("a"),
                        event,
                        currentRevision("st2"),
                        currentRevision("latest"),
                        currentRevision("t2"));
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql + NULL_JOINS);
                var rs = statement.executeQuery()) {
            // One marker per trip: a feed can publish several hot rows for the same trip (another
            // entity or service date), and the row whose reached stop is latest in time is the
            // current prediction.
            var byTrip = new HashMap<TripKey, MarkerRow>();
            List<TripMarkerDto> unkeyed = new ArrayList<>();
            var graceThreshold = Instant.now().minusSeconds(endedGraceSeconds);
            while (rs.next()) {
                var stopSequence = rs.getInt("stop_sequence");
                var lastStopSequence = nullableInt(rs, "last_stop_sequence");
                if (lastStopSequence != null && stopSequence >= lastStopSequence) {
                    // Once the reached stop is the final one and its predicted (or, when the feed
                    // publishes no prediction there, its planned) time has passed beyond the grace
                    // period, the trip is over. The planned time is the terminal offset added to
                    // the service day and resolved in the agency time zone.
                    var compareAt = offsetDateTime(rs, "stop_time");
                    if (compareAt == null) {
                        var startDate = rs.getObject("start_date", LocalDate.class);
                        var offsetSeconds = nullableInt(rs, "last_stop_offset_seconds");
                        if (startDate != null && offsetSeconds != null) {
                            compareAt = zoned(startDate, offsetSeconds, null, zoneOf(rs.getString("agency_timezone")));
                        }
                    }
                    if (compareAt != null && compareAt.toInstant().isBefore(graceThreshold)) {
                        continue;
                    }
                }
                var stopTime = offsetDateTime(rs, "stop_time");
                var marker = new TripMarkerDto(
                        rs.getLong("trip_update_id"),
                        rs.getDouble("stop_lat"),
                        rs.getDouble("stop_lon"),
                        rs.getString("route_short_name"),
                        rs.getString("trip_short_name"),
                        rs.getString("route_id"),
                        rs.getString("trip_id"),
                        nullableInt(rs, "route_type"),
                        rs.getString("stop_name"),
                        nullableInt(rs, "current_delay"),
                        stopTime);
                var keyId = rs.getString("trip_id");
                if (keyId == null || keyId.isBlank()) {
                    // Some feeds publish frequency-based updates without a trip id; the entity id
                    // is then the only stable identifier across messages.
                    var entityId = rs.getString("entity_id");
                    keyId = entityId == null || entityId.isBlank() ? null : "entity:" + entityId;
                }
                if (keyId == null) {
                    // Without either identifier there is nothing to deduplicate on.
                    unkeyed.add(marker);
                    continue;
                }
                var key = new TripKey(rs.getString("feed_id"), keyId);
                var existing = byTrip.get(key);
                if (existing == null || isLater(stopTime, stopSequence, existing.stopTime(), existing.stopSequence())) {
                    byTrip.put(key, new MarkerRow(marker, stopTime, stopSequence));
                }
            }
            var items = new ArrayList<TripMarkerDto>(byTrip.size() + unkeyed.size());
            byTrip.values().forEach(row -> items.add(row.marker()));
            items.addAll(unkeyed);
            return items;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// Whether a marker's reached stop is later than the one kept so far for the same trip.
    static boolean isLater(
            OffsetDateTime candidateTime, int candidateSequence, OffsetDateTime existingTime, int existingSequence) {
        if (candidateTime != null && existingTime != null) {
            var comparison = candidateTime.compareTo(existingTime);
            if (comparison != 0) {
                return comparison > 0;
            }
        } else if (candidateTime != null) {
            return true;
        } else if (existingTime != null) {
            return false;
        }
        return candidateSequence > existingSequence;
    }

    /// Trip identity for marker deduplication; trip ids are only unique within a feed.
    private record TripKey(String feedId, String tripId) {}

    private record MarkerRow(TripMarkerDto marker, OffsetDateTime stopTime, int stopSequence) {}

    /// Stops of one live trip: the whole static schedule with the live stop time updates layered
    /// on top. Both sides are fetched with simple lookups and merged in Java by
    /// {@link TripStopMerge}, so the SQL cannot fan out across stop sequences.
    @Override
    public List<StopTimeUpdateDto> liveStopTimeUpdates(long tripUpdateId) {
        return TripStopMerge.merge(scheduledStops(tripUpdateId), liveStopTimes(tripUpdateId));
    }

    /// Live stop time updates of one trip, with static stop names resolved.
    private List<StopTimeUpdateDto> liveStopTimes(long tripUpdateId) {
        var sql = """
            SELECT s.trip_update_id, s.stop_sequence, s.stop_id,
                   s.arrival_time,
                   coalesce(s.effective_arrival_delay, s.arrival_delay) AS arrival_delay,
                   s.scheduled_arrival_time,
                   s.departure_time,
                   coalesce(s.effective_departure_delay, s.departure_delay) AS departure_delay,
                   s.scheduled_departure_time,
                   s.schedule_relationship, s.assigned_stop_id,
                   s.last_seen_at,
                   st.stop_name, st.stop_lat, st.stop_lon
            FROM gtfsynq.rt_stop_time_updates_hot AS s FINAL
            LEFT JOIN gtfsynq.static_stops AS st FINAL
                   ON st.feed_id = s.feed_id
                  AND st.stop_id = coalesce(s.stop_id, s.assigned_stop_id)
                  AND %1$s
            WHERE s.trip_update_id = ?
            ORDER BY s.stop_sequence ASC
            """.formatted(currentRevision("st"));
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql + NULL_JOINS)) {
            statement.setLong(1, tripUpdateId);
            try (ResultSet rs = statement.executeQuery()) {
                List<StopTimeUpdateDto> items = new ArrayList<>();
                while (rs.next()) {
                    items.add(new StopTimeUpdateDto(
                            rs.getLong("trip_update_id"),
                            rs.getInt("stop_sequence"),
                            rs.getString("stop_id"),
                            offsetDateTime(rs, "arrival_time"),
                            nullableInt(rs, "arrival_delay"),
                            offsetDateTime(rs, "scheduled_arrival_time"),
                            offsetDateTime(rs, "departure_time"),
                            nullableInt(rs, "departure_delay"),
                            offsetDateTime(rs, "scheduled_departure_time"),
                            rs.getString("schedule_relationship"),
                            rs.getString("assigned_stop_id"),
                            rs.getString("stop_name"),
                            nullableDouble(rs, "stop_lat"),
                            nullableDouble(rs, "stop_lon"),
                            offsetDateTime(rs, "last_seen_at"),
                            true));
                }
                return items;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// The trip's static schedule, with scheduled times turned into absolute instants.
    ///
    /// GTFS times are local to the agency's time zone and may exceed 24:00:00, so the service
    /// date, the overflow days and the agency time zone all participate in the conversion. The
    /// Time columns are read as seconds (toInt32) so a value past 24:00:00 survives JDBC, which
    /// maps Time to java.sql.Time and would wrap it.
    private List<StopTimeUpdateDto> scheduledStops(long tripUpdateId) {
        var context = tripContext(tripUpdateId);
        if (context == null) {
            return List.of();
        }

        var sql = """
            SELECT st.stop_sequence, st.stop_id,
                   toInt32(st.arrival_time) AS arrival_seconds, st.arrival_time_overflow_days,
                   toInt32(st.departure_time) AS departure_seconds, st.departure_time_overflow_days,
                   s.stop_name, s.stop_lat, s.stop_lon
            FROM gtfsynq.static_stop_times AS st FINAL
            LEFT JOIN gtfsynq.static_stops AS s FINAL
                   ON s.feed_id = st.feed_id AND s.stop_id = st.stop_id AND %1$s
            WHERE st.feed_id = ? AND st.trip_id = ? AND %2$s
            ORDER BY st.stop_sequence ASC
            """.formatted(currentRevision("s"), currentRevision("st"));
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql + NULL_JOINS)) {
            statement.setString(1, context.feedId());
            statement.setString(2, context.tripId());
            try (ResultSet rs = statement.executeQuery()) {
                List<StopTimeUpdateDto> items = new ArrayList<>();
                while (rs.next()) {
                    items.add(new StopTimeUpdateDto(
                            tripUpdateId,
                            rs.getInt("stop_sequence"),
                            rs.getString("stop_id"),
                            null,
                            null,
                            scheduledAt(
                                    context.startDate(),
                                    nullableInt(rs, "arrival_seconds"),
                                    nullableInt(rs, "arrival_time_overflow_days"),
                                    context.zone()),
                            null,
                            null,
                            scheduledAt(
                                    context.startDate(),
                                    nullableInt(rs, "departure_seconds"),
                                    nullableInt(rs, "departure_time_overflow_days"),
                                    context.zone()),
                            "SCHEDULED",
                            null,
                            rs.getString("stop_name"),
                            nullableDouble(rs, "stop_lat"),
                            nullableDouble(rs, "stop_lon"),
                            null,
                            false));
                }
                return items;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// Resolves the trip's feed, static trip id, service date and agency time zone. Returns
    /// {@code null} when the trip has no matching static trip, in which case only live rows remain.
    private TripContext tripContext(long tripUpdateId) {
        var sql = """
            SELECT h.feed_id, m.trip_id, m.start_date,
                   coalesce(a1.agency_timezone, a2.tz, 'UTC') AS time_zone
            FROM gtfsynq.rt_trip_updates_hot AS h FINAL
            LEFT JOIN gtfsynq.rt_trip_updates_meta AS m FINAL ON m.id = h.trip_update_id
            LEFT JOIN gtfsynq.static_routes AS r FINAL
                   ON r.feed_id = h.feed_id AND r.route_id = m.route_id AND %1$s
            LEFT JOIN gtfsynq.static_agency AS a1 FINAL
                   ON a1.feed_id = h.feed_id AND a1.agency_id = coalesce(r.agency_id, '') AND %2$s
            LEFT JOIN (
                SELECT feed_id, any(agency_timezone) AS tz
                FROM gtfsynq.static_agency FINAL
                WHERE %3$s
                GROUP BY feed_id
            ) a2 ON a2.feed_id = h.feed_id
            WHERE h.trip_update_id = ?
            """.formatted(currentRevision("r"), currentRevision("a1"), currentRevision(""));
        try (Connection connection = clickHouse.getConnection();
                var statement = connection.prepareStatement(sql + NULL_JOINS)) {
            statement.setLong(1, tripUpdateId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                var tripId = rs.getString("trip_id");
                if (tripId == null || tripId.isBlank()) {
                    return null;
                }
                return new TripContext(
                        rs.getString("feed_id"),
                        tripId,
                        rs.getObject("start_date", LocalDate.class),
                        zoneOf(rs.getString("time_zone")));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    private static OffsetDateTime scheduledAt(
            LocalDate serviceDate, Integer seconds, Integer overflowDays, ZoneId zone) {
        if (serviceDate == null || seconds == null) {
            return null;
        }
        var days = overflowDays == null ? 0 : overflowDays;
        return serviceDate
                .atStartOfDay()
                .plusSeconds(seconds)
                .plusDays(days)
                .atZone(zone)
                .toOffsetDateTime();
    }

    private static ZoneId zoneOf(String timeZone) {
        try {
            return timeZone == null || timeZone.isBlank() ? ZoneOffset.UTC : ZoneId.of(timeZone);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private record TripContext(String feedId, String tripId, LocalDate startDate, ZoneId zone) {}

    /// The board of one merged stop cluster: predictions at its station family across feeds, ordered
    /// by event time, with the static schedule filling the gaps. Simplifications vs Postgres: the
    /// WITH RECURSIVE family CTE becomes the small fixpoint loop of {@link #stopFamily}; the
    /// MATERIALIZED CTE and per-row LATERAL probes become two flat queries with the family stop
    /// ids as an IN list (live rows filtered and ordered in SQL, static gap-fill candidates
    /// coarse-filtered by service date); candidates are resolved to instants and merged with the
    /// live rows in Java (TripStopMerge style) because their agency time zone is per row. Each
    /// branch is cut to the limit before the merge (the global top N is contained in each branch's
    /// own top N); the destination is resolved only for the kept rows.
    @Override
    public List<StationBoardEntryDto> stationBoard(
            String stopUid, String direction, Instant from, Instant to, int limit) {
        var arrivals = "ARRIVALS".equals(direction);
        var boardLimit = Math.clamp(limit, 1, MAX_PAGE_SIZE);
        var liveEventTime = arrivals
                ? "coalesce(h.arrival_time, h.departure_time, h.effective_arrival_time, h.effective_departure_time)"
                : "coalesce(h.departure_time, h.arrival_time, h.effective_departure_time, h.effective_arrival_time)";

        try (Connection connection = clickHouse.getConnection()) {
            var family = stopFamily(connection, stopUid);
            if (family.isEmpty()) {
                return List.of();
            }
            var pairs = new ArrayList<Object>();
            var pairSql = new StringBuilder("(");
            for (var member : family) {
                if (pairSql.length() > 1) {
                    pairSql.append(",");
                }
                pairSql.append("(?,?)");
                pairs.add(member.feedId());
                pairs.add(member.stopId());
            }
            pairSql.append(")");
            var familyIn = pairSql.toString();

            // Live predictions at the family stops. The route and agency resolution mirrors the
            // Postgres query: the published route id wins, the static trip's route is the fallback
            // when the descriptor carries none, and a NULL agency_id resolves to the '' agency.
            var liveSql = """
                SELECT h.trip_update_id AS trip_update_id, h.feed_id AS feed_id, h.stop_sequence AS stop_sequence,
                       h.stop_id AS stop_id, m.trip_id AS trip_id, coalesce(m.route_id, t.route_id) AS route_id,
                       coalesce(r.route_short_name, if(m.route_id IS NULL, fr.route_short_name, NULL)) AS route_short_name,
                       ss.stop_name AS stop_name, %1$s AS event_time,
                       h.scheduled_arrival_time AS scheduled_arrival_time,
                       h.scheduled_departure_time AS scheduled_departure_time,
                       coalesce(h.effective_arrival_delay, h.arrival_delay) AS arrival_delay_seconds,
                       coalesce(h.effective_departure_delay, h.departure_delay) AS departure_delay_seconds,
                       h.schedule_relationship AS schedule_relationship, a.agency_name AS agency_name
                FROM gtfsynq.rt_stop_time_updates_hot AS h FINAL
                JOIN gtfsynq.rt_trip_updates_meta AS m FINAL ON m.id = h.trip_update_id
                LEFT JOIN gtfsynq.static_routes AS r FINAL ON r.feed_id = h.feed_id AND r.route_id = m.route_id AND %2$s
                LEFT JOIN gtfsynq.static_trips AS t FINAL ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id AND %3$s
                LEFT JOIN gtfsynq.static_routes AS fr FINAL ON fr.feed_id = t.feed_id AND fr.route_id = t.route_id AND %4$s
                LEFT JOIN gtfsynq.static_stops AS ss FINAL ON ss.feed_id = h.feed_id AND ss.stop_id = h.stop_id AND %5$s
                LEFT JOIN gtfsynq.static_agency AS a FINAL ON a.feed_id = h.feed_id
                      AND a.agency_id = coalesce(r.agency_id, if(m.route_id IS NULL, fr.agency_id, NULL), '') AND %6$s
                WHERE (h.feed_id, h.stop_id) IN %7$s
                  AND %1$s >= ? AND %1$s < ?
                  AND h.schedule_relationship <> 'SKIPPED'
                ORDER BY event_time ASC, h.trip_update_id ASC, h.stop_sequence ASC
                LIMIT ?
                """.formatted(
                            liveEventTime,
                            currentRevision("r"),
                            currentRevision("t"),
                            currentRevision("fr"),
                            currentRevision("ss"),
                            currentRevision("a"),
                            familyIn);
            List<BoardRow> rows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(liveSql + NULL_JOINS)) {
                bind(statement, pairs);
                statement.setObject(pairs.size() + 1, OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
                statement.setObject(pairs.size() + 2, OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
                statement.setInt(pairs.size() + 3, boardLimit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new BoardRow(
                                rs.getLong("trip_update_id"),
                                rs.getString("feed_id"),
                                rs.getString("trip_id"),
                                rs.getString("route_id"),
                                rs.getString("route_short_name"),
                                rs.getString("stop_id"),
                                rs.getString("stop_name"),
                                rs.getInt("stop_sequence"),
                                offsetDateTime(rs, "event_time"),
                                offsetDateTime(rs, "scheduled_arrival_time"),
                                offsetDateTime(rs, "scheduled_departure_time"),
                                nullableInt(rs, "arrival_delay_seconds"),
                                nullableInt(rs, "departure_delay_seconds"),
                                rs.getString("schedule_relationship"),
                                rs.getString("agency_name")));
                    }
                }
            }

            // Scheduled gap fill: the schedule rows at the family stops whose trip is currently
            // live and has no usable live prediction at that stop sequence (neither a SKIPPED row
            // nor any raw or effective time). The service-date pre-filter is coarse (any overflow
            // days and zone offset within +/-10 days are covered); the exact instant filter runs
            // below in Java, where the per-row agency time zone can be applied.
            var fromDate = java.sql.Date.valueOf(
                    from.atZone(ZoneOffset.UTC).toLocalDate().minusDays(10));
            var toDate = java.sql.Date.valueOf(
                    to.atZone(ZoneOffset.UTC).toLocalDate().plusDays(10));
            var staticSql = """
                SELECT k.trip_update_id AS trip_update_id, ss.feed_id AS feed_id, ss.stop_sequence AS stop_sequence,
                       ss.stop_id AS stop_id, ss.trip_id AS trip_id, ss.route_id AS route_id,
                       ss.route_short_name AS route_short_name, ss.stop_name AS stop_name, k.start_date AS start_date,
                       toInt32(ss.arrival_time) AS arrival_seconds,
                       ifNull(ss.arrival_time_overflow_days, 0) AS arr_overflow,
                       toInt32(ss.departure_time) AS departure_seconds,
                       ifNull(ss.departure_time_overflow_days, 0) AS dep_overflow,
                       coalesce(a1.agency_timezone, a2.tz, 'UTC') AS tz, a1.agency_name AS agency_name
                FROM (
                    SELECT st.feed_id AS feed_id, st.stop_sequence AS stop_sequence, st.stop_id AS stop_id,
                           st.trip_id AS trip_id, st.arrival_time AS arrival_time,
                           st.arrival_time_overflow_days AS arrival_time_overflow_days,
                           st.departure_time AS departure_time,
                           st.departure_time_overflow_days AS departure_time_overflow_days,
                           t.route_id AS route_id, r.route_short_name AS route_short_name,
                           r.agency_id AS agency_id, s.stop_name AS stop_name
                    FROM gtfsynq.static_stop_times AS st FINAL
                    JOIN gtfsynq.static_trips AS t FINAL ON t.feed_id = st.feed_id AND t.trip_id = st.trip_id AND %2$s
                    LEFT JOIN gtfsynq.static_routes AS r FINAL ON r.feed_id = st.feed_id AND r.route_id = t.route_id AND %3$s
                    LEFT JOIN gtfsynq.static_stops AS s FINAL ON s.feed_id = st.feed_id AND s.stop_id = st.stop_id AND %4$s
                    WHERE (st.feed_id, st.stop_id) IN %1$s AND %5$s
                ) ss
                JOIN (
                    SELECT h.trip_update_id AS trip_update_id, m.feed_id AS feed_id,
                           m.trip_id AS trip_id, m.start_date AS start_date
                    FROM gtfsynq.rt_trip_updates_hot AS h FINAL
                    JOIN gtfsynq.rt_trip_updates_meta AS m FINAL ON m.id = h.trip_update_id
                ) k ON k.feed_id = ss.feed_id AND k.trip_id = ss.trip_id
                LEFT JOIN gtfsynq.static_agency AS a1 FINAL
                       ON a1.feed_id = ss.feed_id AND a1.agency_id = coalesce(ss.agency_id, '') AND %6$s
                LEFT JOIN (
                    SELECT feed_id, any(agency_timezone) AS tz FROM gtfsynq.static_agency FINAL
                    WHERE %7$s GROUP BY feed_id
                ) a2 ON a2.feed_id = ss.feed_id
                WHERE (k.trip_update_id, ss.stop_sequence) NOT IN (
                    SELECT h2.trip_update_id, h2.stop_sequence FROM gtfsynq.rt_stop_time_updates_hot AS h2 FINAL
                    WHERE h2.schedule_relationship = 'SKIPPED'
                       OR coalesce(h2.departure_time, h2.arrival_time,
                                   h2.effective_departure_time, h2.effective_arrival_time) IS NOT NULL
                )
                  AND k.start_date >= ? AND k.start_date <= ?
                """.formatted(
                            familyIn,
                            currentRevision("t"),
                            currentRevision("r"),
                            currentRevision("s"),
                            currentRevision("st"),
                            currentRevision("a1"),
                            currentRevision(""));
            try (PreparedStatement statement = connection.prepareStatement(staticSql + NULL_JOINS)) {
                bind(statement, pairs);
                statement.setObject(pairs.size() + 1, fromDate);
                statement.setObject(pairs.size() + 2, toDate);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        var startDate = rs.getObject("start_date", LocalDate.class);
                        var zone = zoneOf(rs.getString("tz"));
                        var resolvedArr = scheduledAt(
                                startDate, nullableInt(rs, "arrival_seconds"), rs.getInt("arr_overflow"), zone);
                        var resolvedDep = scheduledAt(
                                startDate, nullableInt(rs, "departure_seconds"), rs.getInt("dep_overflow"), zone);
                        var eventTime = arrivals
                                ? coalesceTime(resolvedArr, resolvedDep)
                                : coalesceTime(resolvedDep, resolvedArr);
                        if (eventTime == null
                                || eventTime.toInstant().isBefore(from)
                                || !eventTime.toInstant().isBefore(to)) {
                            continue;
                        }
                        rows.add(new BoardRow(
                                rs.getLong("trip_update_id"),
                                rs.getString("feed_id"),
                                rs.getString("trip_id"),
                                rs.getString("route_id"),
                                rs.getString("route_short_name"),
                                rs.getString("stop_id"),
                                rs.getString("stop_name"),
                                rs.getInt("stop_sequence"),
                                eventTime,
                                resolvedArr,
                                resolvedDep,
                                null,
                                null,
                                "SCHEDULED",
                                rs.getString("agency_name")));
                    }
                }
            }

            rows.sort(BoardRow.ORDER);
            if (rows.size() > boardLimit) {
                rows = new ArrayList<>(rows.subList(0, boardLimit));
            }

            // The destination is the trip's last scheduled stop, resolved only for the rows the
            // limit kept: one grouped probe rather than one per candidate. A trip without static
            // stop times (an ADDED one) keeps its row with a null destination.
            Map<TripKey, String> destinations = new HashMap<>();
            var seen = new LinkedHashSet<TripKey>();
            var tripPairs = new ArrayList<Object>();
            var tripPairSql = new StringBuilder("(");
            for (var row : rows) {
                if (row.tripId() == null || !seen.add(new TripKey(row.feedId(), row.tripId()))) {
                    continue;
                }
                if (tripPairSql.length() > 1) {
                    tripPairSql.append(",");
                }
                tripPairSql.append("(?,?)");
                tripPairs.add(row.feedId());
                tripPairs.add(row.tripId());
            }
            tripPairSql.append(")");
            if (!tripPairs.isEmpty()) {
                var destinationSql = """
                    SELECT d.feed_id AS feed_id, d.trip_id AS trip_id, s.stop_name AS destination
                    FROM (
                        SELECT feed_id AS feed_id, trip_id AS trip_id,
                               argMax(stop_id, stop_sequence) AS last_stop_id
                        FROM gtfsynq.static_stop_times FINAL
                        WHERE (feed_id, trip_id) IN %1$s AND %2$s
                        GROUP BY feed_id, trip_id
                    ) d
                    LEFT JOIN gtfsynq.static_stops AS s FINAL
                           ON s.feed_id = d.feed_id AND s.stop_id = d.last_stop_id AND %3$s
                    """.formatted(tripPairSql, currentRevision(""), currentRevision("s"));
                try (PreparedStatement statement = connection.prepareStatement(destinationSql + NULL_JOINS)) {
                    bind(statement, tripPairs);
                    try (ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            destinations.put(
                                    new TripKey(rs.getString(1), rs.getString(2)), rs.getString("destination"));
                        }
                    }
                }
            }

            List<StationBoardEntryDto> items = new ArrayList<>(rows.size());
            for (var row : rows) {
                items.add(new StationBoardEntryDto(
                        row.tripUpdateId(),
                        row.feedId(),
                        row.tripId(),
                        row.routeId(),
                        row.routeShortName(),
                        row.stopId(),
                        row.stopName(),
                        row.stopSequence(),
                        row.eventTime(),
                        arrivals ? row.scheduledArrival() : row.scheduledDeparture(),
                        arrivals ? row.arrivalDelay() : row.departureDelay(),
                        row.scheduleRelationship(),
                        row.tripId() == null ? null : destinations.get(new TripKey(row.feedId(), row.tripId())),
                        row.agencyName()));
            }
            return items;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// One board row before the destination lookup; the event instant drives the ordering, like
    /// the Postgres ORDER BY over the timestamptz event time.
    private record BoardRow(
            long tripUpdateId,
            String feedId,
            String tripId,
            String routeId,
            String routeShortName,
            String stopId,
            String stopName,
            int stopSequence,
            OffsetDateTime eventTime,
            OffsetDateTime scheduledArrival,
            OffsetDateTime scheduledDeparture,
            Integer arrivalDelay,
            Integer departureDelay,
            String scheduleRelationship,
            String agencyName) {

        static final Comparator<BoardRow> ORDER = Comparator.comparing(
                        (BoardRow row) -> row.eventTime().toInstant(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(BoardRow::tripUpdateId)
                .thenComparingInt(BoardRow::stopSequence);
    }

    /// The stop family of a merged cluster: member stops plus their parent stations and every
    /// sibling platform. Replaces the Postgres WITH RECURSIVE with a few tiny queries - the member
    /// rows for the stop_uid, then one expansion query (parents and children of the current set)
    /// repeated until no new stop appears; hierarchies are shallow, so it converges immediately.
    private Set<StopRef> stopFamily(Connection connection, String stopUid) throws SQLException {
        var family = new LinkedHashSet<StopRef>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT feed_id, stop_id FROM gtfsynq.static_stop_aliases WHERE stop_uid = ?" + NULL_JOINS)) {
            statement.setString(1, stopUid);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    family.add(new StopRef(rs.getString(1), rs.getString(2)));
                }
            }
        }
        for (var depth = 0; depth < 10 && !family.isEmpty(); depth++) {
            var pairs = new ArrayList<Object>();
            var pairSql = new StringBuilder("(");
            for (var member : family) {
                if (pairSql.length() > 1) {
                    pairSql.append(",");
                }
                pairSql.append("(?,?)");
                pairs.add(member.feedId());
                pairs.add(member.stopId());
            }
            pairSql.append(")");
            var sql = """
                SELECT DISTINCT feed_id, stop_id FROM (
                    SELECT s.feed_id, s.parent_station AS stop_id
                    FROM gtfsynq.static_stops AS s FINAL
                    WHERE (s.feed_id, s.stop_id) IN %1$s AND %2$s
                      AND s.parent_station IS NOT NULL AND s.parent_station <> ''
                    UNION ALL
                    SELECT c.feed_id, c.stop_id
                    FROM gtfsynq.static_stops AS c FINAL
                    WHERE (c.feed_id, c.parent_station) IN %1$s AND %3$s
                )
                """.formatted(pairSql, currentRevision("s"), currentRevision("c"));
            var added = false;
            try (PreparedStatement statement = connection.prepareStatement(sql + NULL_JOINS)) {
                bind(statement, pairs);
                bind(statement, pairs, pairs.size());
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        if (family.add(new StopRef(rs.getString(1), rs.getString(2)))) {
                            added = true;
                        }
                    }
                }
            }
            if (!added) {
                break;
            }
        }
        return family;
    }

    private record StopRef(String feedId, String stopId) {}

    private static OffsetDateTime coalesceTime(OffsetDateTime first, OffsetDateTime second) {
        return first != null ? first : second;
    }

    /// A local date time (service day + seconds + overflow days) resolved to an instant in the
    /// given zone - the same conversion Postgres applies with AT TIME ZONE.
    private static OffsetDateTime zoned(LocalDate date, int seconds, Integer overflowDays, ZoneId zone) {
        var days = overflowDays == null ? 0 : overflowDays;
        return date.atStartOfDay()
                .plusSeconds(seconds)
                .plusDays(days)
                .atZone(zone)
                .toOffsetDateTime();
    }

    private <T> PageResponse<T> page(
            String select,
            String count,
            List<Object> parameters,
            String order,
            int page,
            int size,
            RowMapper<T> mapper,
            boolean includeTotal) {
        var pageIndex = Math.clamp(page, 0, MAX_PAGE);
        var pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);

        try (Connection connection = clickHouse.getConnection()) {
            long total = -1;
            if (includeTotal) {
                try (PreparedStatement statement = connection.prepareStatement(count + NULL_JOINS)) {
                    bind(statement, parameters);
                    try (ResultSet rs = statement.executeQuery()) {
                        rs.next();
                        total = rs.getLong(1);
                    }
                }
            }

            List<T> items = new ArrayList<>();
            var sql = select + " ORDER BY " + order + " LIMIT ? OFFSET ?" + NULL_JOINS;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, parameters);
                statement.setInt(parameters.size() + 1, pageSize);
                statement.setLong(parameters.size() + 2, (long) pageIndex * pageSize);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        items.add(mapper.map(rs));
                    }
                }
            }

            var totalPages = includeTotal ? (int) Math.min((total + pageSize - 1) / pageSize, (long) MAX_PAGE + 1) : -1;
            return new PageResponse<>(items, pageIndex, pageSize, total, totalPages);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    private static void bind(PreparedStatement statement, List<Object> parameters) throws SQLException {
        bind(statement, parameters, 0);
    }

    private static void bind(PreparedStatement statement, List<Object> parameters, int offset) throws SQLException {
        for (var i = 0; i < parameters.size(); i++) {
            statement.setObject(offset + i + 1, parameters.get(i));
        }
    }

    private static void bindStrings(PreparedStatement statement, List<String> values) throws SQLException {
        for (var i = 0; i < values.size(); i++) {
            statement.setString(i + 1, values.get(i));
        }
    }

    private static void bindLongs(PreparedStatement statement, List<Long> values) throws SQLException {
        bindLongs(statement, values, 0);
    }

    private static void bindLongs(PreparedStatement statement, List<Long> values, int offset) throws SQLException {
        for (var i = 0; i < values.size(); i++) {
            statement.setLong(offset + i + 1, values.get(i));
        }
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static String normalizedSearch(String search) {
        if (search == null) {
            return null;
        }
        var term = search.strip();
        if (term.length() < MIN_SEARCH_LENGTH) {
            return null;
        }
        return term.length() > MAX_SEARCH_LENGTH ? term.substring(0, MAX_SEARCH_LENGTH) : term;
    }

    private static String sortColumn(Map<String, String> allowed, String requested, String fallback) {
        return requested == null ? fallback : allowed.getOrDefault(requested, fallback);
    }

    private static String direction(String requested) {
        return "desc".equalsIgnoreCase(requested) ? "DESC" : "ASC";
    }

    /// The ORDER BY of a page: the whitelisted sort column with its direction, then the tie
    /// breaker. NULL ordering is pinned explicitly to the Postgres default (NULLS LAST on ASC,
    /// NULLS FIRST on DESC) so nullable sort columns order identically on both backends.
    private static String orderBy(String sortColumn, String direction, String tieBreaker) {
        var dir = direction(direction);
        return sortColumn + " " + dir + (dir.equals("ASC") ? " NULLS LAST" : " NULLS FIRST") + ", " + tieBreaker;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static OffsetDateTime offsetDateTime(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class);
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        var value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        var value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        var value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    @FunctionalInterface
    private interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }
}
