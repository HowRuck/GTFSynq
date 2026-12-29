package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.jooq.tables.RtStopTimeUpdatesHot.RT_STOP_TIME_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesHot.RT_TRIP_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesMeta.RT_TRIP_UPDATES_META;
import static org.example.gtfsynq.jooq.tables.StaticAgency.STATIC_AGENCY;
import static org.example.gtfsynq.jooq.tables.StaticRoutes.STATIC_ROUTES;
import static org.example.gtfsynq.jooq.tables.StaticStopAliases.STATIC_STOP_ALIASES;
import static org.example.gtfsynq.jooq.tables.StaticStopTimes.STATIC_STOP_TIMES;
import static org.example.gtfsynq.jooq.tables.StaticStops.STATIC_STOPS;
import static org.example.gtfsynq.jooq.tables.StaticTrips.STATIC_TRIPS;
import static org.example.gtfsynq.jooq.tables.StopClusters.STOP_CLUSTERS;
import static org.example.gtfsynq.jooq.tables.StopStationFeeds.STOP_STATION_FEEDS;
import static org.example.gtfsynq.jooq.tables.StopStations.STOP_STATIONS;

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
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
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
import org.example.gtfsynq.jooq.enums.FeedIdEnum;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.SelectWhereStep;
import org.jooq.SortOrder;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/// Read-only SQL access used by the UI.
///
/// The queries are intentionally hand-written instead of mapped through Hibernate ORM: the
/// existing schema mixes TimescaleDB hypertables, composite primary keys and PostgreSQL enums, and
/// the UI only needs to list and filter rows.
@ApplicationScoped
@Timed
public class GtfsQueryRepository {

    private static final int MAX_PAGE_SIZE = 200;

    /// Upper bound that keeps OFFSET pagination bounded (and avoids int overflow).
    private static final int MAX_PAGE = 100_000;

    private static final int MIN_SEARCH_LENGTH = 3;

    private static final int MAX_SEARCH_LENGTH = 100;

    private static final long OVERVIEW_CACHE_NANOS = TimeUnit.SECONDS.toNanos(10);

    /// How long a branched filter count is reused before it is counted again. The data provider
    /// re-counts on the same cadence, so a poll never pays a dense count twice.
    private static final long COUNT_CACHE_NANOS = TimeUnit.MINUTES.toNanos(2);

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Map<String, String> ROUTE_SORTS = Map.of(
            "routeId", "route_id",
            "shortName", "route_short_name",
            "longName", "route_long_name",
            "routeType", "route_type");

    private static final Map<String, String> STOP_SORTS =
            Map.of("stopId", "stop_id", "stopName", "stop_name", "locationType", "location_type");

    private static final Map<String, String> STOP_CLUSTER_SORTS = Map.of(
            "stopName", "stop_name",
            "canonicalFeed", "canonical_feed",
            "canonicalStopId", "canonical_stop_id",
            "feedCount", "feed_count",
            "memberCount", "member_count");

    private static final Map<String, String> TRIP_SORTS =
            Map.of("tripId", "trip_id", "routeId", "route_id", "serviceId", "service_id");

    private static final Map<String, String> LIVE_SORTS = Map.of(
            "lastSeenAt", "h.last_seen_at",
            "feedTs", "h.feed_ts",
            "tripId", "m.trip_id",
            "routeId", "m.route_id");

    /// Unqualified sort-column aliases for the outer query of a branched live page: every branch
    /// selects the sort columns under these names so the UNION ALL can be ordered and limited.
    private static final Map<String, String> LIVE_SORT_ALIASES = Map.of(
            "lastSeenAt", "last_seen_at",
            "feedTs", "feed_ts",
            "tripId", "trip_id",
            "routeId", "route_id");

    /// The descriptor search predicate, shared by the plain and the branched live queries; the
    /// trigram index on rt_trip_updates_meta mirrors this expression exactly.
    private static final String SEARCH_CONDITION =
            "(coalesce(m.entity_id, '') || ' ' || coalesce(m.trip_id, '') || ' ' || coalesce(m.route_id, ''))"
                    + " ILIKE ? ESCAPE '\\'";

    /// From-clauses of the branched live filter query. A live trip's effective route is its static
    /// trip's route id when the trip exists in the static schedule (static_trips.route_id is NOT
    /// NULL), else the route id the feed published; the agency behind a route is the route's
    /// agency_id, with NULL meaning the feed's single '' agency. Each constant is one resolution
    /// case, written with plain equality joins so the planner can drive from the selective side;
    /// the cases are disjoint and combined with UNION ALL (see liveFilterBranches).
    private static final String BRANCH_FROM_STATIC_TRIP = """
        FROM static_trips t
        JOIN rt_trip_updates_meta m ON m.feed_id = t.feed_id AND m.trip_id = t.trip_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id AND h.feed_id = t.feed_id
        """;

    private static final String BRANCH_FROM_META = """
        FROM rt_trip_updates_meta m
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id
        """;

    private static final String BRANCH_FROM_ROUTE_TRIP = """
        FROM static_routes r
        JOIN static_trips t ON t.feed_id = r.feed_id AND t.route_id = r.route_id
        JOIN rt_trip_updates_meta m ON m.feed_id = t.feed_id AND m.trip_id = t.trip_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id AND h.feed_id = t.feed_id
        """;

    private static final String BRANCH_FROM_ROUTE_META = """
        FROM static_routes r
        JOIN rt_trip_updates_meta m ON m.feed_id = r.feed_id AND m.route_id = r.route_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id
        """;

    /// Agency branches that join the route row through the agency id, where a NULL agency_id
    /// (single-agency feeds leave it out of routes.txt) resolves to the feed's '' agency — the
    /// same COALESCE(r.agency_id, '') the single-query form applied, written as a same-table OR
    /// so the (feed_id, agency_id) index serves both disjuncts.
    private static final String BRANCH_FROM_AGENCY_ROUTE_TRIP = """
        FROM static_agency a
        JOIN static_routes r ON r.feed_id = a.feed_id
               AND (r.agency_id = a.agency_id OR (r.agency_id IS NULL AND a.agency_id = ''))
        JOIN static_trips t ON t.feed_id = r.feed_id AND t.route_id = r.route_id
        JOIN rt_trip_updates_meta m ON m.feed_id = t.feed_id AND m.trip_id = t.trip_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id AND h.feed_id = t.feed_id
        """;

    private static final String BRANCH_FROM_AGENCY_ROUTE_META = """
        FROM static_agency a
        JOIN static_routes r ON r.feed_id = a.feed_id
               AND (r.agency_id = a.agency_id OR (r.agency_id IS NULL AND a.agency_id = ''))
        JOIN rt_trip_updates_meta m ON m.feed_id = r.feed_id AND m.route_id = r.route_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id
        """;

    /// Agency branches for trips whose effective route has no route row: only the feed's ''
    /// agency can match them, exactly what COALESCE(NULL, '') resolved to before.
    private static final String BRANCH_FROM_AGENCY_TRIP = """
        FROM static_agency a
        JOIN static_trips t ON t.feed_id = a.feed_id
        JOIN rt_trip_updates_meta m ON m.feed_id = t.feed_id AND m.trip_id = t.trip_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id AND h.feed_id = t.feed_id
        """;

    private static final String BRANCH_FROM_AGENCY_META = """
        FROM static_agency a
        JOIN rt_trip_updates_meta m ON m.feed_id = a.feed_id
        JOIN rt_trip_updates_hot h ON h.trip_update_id = m.id
        """;

    /// Anti-joins that keep the branches disjoint: a trip belongs to the static-trip branches
    /// exactly when its descriptor matches a static trip, and to the no-route-row agency branches
    /// exactly when its effective route id has no static_routes row.
    private static final String NO_STATIC_TRIP =
            "NOT EXISTS (SELECT 1 FROM static_trips t WHERE t.feed_id = m.feed_id AND t.trip_id = m.trip_id)";

    private static final String NO_ROUTE_ROW_FOR_STATIC_TRIP =
            "NOT EXISTS (SELECT 1 FROM static_routes r WHERE r.feed_id = t.feed_id AND r.route_id = t.route_id)";

    private static final String NO_ROUTE_ROW_FOR_META =
            "NOT EXISTS (SELECT 1 FROM static_routes r WHERE r.feed_id = m.feed_id AND r.route_id = m.route_id)";

    /// Shared projection of a live trip update, used by the page query and the single-row lookup.
    private static final String LIVE_TRIP_UPDATE_COLUMNS = """
        SELECT h.trip_update_id, h.feed_id::text AS feed_id, h.feed_ts, h.last_seen_at,
               m.entity_id, m.trip_id, m.route_id, m.start_date, m.start_time,
               t.trip_short_name, r.route_short_name, r.route_long_name, r.route_type, a.agency_name,
               (SELECT count(*) FROM rt_stop_time_updates_hot s
                WHERE s.trip_update_id = h.trip_update_id) AS stop_time_update_count,
               (SELECT s.delay_seconds
                -- delay_seconds is stored by the sink: the published delay, else the
                -- prediction minus the static plan for the same stop.
                FROM rt_stop_time_updates_hot s
                WHERE s.trip_update_id = h.trip_update_id
                  AND s.delay_seconds IS NOT NULL
                -- The last stop that reports a delay, not the first: the lowest stop
                -- sequence is often a stale value for a stop the trip has already passed.
                ORDER BY s.stop_sequence DESC
                LIMIT 1) AS current_delay,
               latest.stop_lat AS latest_stop_lat,
               latest.stop_lon AS latest_stop_lon,
               latest.stop_name AS latest_stop_name,
               -- The start the feed publishes, else the departure from the first static stop: many
               -- feeds leave start_time out of the trip descriptor, and without a start a trip that
               -- has not begun could not be told from one that is running.
               COALESCE(
                   ((m.start_date + m.start_time
                      + make_interval(days => COALESCE(m.start_time_overflow_days, 0)))
                    AT TIME ZONE COALESCE(a.agency_timezone, 'UTC')),
                   (SELECT ((m.start_date + COALESCE(st.departure_time, st.arrival_time)
                              + make_interval(days => COALESCE(
                                    CASE WHEN st.departure_time IS NOT NULL
                                         THEN st.departure_time_overflow_days
                                         ELSE st.arrival_time_overflow_days END,
                                    0)))
                            AT TIME ZONE COALESCE(a.agency_timezone, 'UTC'))
                    FROM static_stop_times st
                    WHERE st.feed_id = h.feed_id
                      AND st.trip_id = m.trip_id
                    ORDER BY st.stop_sequence ASC
                    LIMIT 1)) AS scheduled_start_at,
               -- The scheduled time of the trip's final static stop, i.e. when the trip ends.
               -- Planned times only: predictions are not used, so a late trip counts as finished
               -- on schedule. A scalar subquery, so Postgres evaluates it after sorting and paging
               -- and it runs for the rows of one page only.
               (SELECT ((m.start_date + COALESCE(st.arrival_time, st.departure_time)
                          + make_interval(days => COALESCE(
                                st.arrival_time_overflow_days,
                                st.departure_time_overflow_days,
                                0)))
                        AT TIME ZONE COALESCE(a.agency_timezone, 'UTC'))
                FROM static_stop_times st
                WHERE st.feed_id = h.feed_id
                  AND st.trip_id = m.trip_id
                ORDER BY st.stop_sequence DESC
                LIMIT 1) AS last_stop_at
        """;

    /// The sources of a live trip update: its hot row, its descriptor and the static schedule.
    ///
    /// The descriptor join is an inner join on purpose. The store writes the descriptor and the
    /// hot row in one transaction, so a hot row without a descriptor does not occur; with the inner
    /// join the planner may drive a filtered page from the descriptor's indexes (feed, trip, route
    /// and the search trigram) instead of scanning every hot row, which is what made the search box
    /// take seconds at a few million live trips.
    private static final String LIVE_TRIP_UPDATE_FROM = """
        FROM rt_trip_updates_hot h
        JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
        LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
        LEFT JOIN static_routes r
               ON r.feed_id = h.feed_id AND r.route_id = COALESCE(t.route_id, m.route_id)
        LEFT JOIN static_agency a
               ON a.feed_id = h.feed_id AND a.agency_id = COALESCE(r.agency_id, '')
        -- The most advanced stop with static coordinates: the best available position for
        -- a trip that only publishes stop time predictions. Index-only on the hot table's
        -- primary key and a primary-key lookup on static_stops, so it stays cheap per row.
        -- Every hot stop row is considered, not only the ones written by the latest flush:
        -- deduplication keeps an unchanged stop out of later writes, so its last_seen_at is
        -- older than the trip's even though it still describes the current trip.
        LEFT JOIN LATERAL (
            SELECT st.stop_name, st.stop_lat, st.stop_lon
            FROM static_stops st
            WHERE st.feed_id = h.feed_id
              AND st.stop_id = (
                  SELECT COALESCE(s.assigned_stop_id, s.stop_id)
                  FROM rt_stop_time_updates_hot s
                  WHERE s.trip_update_id = h.trip_update_id
                  ORDER BY s.stop_sequence DESC
                  LIMIT 1)
        ) latest ON TRUE
        """;

    /// The full live trip update projection, shared by the page query and the single-row lookup.
    private static final String LIVE_TRIP_UPDATE_SELECT = LIVE_TRIP_UPDATE_COLUMNS + LIVE_TRIP_UPDATE_FROM;

    private final DataSource dataSource;

    /// jOOQ context over the same pooled datasource; the DSL pilot queries run through it.
    private final DSLContext dsl;

    /// How long a trip stays on the map after reaching its final stop.
    private final long endedGraceSeconds;

    private volatile OverviewDto cachedOverview;

    private volatile long cachedOverviewAt;

    /// The last branched filter count, so polls and the page-form choice reuse it.
    private volatile FilterCount cachedFilterCount;

    @Inject
    public GtfsQueryRepository(
            DataSource dataSource,
            @ConfigProperty(name = "gtfsynq.api.markers.ended-grace", defaultValue = "5m") Duration endedGrace) {
        this.dataSource = dataSource;
        this.dsl = DSL.using(dataSource, SQLDialect.POSTGRES);
        this.endedGraceSeconds = Math.max(0, endedGrace.toSeconds());
    }

    public OverviewDto overview() {
        var now = System.nanoTime();
        var cached = cachedOverview;
        if (cached != null && now - cachedOverviewAt < OVERVIEW_CACHE_NANOS) {
            return cached;
        }

        // Static counts are maintained on static_feeds by the store app, so only the two
        // current-state tables still need a scan here.
        var sql = """
            SELECT (SELECT count(*) FROM static_feeds),
                   (SELECT coalesce(sum(route_count), 0) FROM static_feeds),
                   (SELECT coalesce(sum(stop_count), 0) FROM static_feeds),
                   (SELECT coalesce(sum(trip_count), 0) FROM static_feeds),
                   (SELECT count(*) FROM rt_trip_updates_hot),
                   (SELECT count(*) FROM rt_stop_time_updates_hot),
                   (SELECT max(last_seen_at) FROM rt_trip_updates_hot)
            """;
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(sql);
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

    /// Counts the feeds of one kind by the state of their last poll. The rules match the health tiles
    /// on the overview: a failed poll is an error, a rate limit or a poll older than 15 minutes is a
    /// warning, and a feed that was never polled is unknown.
    private static FeedHealthDto feedHealth(Connection connection, String kind) throws SQLException {
        // Static feeds: the latest poll of each loaded feed. Realtime feeds: their own poll rows.
        var sql = switch (kind) {
            case "static" -> """
                SELECT %s AS state, count(*)
                FROM static_feeds f
                LEFT JOIN LATERAL (
                    SELECT last_status, last_polled_at
                    FROM feed_poll_state
                    WHERE kind = 'static' AND feed_id = f.feed_id::text
                    ORDER BY last_polled_at DESC
                    LIMIT 1
                ) p ON TRUE
                GROUP BY 1
                """.formatted(FEED_STATE);
            case "realtime" -> """
                SELECT %s AS state, count(*)
                FROM feed_poll_state
                WHERE kind = 'realtime'
                GROUP BY 1
                """.formatted(FEED_STATE);
            default -> throw new IllegalArgumentException("Unknown feed kind " + kind);
        };
        Map<String, Long> counts = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql);
                var rs = statement.executeQuery()) {
            while (rs.next()) {
                counts.put(rs.getString(1), rs.getLong(2));
            }
        }
        return FeedHealthDto.of(counts);
    }

    /// Health state of a feed from its last poll; uses the bare poll columns, so it reads either query.
    private static final String FEED_STATE = """
        CASE
            WHEN last_status IS NULL THEN 'unknown'
            WHEN last_status IN ('HTTP_ERROR', 'ERROR') THEN 'error'
            WHEN last_status = 'RATE_LIMITED' OR last_polled_at < now() - interval '15 minutes' THEN 'warning'
            ELSE 'healthy'
        END\
        """;

    public List<String> feedIds() {
        // Probe the five enum values instead of scanning the (potentially large) hot table.
        var sql = """
            SELECT e::text
            FROM unnest(enum_range(NULL::feed_id_enum)) AS e
            WHERE EXISTS (SELECT 1 FROM static_feeds f WHERE f.feed_id = e)
               OR EXISTS (SELECT 1 FROM rt_trip_updates_hot h WHERE h.feed_id = e)
            ORDER BY 1
            """;
        List<String> feedIds = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(sql);
                var rs = statement.executeQuery()) {
            while (rs.next()) {
                feedIds.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list feeds", e);
        }
        return feedIds;
    }

    private static final Map<String, String> FEED_SORTS = Map.of(
            "feedId", "feed_id",
            "country", "country",
            "kind", "kind",
            "pollStatus", "poll_status",
            "size", "size_bytes",
            "ingestedAt", "ingested_at",
            "loadedAt", "loaded_at");

    public PageResponse<StaticFeedDto> staticFeeds(int page, int size) {
        return staticFeeds(page, size, false, null, null, null, null, null);
    }

    public PageResponse<StaticFeedDto> staticFeeds(
            int page,
            int size,
            boolean includeRealtime,
            String feedId,
            String search,
            String kind,
            String sort,
            String direction) {
        // The row source stays a plain-SQL island: LATERAL joins, array_agg and jsonb_agg gain
        // nothing from the DSL; only the paging wrapper around them converts.
        var rows = DSL.table("(" + feedRows(includeRealtime, kind) + ")").as("feeds");
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            conditions.add(DSL.condition("feed_id = ?", feedId));
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add(DSL.condition("strpos(lower(feed_id), lower(?)) > 0", searchTerm));
        }
        if (hasText(kind)) {
            conditions.add(DSL.condition("kind = ?", kind));
        }
        return jooqPage(
                rows,
                dsl.select(DSL.asterisk()).from(rows),
                conditions,
                sortColumn(FEED_SORTS, sort, "loaded_at"),
                sortOrder(direction),
                "feed_id",
                false,
                page,
                size,
                r -> new StaticFeedDto(
                        r.get("feed_id", String.class),
                        r.get("country", String.class),
                        r.get("sha256", String.class),
                        r.get("bucket", String.class),
                        r.get("object_key", String.class),
                        r.get("source_url", String.class),
                        r.get("object_etag", String.class),
                        r.get("source_etag", String.class),
                        r.get("source_last_modified", String.class),
                        r.get("size_bytes", Long.class),
                        utc(r, "ingested_at"),
                        utc(r, "loaded_at"),
                        stringList(r, "agency_names"),
                        r.get("kind", String.class),
                        r.get("poll_status", String.class),
                        utc(r, "last_polled_at"),
                        r.get("ingestion_stage", String.class),
                        utc(r, "ingestion_started_at"),
                        utc(r, "ingestion_finished_at"),
                        r.get("ingestion_outcome", String.class),
                        r.get("validation_violations", Long.class),
                        r.get("validation_skipped_rows", Long.class),
                        r.get("validation_warnings", Long.class),
                        validationSamples(jsonText(r, "validation_samples"))));
    }

    /// The rows the feed list pages over: the static archive rows with their latest poll and
    /// latest ingestion run, plus the polled realtime feeds when they are asked for.
    ///
    /// @param includeRealtime whether realtime feeds are listed even when no kind filter asks for them
    /// @param kind the requested feed kind, or {@code null} to leave it unfiltered
    /// @return the row source the page and count queries both select from
    private static String feedRows(boolean includeRealtime, String kind) {
        // A feed may describe several agencies, so they are aggregated into one array beside the
        // feed's row instead of widening the page by one row per agency.
        var rows = """
            SELECT f.feed_id::text, fr.country, f.sha256, f.bucket, f.object_key, f.source_url,
                   f.object_etag, f.source_etag, f.source_last_modified, f.size_bytes,
                   f.ingested_at, f.loaded_at, a.agency_names,
                   'static' AS kind, p.last_status::text AS poll_status, p.last_polled_at,
                   i.ingestion_stage, i.ingestion_started_at, i.ingestion_finished_at, i.ingestion_outcome,
                   i.validation_violations, i.validation_skipped_rows, i.validation_warnings, i.validation_samples
            FROM static_feeds f
            LEFT JOIN feeds fr ON fr.feed_id = f.feed_id::text
            LEFT JOIN LATERAL (
                SELECT last_status, last_polled_at
                FROM feed_poll_state
                WHERE kind = 'static' AND feed_id = f.feed_id::text
                ORDER BY last_polled_at DESC
                LIMIT 1
            ) p ON TRUE
            LEFT JOIN LATERAL (
                SELECT array_agg(agency_name ORDER BY agency_id) AS agency_names
                FROM static_agency
                WHERE feed_id = f.feed_id
            ) a ON TRUE
            LEFT JOIN LATERAL (
                SELECT r.stage::text AS ingestion_stage, r.started_at AS ingestion_started_at,
                       r.finished_at AS ingestion_finished_at, r.outcome AS ingestion_outcome,
                       r.violations AS validation_violations, r.skipped_rows AS validation_skipped_rows,
                       r.warnings AS validation_warnings,
                       COALESCE((SELECT jsonb_agg(jsonb_build_object(
                           'file', v.file, 'line', v.line, 'field', v.field, 'message', v.message,
                           'type', v.type, 'severity', v.severity::text)
                           ORDER BY v.file, v.line)
                           FROM static_ingestion_violations v
                           WHERE v.run_id = r.run_id), '[]'::jsonb) AS validation_samples
                FROM static_ingestion_runs r
                WHERE r.feed_id = f.feed_id::text
                ORDER BY r.started_at DESC
                LIMIT 1
            ) i ON TRUE
            """;
        // Polled GTFS-RT feeds have no stored archive: bucket and object key are empty, sha256 is the
        // digest of the last body, ingested_at is the last poll that brought a new body and loaded_at
        // the last poll of any outcome.
        if (includeRealtime || "realtime".equals(kind)) {
            rows += """
                UNION ALL
                SELECT r.feed_id, fr.country, COALESCE(r.sha256, ''), '', '', r.source_url,
                       NULL, r.source_etag, r.source_last_modified, r.size_bytes,
                       COALESCE(r.last_changed_at, r.last_polled_at), r.last_polled_at, NULL::text[],
                       'realtime', r.last_status::text, r.last_polled_at,
                       NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
                FROM feed_poll_state r
                LEFT JOIN feeds fr ON fr.feed_id = r.feed_id
                WHERE r.kind = 'realtime'
                """;
        }
        return rows;
    }

    /// Agency names available in the static tables, optionally limited to one feed.
    ///
    /// @param feedId feed filter, or {@code null} for all feeds
    /// @return distinct agency names in collation order
    public List<String> agencyNames(String feedId) {
        var filter = hasText(feedId) ? " WHERE feed_id = CAST(? AS feed_id_enum)" : "";
        var sql = "SELECT DISTINCT agency_name FROM static_agency" + filter + " ORDER BY agency_name";
        List<String> names = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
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

    public PageResponse<RouteDto> routes(
            String feedId, String search, Integer routeType, int page, int size, String sort, String direction) {
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            conditions.add(STATIC_ROUTES.FEED_ID.eq(feedEnum(feedId)));
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            // Plain-SQL island: the rendered text must keep matching the trigram expression index.
            conditions.add(DSL.condition(
                    "(route_id || ' ' || coalesce(route_short_name, '') || ' ' || coalesce(route_long_name, '')) ILIKE"
                            + " ? ESCAPE '\\'",
                    likePattern(searchTerm)));
        }
        if (routeType != null) {
            conditions.add(STATIC_ROUTES.ROUTE_TYPE.eq(routeType.shortValue()));
        }
        return jooqPage(
                STATIC_ROUTES,
                dsl.select(
                                STATIC_ROUTES.FEED_ID.cast(String.class).as("feed_id"),
                                STATIC_ROUTES.ROUTE_ID,
                                STATIC_ROUTES.ROUTE_SHORT_NAME,
                                STATIC_ROUTES.ROUTE_LONG_NAME,
                                STATIC_ROUTES.ROUTE_TYPE,
                                STATIC_ROUTES.ROUTE_COLOR,
                                STATIC_ROUTES.ROUTE_TEXT_COLOR)
                        .from(STATIC_ROUTES),
                conditions,
                sortColumn(ROUTE_SORTS, sort, "route_id"),
                sortOrder(direction),
                "route_id",
                true,
                page,
                size,
                r -> new RouteDto(
                        r.get("feed_id", String.class),
                        r.get("route_id", String.class),
                        r.get("route_short_name", String.class),
                        r.get("route_long_name", String.class),
                        r.get("route_type", Short.class).intValue(),
                        r.get("route_color", String.class),
                        r.get("route_text_color", String.class)));
    }

    /// One row per stop of {@code static_stops}. Conditions are composed as typed {@link Condition}s,
    /// so bind values can no longer drift out of order with their placeholders, and the feed
    /// filter binds the generated {@link FeedIdEnum} instead of a string plus a SQL cast. The
    /// trigram search predicate stays a plain-SQL island on purpose: its rendered text must keep
    /// matching the expression index on {@code (stop_id || ' ') || stop_name}.
    public PageResponse<StopDto> stops(
            String feedId, String search, Integer locationType, int page, int size, String sort, String direction) {
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            conditions.add(STATIC_STOPS.FEED_ID.eq(feedEnum(feedId)));
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            conditions.add(DSL.condition("(stop_id || ' ' || stop_name) ILIKE ? ESCAPE '\\'", likePattern(searchTerm)));
        }
        if (locationType != null) {
            conditions.add(STATIC_STOPS.LOCATION_TYPE.eq(locationType.shortValue()));
        }
        return jooqPage(
                STATIC_STOPS,
                dsl.select(
                                STATIC_STOPS.FEED_ID.cast(String.class).as("feed_id"),
                                STATIC_STOPS.STOP_ID,
                                STATIC_STOPS.STOP_NAME,
                                STATIC_STOPS.STOP_LAT,
                                STATIC_STOPS.STOP_LON,
                                STATIC_STOPS.LOCATION_TYPE,
                                STATIC_STOPS.PARENT_STATION)
                        .from(STATIC_STOPS),
                conditions,
                sortColumn(STOP_SORTS, sort, "stop_name"),
                sortOrder(direction),
                "stop_id",
                true,
                page,
                size,
                r -> {
                    Short lt = r.get("location_type", Short.class);
                    return new StopDto(
                            r.get("feed_id", String.class),
                            r.get("stop_id", String.class),
                            r.get("stop_name", String.class),
                            r.get("stop_lat", Double.class),
                            r.get("stop_lon", Double.class),
                            lt == null ? null : lt.intValue(),
                            r.get("parent_station", String.class));
                });
    }

    /// The merged view of stops across feeds, answered from the read models the store-app
    /// maintains in the merge transaction (V20261229_01__stop_read_models.sql): one row per
    /// {@code stop_clusters} cluster with its member count, or - at station level - one row per
    /// station in {@code stop_stations}, where each cluster has folded into its canonical
    /// stop's parent station cluster. Both views are single-table scans. A feed filter keeps
    /// rows whose member clusters include a stop of that feed; the size bounds apply to the
    /// displayed row's member and feed counts.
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
        // The merge service maintains both read models in the merge transaction, so each view
        // is a plain single-table scan - no query-time join, aggregate or fold.
        var table = stationLevel ? STOP_STATIONS : STOP_CLUSTERS;
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            // Clusters map to their member feeds through the aliases; stations through the
            // junction the merge service maintains, which keeps the pre-fold semantics. The
            // correlated subquery stays typed, so the feed bind keeps its enum cast.
            var feed = feedEnum(feedId);
            conditions.add(
                    stationLevel
                            ? DSL.exists(dsl.selectOne()
                                    .from(STOP_STATION_FEEDS)
                                    .where(STOP_STATION_FEEDS
                                            .STOP_UID
                                            .eq(STOP_STATIONS.STOP_UID)
                                            .and(STOP_STATION_FEEDS.FEED_ID.eq(feed))))
                            : DSL.exists(dsl.selectOne()
                                    .from(STATIC_STOP_ALIASES)
                                    .where(STATIC_STOP_ALIASES
                                            .STOP_UID
                                            .eq(STOP_CLUSTERS.STOP_UID)
                                            .and(STATIC_STOP_ALIASES.FEED_ID.eq(feed)))));
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            // Plain-SQL island: unqualified columns resolve against the scanned table, and the
            // rendered text must keep matching the trigram expression index.
            conditions.add(DSL.condition(
                    "(stop_uid || ' ' || stop_name || ' ' || canonical_stop_id) ILIKE ? ESCAPE '\\'",
                    likePattern(searchTerm)));
        }
        Field<Integer> memberCount = table.field(DSL.name("member_count"), Integer.class);
        Field<Integer> feedCount = table.field(DSL.name("feed_count"), Integer.class);
        if (minMemberCount != null) {
            conditions.add(memberCount.ge(minMemberCount));
        }
        if (maxMemberCount != null) {
            conditions.add(memberCount.le(maxMemberCount));
        }
        if (minFeedCount != null) {
            conditions.add(feedCount.ge(minFeedCount));
        }

        return jooqPage(
                table,
                dsl.select(
                                table.field(DSL.name("stop_uid")),
                                table.field(DSL.name("stop_name")),
                                table.field(DSL.name("stop_lat")),
                                table.field(DSL.name("stop_lon")),
                                table.field(DSL.name("canonical_feed"), FeedIdEnum.class)
                                        .cast(String.class)
                                        .as("canonical_feed"),
                                table.field(DSL.name("canonical_stop_id")),
                                table.field(DSL.name("feed_count")),
                                table.field(DSL.name("member_count")))
                        .from(table),
                conditions,
                sortColumn(STOP_CLUSTER_SORTS, sort, "stop_name"),
                sortOrder(direction),
                "stop_uid",
                // With a search term the filter runs before the sort, so the trigram index
                // answers it and only the matches are sorted; without one the plain query lets
                // the planner walk the (stop_name, stop_uid) index and stop after the page.
                searchTerm != null,
                page,
                size,
                r -> new StopClusterDto(
                        r.get("stop_uid", String.class),
                        r.get("stop_name", String.class),
                        r.get("stop_lat", Double.class),
                        r.get("stop_lon", Double.class),
                        r.get("canonical_feed", String.class),
                        r.get("canonical_stop_id", String.class),
                        r.get("feed_count", Integer.class),
                        r.get("member_count", Integer.class).longValue()));
    }

    public PageResponse<TripDto> trips(
            String feedId, String search, Integer directionId, int page, int size, String sort, String direction) {
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            conditions.add(STATIC_TRIPS.FEED_ID.eq(feedEnum(feedId)));
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            // Plain-SQL island: the rendered text must keep matching the trigram expression index.
            conditions.add(DSL.condition(
                    "(trip_id || ' ' || route_id || ' ' || service_id) ILIKE ? ESCAPE '\\'", likePattern(searchTerm)));
        }
        if (directionId != null) {
            conditions.add(STATIC_TRIPS.DIRECTION_ID.eq(directionId.shortValue()));
        }
        return jooqPage(
                STATIC_TRIPS,
                dsl.select(
                                STATIC_TRIPS.FEED_ID.cast(String.class).as("feed_id"),
                                STATIC_TRIPS.TRIP_ID,
                                STATIC_TRIPS.ROUTE_ID,
                                STATIC_TRIPS.SERVICE_ID,
                                STATIC_TRIPS.DIRECTION_ID)
                        .from(STATIC_TRIPS),
                conditions,
                sortColumn(TRIP_SORTS, sort, "trip_id"),
                sortOrder(direction),
                "trip_id",
                true,
                page,
                size,
                r -> {
                    Short dir = r.get("direction_id", Short.class);
                    return new TripDto(
                            r.get("feed_id", String.class),
                            r.get("trip_id", String.class),
                            r.get("route_id", String.class),
                            r.get("service_id", String.class),
                            dir == null ? null : dir.intValue());
                });
    }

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
        if (hasText(agency) || hasText(route) || routeType != null) {
            // Agency, route and route-type filters resolve a trip's effective route through the
            // static schedule or the published descriptor. The page is answered by one of two
            // exact forms chosen by the match count (see livePageFiltered): index-driven branches
            // for selective filters, a sort-ordered walk with semi-join predicates for dense ones.
            var pageIndex = Math.clamp(page, 0, MAX_PAGE);
            var pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
            var key = new FilterKey(feedId, searchTerm, agency, route, routeType);
            return livePageFiltered(
                    key,
                    liveFilterBranches(feedId, searchTerm, agency, route, routeType),
                    sort,
                    direction,
                    pageIndex,
                    pageSize,
                    includeTotal);
        }

        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("h.feed_id = CAST(? AS feed_id_enum)");
            parameters.add(feedId);
        }
        if (searchTerm != null) {
            conditions.add(SEARCH_CONDITION);
            addLike(parameters, searchTerm);
        }

        // A search term is answered from the descriptor's trigram index, and that needs the
        // descriptor join to be inner. With no predicate on the descriptor, Postgres leaves the
        // join out and counts the hot rows, where proving every descriptor exists costs an index
        // probe per live trip (half a second at three million).
        var metaJoin = searchTerm == null ? "LEFT JOIN" : "JOIN";
        var count = "SELECT count(*) FROM rt_trip_updates_hot h " + metaJoin
                + " rt_trip_updates_meta m ON m.id = h.trip_update_id";
        String order =
                sortColumn(LIVE_SORTS, sort, "h.last_seen_at") + " " + direction(direction) + ", h.trip_update_id DESC";
        return livePage(count, conditions, parameters, order, page, size, includeTotal);
    }

    /// The resolution cases of a live page filtered by agency, route id or route type, as disjoint
    /// branches that the caller combines with UNION ALL. Writing the cases separately is what makes
    /// the filters fast: the former single query joined the static schedule through
    /// COALESCE(t.route_id, m.route_id) and COALESCE(r.agency_id, ''), expressions no index can
    /// serve, so every filter change walked the whole hot table and probed every static partition
    /// per row. Each branch instead starts from the selective side — the matching static trips,
    /// routes or agencies — and reaches the hot rows over the existing (feed_id, trip_id) and
    /// (feed_id, route_id) indexes and the hot primary key, so its cost follows the number of
    /// matches instead of the number of live trips.
    ///
    /// The branches are disjoint by construction (static trip exists or not; route row exists or
    /// not), so UNION ALL neither drops nor doubles rows. Feed and search conditions are pushed
    /// into every branch.
    static List<LiveBranch> liveFilterBranches(
            String feedId, String searchTerm, String agency, String route, Integer routeType) {
        var branches = new ArrayList<LiveBranch>();
        if (hasText(agency)) {
            // Static trip with a route row: agency -> routes -> trips -> descriptors -> hot rows.
            var withRouteRow = new BranchBuilder(BRANCH_FROM_AGENCY_ROUTE_TRIP).where("a.agency_name = ?", agency);
            if (hasText(route)) {
                withRouteRow.where("t.route_id ILIKE ? ESCAPE '\\'", likePattern(route));
            }
            if (routeType != null) {
                withRouteRow.where("r.route_type = ?", routeType);
            }
            branches.add(withRouteRow.common(feedId, searchTerm).build());

            // No static trip, route row via the published route id.
            var published = new BranchBuilder(BRANCH_FROM_AGENCY_ROUTE_META)
                    .where("a.agency_name = ?", agency)
                    .where(NO_STATIC_TRIP);
            if (hasText(route)) {
                published.where("m.route_id ILIKE ? ESCAPE '\\'", likePattern(route));
            }
            if (routeType != null) {
                published.where("r.route_type = ?", routeType);
            }
            branches.add(published.common(feedId, searchTerm).build());

            if (routeType == null) {
                // No route row for the effective route id: only the feed's '' agency matches, which
                // is what COALESCE(r.agency_id, '') resolved to. A route-type filter cannot match
                // these rows (no route row, no route type), so they only exist without one.
                var staticNoRouteRow = new BranchBuilder(BRANCH_FROM_AGENCY_TRIP)
                        .where("a.agency_id = ''")
                        .where("a.agency_name = ?", agency)
                        .where(NO_ROUTE_ROW_FOR_STATIC_TRIP);
                if (hasText(route)) {
                    staticNoRouteRow.where("t.route_id ILIKE ? ESCAPE '\\'", likePattern(route));
                }
                branches.add(staticNoRouteRow.common(feedId, searchTerm).build());

                var publishedNoRouteRow = new BranchBuilder(BRANCH_FROM_AGENCY_META)
                        .where("a.agency_id = ''")
                        .where("a.agency_name = ?", agency)
                        .where(NO_STATIC_TRIP);
                if (hasText(route)) {
                    // The substring predicate already excludes a NULL published route id.
                    publishedNoRouteRow
                            .where(NO_ROUTE_ROW_FOR_META)
                            .where("m.route_id ILIKE ? ESCAPE '\\'", likePattern(route));
                } else {
                    publishedNoRouteRow.where("(m.route_id IS NULL OR " + NO_ROUTE_ROW_FOR_META + ")");
                }
                branches.add(publishedNoRouteRow.common(feedId, searchTerm).build());
            }
            return branches;
        }

        if (hasText(route) && routeType != null) {
            branches.add(new BranchBuilder(BRANCH_FROM_ROUTE_TRIP)
                    .where("t.route_id ILIKE ? ESCAPE '\\'", likePattern(route))
                    .where("r.route_type = ?", routeType)
                    .common(feedId, searchTerm)
                    .build());
            branches.add(new BranchBuilder(BRANCH_FROM_ROUTE_META)
                    .where("m.route_id ILIKE ? ESCAPE '\\'", likePattern(route))
                    .where("r.route_type = ?", routeType)
                    .where(NO_STATIC_TRIP)
                    .common(feedId, searchTerm)
                    .build());
            return branches;
        }

        if (hasText(route)) {
            branches.add(new BranchBuilder(BRANCH_FROM_STATIC_TRIP)
                    .where("t.route_id ILIKE ? ESCAPE '\\'", likePattern(route))
                    .common(feedId, searchTerm)
                    .build());
            branches.add(new BranchBuilder(BRANCH_FROM_META)
                    .where("m.route_id ILIKE ? ESCAPE '\\'", likePattern(route))
                    .where(NO_STATIC_TRIP)
                    .common(feedId, searchTerm)
                    .build());
            return branches;
        }

        // Route type alone.
        branches.add(new BranchBuilder(BRANCH_FROM_ROUTE_TRIP)
                .where("r.route_type = ?", routeType)
                .common(feedId, searchTerm)
                .build());
        branches.add(new BranchBuilder(BRANCH_FROM_ROUTE_META)
                .where("r.route_type = ?", routeType)
                .where(NO_STATIC_TRIP)
                .common(feedId, searchTerm)
                .build());
        return branches;
    }

    /// The count over the branches: one UNION ALL of the resolution cases, so the count costs
    /// the matches instead of the whole hot table.
    static BoundSql liveCountQuery(List<LiveBranch> branches) {
        var sql = new StringBuilder("SELECT count(*) FROM (");
        List<Object> parameters = new ArrayList<>();
        for (var index = 0; index < branches.size(); index++) {
            var branch = branches.get(index);
            sql.append(index == 0 ? "" : " UNION ALL ")
                    .append("(SELECT h.trip_update_id ")
                    .append(branch.from())
                    .append(" WHERE ")
                    .append(branch.where())
                    .append(')');
            parameters.addAll(branch.parameters());
        }
        sql.append(") u");
        return new BoundSql(sql.toString(), List.copyOf(parameters));
    }

    /// The drive form of a filtered page: each branch carries its own ORDER BY + LIMIT of
    /// (page + 1) * size rows. Because the branches are disjoint, the global top of any page is
    /// contained in each branch's own top of the same size, so the outer query only merges and
    /// cuts them. Cost follows the number of matches, which makes this form right for selective
    /// filters and wrong for dense ones (it materializes every match before cutting).
    static BoundSql liveDrivePageQuery(
            List<LiveBranch> branches, String sort, String direction, int pageIndex, int pageSize) {
        var innerOrder =
                sortColumn(LIVE_SORTS, sort, "h.last_seen_at") + " " + direction(direction) + ", h.trip_update_id DESC";
        var outerOrder = sortColumn(LIVE_SORT_ALIASES, sort, "last_seen_at") + " " + direction(direction)
                + ", trip_update_id DESC";
        var branchLimit = (long) pageIndex * pageSize + pageSize;

        var pageSql = new StringBuilder("SELECT trip_update_id FROM (");
        List<Object> pageParameters = new ArrayList<>();
        for (var index = 0; index < branches.size(); index++) {
            var branch = branches.get(index);
            pageSql.append(index == 0 ? "" : " UNION ALL ")
                    .append("(SELECT h.trip_update_id AS trip_update_id, h.last_seen_at AS last_seen_at,")
                    .append(" h.feed_ts AS feed_ts, m.trip_id AS trip_id, m.route_id AS route_id ")
                    .append(branch.from())
                    .append(" WHERE ")
                    .append(branch.where())
                    .append(" ORDER BY ")
                    .append(innerOrder)
                    .append(" LIMIT ?)");
            pageParameters.addAll(branch.parameters());
            pageParameters.add(branchLimit);
        }
        pageSql.append(") u ORDER BY ").append(outerOrder).append(" LIMIT ? OFFSET ?");
        pageParameters.add((long) pageSize);
        pageParameters.add((long) pageIndex * pageSize);
        return new BoundSql(pageSql.toString(), List.copyOf(pageParameters));
    }

    /// The walk form of a filtered page: one query that walks the hot table in sort order and
    /// evaluates each filter as semi-join predicates, so it stops as soon as the page is full.
    /// Cost follows the rows walked past, which makes this form right for dense filters and wrong
    /// for selective ones (it walks the whole table). The predicates mirror the branch cases
    /// exactly: static trip with or without a route row, published route id with or without one.
    static BoundSql liveWalkPageQuery(
            String feedId,
            String searchTerm,
            String agency,
            String route,
            Integer routeType,
            String sort,
            String direction,
            int pageIndex,
            int pageSize) {
        List<String> conditions = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        if (hasText(feedId)) {
            conditions.add("h.feed_id = CAST(? AS feed_id_enum)");
            parameters.add(feedId);
        }
        if (searchTerm != null) {
            conditions.add(SEARCH_CONDITION);
            parameters.add(likePattern(searchTerm));
        }
        if (hasText(route)) {
            conditions.add("""
                (EXISTS (SELECT 1 FROM static_trips t
                          WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id
                            AND t.route_id ILIKE ? ESCAPE '\\')
                  OR (NOT EXISTS (SELECT 1 FROM static_trips t
                                  WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id)
                      AND m.route_id ILIKE ? ESCAPE '\\'))\
                """);
            parameters.add(likePattern(route));
            parameters.add(likePattern(route));
        }
        if (routeType != null) {
            conditions.add("""
                (EXISTS (SELECT 1 FROM static_trips t
                          JOIN static_routes r ON r.feed_id = t.feed_id AND r.route_id = t.route_id
                          WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id AND r.route_type = ?)
                  OR (NOT EXISTS (SELECT 1 FROM static_trips t
                                  WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id)
                      AND EXISTS (SELECT 1 FROM static_routes r
                                  WHERE r.feed_id = h.feed_id AND r.route_id = m.route_id
                                    AND r.route_type = ?)))\
                """);
            parameters.add(routeType);
            parameters.add(routeType);
        }
        if (hasText(agency)) {
            conditions.add("""
                (EXISTS (SELECT 1 FROM static_trips t
                          LEFT JOIN static_routes r ON r.feed_id = t.feed_id AND r.route_id = t.route_id
                          LEFT JOIN static_agency a ON a.feed_id = t.feed_id
                                 AND a.agency_id = COALESCE(r.agency_id, '')
                          WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id AND a.agency_name = ?)
                  OR (NOT EXISTS (SELECT 1 FROM static_trips t
                                  WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id)
                      AND (EXISTS (SELECT 1 FROM static_routes r
                                    LEFT JOIN static_agency a ON a.feed_id = r.feed_id
                                           AND a.agency_id = COALESCE(r.agency_id, '')
                                    WHERE r.feed_id = h.feed_id AND r.route_id = m.route_id
                                      AND a.agency_name = ?)
                          OR (NOT EXISTS (SELECT 1 FROM static_routes r
                                          WHERE r.feed_id = h.feed_id AND r.route_id = m.route_id)
                              AND EXISTS (SELECT 1 FROM static_agency a
                                          WHERE a.feed_id = h.feed_id AND a.agency_id = ''
                                            AND a.agency_name = ?)))))\
                """);
            parameters.add(agency);
            parameters.add(agency);
            parameters.add(agency);
        }
        var where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        var order =
                sortColumn(LIVE_SORTS, sort, "h.last_seen_at") + " " + direction(direction) + ", h.trip_update_id DESC";
        var sql = "SELECT h.trip_update_id FROM rt_trip_updates_hot h"
                + " JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id"
                + where + " ORDER BY " + order + " LIMIT ? OFFSET ?";
        parameters.add((long) pageSize);
        parameters.add((long) pageIndex * pageSize);
        return new BoundSql(sql, List.copyOf(parameters));
    }

    /// Executes a filtered live page: the branched count (cached briefly per filter combination),
    /// then the page of ids in the form the count selects, then the full projection for those ids,
    /// shared with the plain path.
    private PageResponse<TripUpdateDto> livePageFiltered(
            FilterKey key,
            List<LiveBranch> branches,
            String sort,
            String direction,
            int pageIndex,
            int pageSize,
            boolean includeTotal) {
        try (Connection connection = dataSource.getConnection()) {
            var count = filterCount(connection, key, branches);
            var page = count.total() <= driveFormThreshold(count.hotRows())
                    ? liveDrivePageQuery(branches, sort, direction, pageIndex, pageSize)
                    : liveWalkPageQuery(
                            key.feedId(),
                            key.search(),
                            key.agency(),
                            key.route(),
                            key.routeType(),
                            sort,
                            direction,
                            pageIndex,
                            pageSize);

            var ids = new ArrayList<Long>();
            try (PreparedStatement statement = connection.prepareStatement(page.sql())) {
                bind(statement, page.parameters());
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
            }

            var items = liveRows(connection, ids);
            long total = includeTotal ? count.total() : -1;
            var totalPages = includeTotal ? (int) Math.min((total + pageSize - 1) / pageSize, (long) MAX_PAGE + 1) : -1;
            return new PageResponse<>(items, pageIndex, pageSize, total, totalPages);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// The branched count for a filter combination, reused for {@link #COUNT_CACHE_NANOS} so a
    /// poll never re-pays a dense count and the page-form choice never needs a second query.
    private FilterCount filterCount(Connection connection, FilterKey key, List<LiveBranch> branches)
            throws SQLException {
        var cached = cachedFilterCount;
        var now = System.nanoTime();
        if (cached != null && cached.key().equals(key) && now - cached.countedAt() < COUNT_CACHE_NANOS) {
            return cached;
        }
        var countQuery = liveCountQuery(branches);
        long total;
        try (PreparedStatement statement = connection.prepareStatement(countQuery.sql())) {
            bind(statement, countQuery.parameters());
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                total = rs.getLong(1);
            }
        }
        var entry = new FilterCount(key, total, hotRows(connection), now);
        cachedFilterCount = entry;
        return entry;
    }

    /// The planner's own estimate of the hot table size, free to read and fresh enough to scale
    /// the form-choice threshold with the table.
    private static long hotRows(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT GREATEST(reltuples, 1)::bigint FROM pg_class WHERE oid = 'rt_trip_updates_hot'::regclass")) {
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /// The match count below which the drive form pages cheaper than the walk form. The drive
    /// form costs about one probe per match; the walk form costs one probe per row it walks past
    /// and walks roughly 50 / density rows for a full page — so the crossover grows with the
    /// square root of the hot table size.
    static long driveFormThreshold(long hotRows) {
        return Math.max(1000, (long) (10 * Math.sqrt(Math.max(hotRows, 1))));
    }

    /// Pages the live trip updates in two steps: the ids of the page, then the rows of those ids.
    ///
    /// The projection carries several correlated lookups per row (the stop count, the current
    /// delay, the latest stop, two static schedule probes), so evaluating it for every row the sort
    /// walked past made a deep page cost seconds - an {@code OFFSET 100000} page took ten seconds
    /// with three million live trips, because the offset rows are projected before they are
    /// discarded. Selecting only {@code trip_update_id} for the page keeps the walk cheap, and the
    /// projection then runs for the fifty rows that are actually returned.
    private PageResponse<TripUpdateDto> livePage(
            String count,
            List<String> conditions,
            List<Object> parameters,
            String order,
            int page,
            int size,
            boolean includeTotal) {
        var pageIndex = Math.clamp(page, 0, MAX_PAGE);
        var pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        var where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);

        try (Connection connection = dataSource.getConnection()) {
            long total = -1;
            if (includeTotal) {
                try (PreparedStatement statement = connection.prepareStatement(count + where)) {
                    bind(statement, parameters);
                    try (ResultSet rs = statement.executeQuery()) {
                        rs.next();
                        total = rs.getLong(1);
                    }
                }
            }

            var ids = livePageIds(connection, where, parameters, order, pageIndex, pageSize);
            var items = liveRows(connection, ids);
            var totalPages = includeTotal ? (int) Math.min((total + pageSize - 1) / pageSize, (long) MAX_PAGE + 1) : -1;
            return new PageResponse<>(items, pageIndex, pageSize, total, totalPages);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// The ids of one page of live trips, ordered like the full projection would be.
    private List<Long> livePageIds(
            Connection connection, String where, List<Object> parameters, String order, int pageIndex, int pageSize)
            throws SQLException {
        var sql =
                "SELECT h.trip_update_id " + LIVE_TRIP_UPDATE_FROM + where + " ORDER BY " + order + " LIMIT ? OFFSET ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            statement.setInt(parameters.size() + 1, pageSize);
            statement.setLong(parameters.size() + 2, (long) pageIndex * pageSize);
            try (ResultSet rs = statement.executeQuery()) {
                var ids = new ArrayList<Long>(pageSize);
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
                return ids;
            }
        }
    }

    /// Loads the full projection for the ids of one page, keeping the order of {@code ids}.
    private List<TripUpdateDto> liveRows(Connection connection, List<Long> ids) throws SQLException {
        if (ids.isEmpty()) {
            return List.of();
        }
        var sql = LIVE_TRIP_UPDATE_SELECT + " WHERE h.trip_update_id IN (" + "?,".repeat(ids.size() - 1) + "?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (var index = 0; index < ids.size(); index++) {
                statement.setLong(index + 1, ids.get(index));
            }
            try (ResultSet rs = statement.executeQuery()) {
                var byId = new HashMap<Long, TripUpdateDto>(ids.size());
                while (rs.next()) {
                    var row = tripUpdate(rs);
                    byId.put(row.tripUpdateId(), row);
                }
                var items = new ArrayList<TripUpdateDto>(ids.size());
                for (var id : ids) {
                    var row = byId.get(id);
                    if (row != null) {
                        items.add(row);
                    }
                }
                return items;
            }
        }
    }

    /// Loads one live trip update by its hot-table id.
    ///
    /// The UI needs the full row when the user opens a trip from a map marker, because the marker
    /// itself carries only the fields needed to draw and label it.
    ///
    /// @param tripUpdateId hot table row id
    /// @return the update, or empty when the row disappeared between the map poll and the click
    public Optional<TripUpdateDto> liveTripUpdate(long tripUpdateId) {
        var sql = LIVE_TRIP_UPDATE_SELECT + " WHERE h.trip_update_id = ?";
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, tripUpdateId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(tripUpdate(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    private static TripUpdateDto tripUpdate(ResultSet rs) throws SQLException {
        return new TripUpdateDto(
                rs.getLong("trip_update_id"),
                rs.getString("feed_id"),
                offsetDateTime(rs, "feed_ts"),
                offsetDateTime(rs, "last_seen_at"),
                rs.getString("entity_id"),
                rs.getString("trip_id"),
                rs.getString("route_id"),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("start_time", LocalTime.class),
                rs.getInt("stop_time_update_count"),
                nullableInt(rs, "current_delay"),
                rs.getString("trip_short_name"),
                rs.getString("route_short_name"),
                rs.getString("route_long_name"),
                rs.getString("agency_name"),
                nullableInt(rs, "route_type"),
                rs.getObject("latest_stop_lat", Double.class),
                rs.getObject("latest_stop_lon", Double.class),
                rs.getString("latest_stop_name"),
                offsetDateTime(rs, "scheduled_start_at"),
                offsetDateTime(rs, "last_stop_at"));
    }

    /// One marker per live trip that has static coordinates for the most advanced stop it has already
    /// reached.
    ///
    /// Unpaged on purpose: the map shows the whole live set, while the table pages. The projection
    /// leaves out the stop count and the agency join the table query adds, so plotting every trip
    /// stays cheap.
    ///
    /// Some operators publish predictions for the whole route, including stops the trip has not
    /// reached yet. The position therefore comes from the highest stop sequence whose predicted time
    /// is not in the future; a stop without any time information cannot be classified, so it is kept
    /// rather than hiding a delay-only feed.
    ///
    /// A trip that has reached its final static stop, with a predicted (or planned) time older
    /// than {@code gtfsynq.api.markers.ended-grace}, is left out. The hot tables keep an ended trip
    /// for the retention window after its last update, so without this the map would draw it long
    /// after it finished.
    ///
    /// The position and the delay come from one backward primary-key scan per trip. The delay
    /// lookup the table uses only runs as a fallback for trips whose reached stop reports no delay,
    /// which keeps the marker identical to the table's current delay while halving the scans on a
    /// typical feed. Duplicate hot rows for the same trip (different entities or service dates) are
    /// reduced to the one whose reached stop has the latest actual time, so a cluster counts trips,
    /// not updates.
    public List<TripMarkerDto> liveTripMarkers() {
        // Reads the per-trip latest reached stop and the trip's terminal stop, both materialized
        // by store-app as it writes the hot tables, instead of resolving either here with a
        // lateral subquery per hot trip. Those laterals were millions of correlated probes into
        // the partitioned static_stop_times per refresh and measured past this datasource's 15s
        // statement_timeout at production hot-table sizes - where a timed-out refresh is
        // swallowed and the map silently keeps its last good snapshot.
        //
        // The terminal comparison itself stays here: it compares the reached stop with the trip's
        // final static stop, which is a property of the static schedule rather than of the live
        // update.
        var sql = """
            SELECT h.feed_id::text AS feed_id, h.trip_update_id,
                   ls.stop_time, ls.stop_sequence,
                   latest.stop_lat, latest.stop_lon, latest.stop_name,
                   r.route_short_name, r.route_type, t.trip_short_name,
                   m.route_id, m.trip_id, m.entity_id,
                   ls.delay_seconds AS current_delay
            FROM rt_trip_latest_stop ls
            JOIN rt_trip_updates_hot h ON h.trip_update_id = ls.trip_update_id
            LEFT JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
            LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
            LEFT JOIN static_routes r
                   ON r.feed_id = h.feed_id AND r.route_id = COALESCE(t.route_id, m.route_id)
            LEFT JOIN static_agency a
                   ON a.feed_id = h.feed_id AND a.agency_id = COALESCE(r.agency_id, '')
            LEFT JOIN static_stops latest
                   ON latest.feed_id = h.feed_id AND latest.stop_id = ls.stop_id
            -- The trip's final static stop, materialized by store-app as it writes the hot
            -- tables: the schedule's last stop sequence and its planned-time offset, so this
            -- refresh pays no per-row probe into static_stop_times. Used to tell a running trip
            -- from one that has already finished - the hot tables keep an ended trip for the
            -- retention window (one hour by default) after its last update, so the map has to
            -- stop drawing it from the schedule rather than wait for the row to be pruned. A trip
            -- whose row is missing (written before the materialization existed, or dropped by a
            -- static revision swap) simply keeps its marker until its next update rebuilds it.
            LEFT JOIN rt_trip_terminal_stop terminal ON terminal.trip_update_id = h.trip_update_id
            -- The materialized row carries a cursor while the trip has not reached its first stop
            -- yet (stop_sequence IS NULL); such a trip has no reached stop to plot until the
            -- store-app advancer rebuilds the row, so it is filtered out here.
            --
            -- A trip without a position has no marker; the live rows carry the stop id, so a
            -- feed whose static stops have no coordinates drops out here.
            WHERE ls.stop_sequence IS NOT NULL
              AND latest.stop_lat IS NOT NULL AND latest.stop_lon IS NOT NULL
              -- Once the reached stop is the final one and its predicted (or, when the feed
              -- publishes no prediction there, its planned) time has passed, the trip is over.
              -- The grace period keeps a trip visible while it is arriving, even though the
              -- terminal time has just gone by. The planned time is the materialized offset added
              -- to the service day and resolved in the agency timezone - the same expression the
              -- read-time lateral used to compute per row.
              AND NOT (
                  terminal.last_stop_sequence IS NOT NULL
                  AND ls.stop_sequence >= terminal.last_stop_sequence
                  AND COALESCE(ls.stop_time, ((m.start_date + terminal.last_stop_offset)
                      AT TIME ZONE COALESCE(a.agency_timezone, 'UTC'))) IS NOT NULL
                  AND COALESCE(ls.stop_time, ((m.start_date + terminal.last_stop_offset)
                      AT TIME ZONE COALESCE(a.agency_timezone, 'UTC')))
                      < now() - make_interval(secs => ?)
              )
            """;
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(sql)) {
            statement.setDouble(1, endedGraceSeconds);
            try (ResultSet rs = statement.executeQuery()) {
                // One marker per trip: a feed can publish several hot rows for the same trip (another
                // entity or service date), and the row whose reached stop is latest in time is the
                // current prediction.
                var byTrip = new HashMap<TripKey, MarkerRow>();
                List<TripMarkerDto> unkeyed = new ArrayList<>();
                while (rs.next()) {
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
                            offsetDateTime(rs, "stop_time"));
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
                    var stopTime = offsetDateTime(rs, "stop_time");
                    var stopSequence = rs.getInt("stop_sequence");
                    var key = new TripKey(rs.getString("feed_id"), keyId);
                    var existing = byTrip.get(key);
                    if (existing == null
                            || isLater(stopTime, stopSequence, existing.stopTime(), existing.stopSequence())) {
                        byTrip.put(key, new MarkerRow(marker, stopTime, stopSequence));
                    }
                }
                var items = new ArrayList<TripMarkerDto>(byTrip.size() + unkeyed.size());
                byTrip.values().forEach(row -> items.add(row.marker()));
                items.addAll(unkeyed);
                return items;
            }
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

    /// One resolution case of a filtered live page: its from-clause, its WHERE predicate (without
    /// the keyword) and the parameters of its ? placeholders, in textual order.
    record LiveBranch(String from, String where, List<Object> parameters) {}

    /// A SQL statement with its parameters ready to bind, in textual ? order.
    record BoundSql(String sql, List<Object> parameters) {}

    /// The filter combination a cached count belongs to.
    record FilterKey(String feedId, String search, String agency, String route, Integer routeType) {}

    /// A cached branched count and the hot-table size the page-form choice was made against.
    record FilterCount(FilterKey key, long total, long hotRows, long countedAt) {}

    /// Accumulates one branch's predicate and parameters while the filter combination is decided.
    private static final class BranchBuilder {
        private final String from;
        private final List<String> conditions = new ArrayList<>();
        private final List<Object> parameters = new ArrayList<>();

        private BranchBuilder(String from) {
            this.from = from;
        }

        private BranchBuilder where(String condition) {
            conditions.add(condition);
            return this;
        }

        private BranchBuilder where(String condition, Object parameter) {
            conditions.add(condition);
            parameters.add(parameter);
            return this;
        }

        private BranchBuilder common(String feedId, String searchTerm) {
            if (hasText(feedId)) {
                where("h.feed_id = CAST(? AS feed_id_enum)", feedId);
            }
            if (searchTerm != null) {
                where(SEARCH_CONDITION, likePattern(searchTerm));
            }
            return this;
        }

        private LiveBranch build() {
            return new LiveBranch(from, String.join(" AND ", conditions), List.copyOf(parameters));
        }
    }

    /// Stops of one live trip: the whole static schedule with the live stop time updates layered on
    /// top. Both sides are fetched with simple index lookups and merged in Java, so the SQL cannot
    /// fan out across stop sequences.
    public List<StopTimeUpdateDto> liveStopTimeUpdates(long tripUpdateId) {
        return TripStopMerge.merge(scheduledStops(tripUpdateId), liveStopTimes(tripUpdateId));
    }

    /// The board of one merged stop cluster: the predictions at its station family across feeds,
    /// ordered by event time, with the static schedule filling the gaps. The family is the
    /// cluster's member stops plus their parent stations and every sibling platform, so one board
    /// answers for a whole station. A trip counts as live while it sits in
    /// {@code rt_trip_updates_hot}; its scheduled stop times resolve against the start date the
    /// live message carries and the agency time zone, the same rule the trip detail pane uses. A
    /// family stop with a usable live prediction, or a SKIPPED one, keeps the live row alone; a
    /// stop the feed never updated, or updated without a raw or effective time, falls back to its
    /// scheduled time. Departures read the departure time, arrivals the arrival time, each falling
    /// back to the other raw time and then the effective times derived from a delay. A prediction
    /// that names its stop only through {@code assigned_stop_id} does not match, because the stop
    /// index leads with {@code stop_id}. Live rows without a descriptor route id resolve the route
    /// and its short name through the static trip.
    /// Every row carries the trip's destination, the name of its last scheduled stop, resolved
    /// from the static schedule only for the rows the limit kept.
    public List<StationBoardEntryDto> stationBoard(
            String stopUid, String direction, Instant from, Instant to, int limit) {
        var arrivals = "ARRIVALS".equals(direction);
        var liveEventTime = arrivals
                ? "COALESCE(h.arrival_time, h.departure_time, h.effective_arrival_time, h.effective_departure_time)"
                : "COALESCE(h.departure_time, h.arrival_time, h.effective_departure_time, h.effective_arrival_time)";
        var staticEventTime =
                arrivals ? "COALESCE(sr.resolved_arr, sr.resolved_dep)" : "COALESCE(sr.resolved_dep, sr.resolved_arr)";
        var sql = """
            SELECT b.trip_update_id, b.feed_id::text AS feed_id, b.stop_sequence, b.stop_id,
                   b.trip_id, b.route_id, b.route_short_name, b.stop_name,
                   b.event_time,
                   b.scheduled_arrival_time, b.scheduled_departure_time,
                   b.arrival_delay_seconds, b.departure_delay_seconds,
                   b.schedule_relationship,
                   d.stop_name AS destination,
                   b.agency_name
            FROM (
                WITH RECURSIVE family(feed_id, stop_id) AS (
                    SELECT a.feed_id, a.stop_id
                    FROM static_stop_aliases a
                    WHERE a.stop_uid = ?
                    UNION
                    SELECT n.feed_id, n.stop_id
                    FROM family f
                    CROSS JOIN LATERAL (
                        SELECT s.feed_id, s.parent_station AS stop_id
                        FROM static_stops s
                        WHERE s.feed_id = f.feed_id AND s.stop_id = f.stop_id
                          AND s.parent_station IS NOT NULL AND s.parent_station <> ''
                        UNION ALL
                        SELECT c.feed_id, c.stop_id
                        FROM static_stops c
                        WHERE c.feed_id = f.feed_id AND c.parent_station = f.stop_id
                    ) n
                ),
                -- Station-driven gap fill: read the schedule rows AT the family stops through the
                -- (feed_id, stop_id) index, then keep only those whose trip is currently live. The
                -- previous orientation probed the static schedule once per hot trip, so the board
                -- cost grew with the whole hot table - seconds at a hundred thousand hot trips,
                -- past the datasource statement timeout at production sizes - while nearly every
                -- probe found nothing because most live trips never serve the selected station.
                -- Trip, route and stop lookups are correlated LATERALs rather than plain joins:
                -- the recursive family estimate is far too high, which otherwise makes the planner
                -- hash-scan every static partition instead of probing rows by primary key.
                station_schedule AS MATERIALIZED (
                    SELECT st.feed_id, st.stop_sequence, st.stop_id, st.trip_id,
                           st.arrival_time, st.arrival_time_overflow_days,
                           st.departure_time, st.departure_time_overflow_days,
                           t.route_id, r.route_short_name, r.agency_id, s.stop_name
                    FROM family f
                    CROSS JOIN LATERAL (
                        SELECT st.feed_id, st.stop_sequence, st.stop_id, st.trip_id,
                               st.arrival_time, st.arrival_time_overflow_days,
                               st.departure_time, st.departure_time_overflow_days
                        FROM static_stop_times st
                        WHERE st.feed_id = f.feed_id AND st.stop_id = f.stop_id
                    ) st
                    CROSS JOIN LATERAL (
                        SELECT t.route_id
                        FROM static_trips t
                        WHERE t.feed_id = st.feed_id AND t.trip_id = st.trip_id
                        LIMIT 1
                    ) t
                    LEFT JOIN LATERAL (
                        SELECT r.route_short_name, r.agency_id
                        FROM static_routes r
                        WHERE r.feed_id = st.feed_id AND r.route_id = t.route_id
                        LIMIT 1
                    ) r ON TRUE
                    LEFT JOIN LATERAL (
                        SELECT s.stop_name
                        FROM static_stops s
                        WHERE s.feed_id = st.feed_id AND s.stop_id = st.stop_id
                        LIMIT 1
                    ) s ON TRUE
                ),
                static_candidates AS (
                    SELECT x.trip_update_id, ss.feed_id, ss.stop_sequence, ss.stop_id, ss.trip_id,
                           ss.route_id, ss.route_short_name, ss.stop_name, ss.agency_id, x.start_date,
                           ss.arrival_time, COALESCE(ss.arrival_time_overflow_days, 0) AS arr_overflow,
                           ss.departure_time, COALESCE(ss.departure_time_overflow_days, 0) AS dep_overflow,
                           COALESCE(
                               (SELECT a.agency_timezone FROM static_agency a
                                 WHERE a.feed_id = ss.feed_id AND a.agency_id = COALESCE(ss.agency_id, '')),
                               (SELECT a.agency_timezone FROM static_agency a WHERE a.feed_id = ss.feed_id LIMIT 1),
                               'UTC') AS tz
                    FROM station_schedule ss
                    CROSS JOIN LATERAL (
                        SELECT k.trip_update_id, k.start_date
                        FROM rt_trip_live_key k
                        WHERE k.feed_id = ss.feed_id AND k.trip_id = ss.trip_id
                          AND NOT EXISTS (
                              SELECT 1 FROM rt_stop_time_updates_hot h2
                              WHERE h2.trip_update_id = k.trip_update_id
                                AND h2.stop_sequence = ss.stop_sequence
                                AND (h2.schedule_relationship = 'SKIPPED'::schedule_relationship_enum
                                     OR COALESCE(h2.departure_time, h2.arrival_time,
                                                 h2.effective_departure_time, h2.effective_arrival_time) IS NOT NULL))
                    ) x
                ),
                static_rows AS (
                    SELECT sc.*,
                           (sc.start_date + sc.departure_time + sc.dep_overflow * interval '1 day')
                               AT TIME ZONE sc.tz AS resolved_dep,
                           (sc.start_date + sc.arrival_time + sc.arr_overflow * interval '1 day')
                               AT TIME ZONE sc.tz AS resolved_arr
                    FROM static_candidates sc
                )
                SELECT h.trip_update_id, h.feed_id, h.stop_sequence, h.stop_id,
                       m.trip_id,
                       COALESCE(fallback_route.route_id, m.route_id) AS route_id,
                       COALESCE(r.route_short_name, fallback_route.route_short_name) AS route_short_name,
                       s.stop_name,
                       %1$s AS event_time,
                       h.scheduled_arrival_time, h.scheduled_departure_time,
                       COALESCE(h.effective_arrival_delay, h.arrival_delay) AS arrival_delay_seconds,
                       COALESCE(h.effective_departure_delay, h.departure_delay) AS departure_delay_seconds,
                       h.schedule_relationship::text AS schedule_relationship,
                       a.agency_name
                FROM rt_stop_time_updates_hot h
                JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
                LEFT JOIN static_routes r ON r.feed_id = h.feed_id AND r.route_id = m.route_id
                LEFT JOIN LATERAL (
                    SELECT t.route_id,
                           (SELECT sr.route_short_name
                            FROM static_routes sr
                            WHERE sr.feed_id = t.feed_id AND sr.route_id = t.route_id
                            LIMIT 1) AS route_short_name,
                           (SELECT sr.agency_id
                            FROM static_routes sr
                            WHERE sr.feed_id = t.feed_id AND sr.route_id = t.route_id
                            LIMIT 1) AS agency_id
                    FROM static_trips t
                    WHERE t.feed_id = h.feed_id AND t.trip_id = m.trip_id
                    LIMIT 1
                ) fallback_route ON m.route_id IS NULL
                LEFT JOIN static_stops s ON s.feed_id = h.feed_id AND s.stop_id = h.stop_id
                LEFT JOIN static_agency a
                       ON a.feed_id = h.feed_id
                      AND a.agency_id = COALESCE(r.agency_id, fallback_route.agency_id, '')
                WHERE (h.feed_id, h.stop_id) IN (SELECT feed_id, stop_id FROM family)
                  AND %1$s >= ? AND %1$s < ?
                  AND h.schedule_relationship <> 'SKIPPED'::schedule_relationship_enum
                UNION ALL
                SELECT sr.trip_update_id, sr.feed_id, sr.stop_sequence, sr.stop_id,
                       sr.trip_id, sr.route_id, sr.route_short_name, sr.stop_name,
                       %2$s AS event_time,
                       sr.resolved_arr AS scheduled_arrival_time,
                       sr.resolved_dep AS scheduled_departure_time,
                       NULL::integer AS arrival_delay_seconds,
                       NULL::integer AS departure_delay_seconds,
                       'SCHEDULED' AS schedule_relationship,
                       a.agency_name
                FROM static_rows sr
                LEFT JOIN static_agency a
                       ON a.feed_id = sr.feed_id AND a.agency_id = COALESCE(sr.agency_id, '')
                WHERE %2$s >= ? AND %2$s < ?
                ORDER BY event_time ASC, trip_update_id ASC, stop_sequence ASC
                LIMIT ?
            ) b
            -- The destination is the trip's last scheduled stop, resolved only for the rows the
            -- limit kept: one backward probe on the stop-times primary key per returned row
            -- rather than one per candidate. A trip without static stop times (an ADDED one)
            -- keeps its row with a null destination.
            LEFT JOIN LATERAL (
                SELECT s.stop_name
                FROM static_stop_times st
                JOIN static_stops s ON s.feed_id = st.feed_id AND s.stop_id = st.stop_id
                WHERE st.feed_id = b.feed_id AND st.trip_id = b.trip_id
                ORDER BY st.stop_sequence DESC
                LIMIT 1
            ) d ON TRUE
            ORDER BY b.event_time ASC, b.trip_update_id ASC, b.stop_sequence ASC
            """.formatted(liveEventTime, staticEventTime);
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(sql)) {
            statement.setString(1, stopUid);
            statement.setObject(2, OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
            statement.setObject(3, OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
            statement.setObject(4, OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
            statement.setObject(5, OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
            statement.setInt(6, Math.clamp(limit, 1, MAX_PAGE_SIZE));
            try (ResultSet rs = statement.executeQuery()) {
                List<StationBoardEntryDto> items = new ArrayList<>();
                while (rs.next()) {
                    items.add(new StationBoardEntryDto(
                            rs.getLong("trip_update_id"),
                            rs.getString("feed_id"),
                            rs.getString("trip_id"),
                            rs.getString("route_id"),
                            rs.getString("route_short_name"),
                            rs.getString("stop_id"),
                            rs.getString("stop_name"),
                            rs.getInt("stop_sequence"),
                            offsetDateTime(rs, "event_time"),
                            offsetDateTime(rs, arrivals ? "scheduled_arrival_time" : "scheduled_departure_time"),
                            nullableInt(rs, arrivals ? "arrival_delay_seconds" : "departure_delay_seconds"),
                            rs.getString("schedule_relationship"),
                            rs.getString("destination"),
                            rs.getString("agency_name")));
                }
                return items;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// Live stop time updates of one trip, with static stop names resolved.
    private List<StopTimeUpdateDto> liveStopTimes(long tripUpdateId) {
        // Each event's stored delay; a feed that publishes predictions only (PKP PLK, HSL) has
        // none of its own, so the sink stored the implied one.
        try {
            return dsl.select(
                            RT_STOP_TIME_UPDATES_HOT.TRIP_UPDATE_ID,
                            RT_STOP_TIME_UPDATES_HOT.STOP_SEQUENCE,
                            RT_STOP_TIME_UPDATES_HOT.STOP_ID,
                            RT_STOP_TIME_UPDATES_HOT.ARRIVAL_TIME,
                            DSL.coalesce(
                                            RT_STOP_TIME_UPDATES_HOT.EFFECTIVE_ARRIVAL_DELAY,
                                            RT_STOP_TIME_UPDATES_HOT.ARRIVAL_DELAY)
                                    .as("arrival_delay"),
                            RT_STOP_TIME_UPDATES_HOT.SCHEDULED_ARRIVAL_TIME,
                            RT_STOP_TIME_UPDATES_HOT.DEPARTURE_TIME,
                            DSL.coalesce(
                                            RT_STOP_TIME_UPDATES_HOT.EFFECTIVE_DEPARTURE_DELAY,
                                            RT_STOP_TIME_UPDATES_HOT.DEPARTURE_DELAY)
                                    .as("departure_delay"),
                            RT_STOP_TIME_UPDATES_HOT.SCHEDULED_DEPARTURE_TIME,
                            RT_STOP_TIME_UPDATES_HOT
                                    .SCHEDULE_RELATIONSHIP
                                    .cast(String.class)
                                    .as("schedule_relationship"),
                            RT_STOP_TIME_UPDATES_HOT.ASSIGNED_STOP_ID,
                            RT_STOP_TIME_UPDATES_HOT.LAST_SEEN_AT,
                            STATIC_STOPS.STOP_NAME,
                            STATIC_STOPS.STOP_LAT,
                            STATIC_STOPS.STOP_LON)
                    .from(RT_STOP_TIME_UPDATES_HOT)
                    .leftJoin(STATIC_STOPS)
                    .on(STATIC_STOPS
                            .FEED_ID
                            .eq(RT_STOP_TIME_UPDATES_HOT.FEED_ID)
                            .and(STATIC_STOPS.STOP_ID.eq(DSL.coalesce(
                                    RT_STOP_TIME_UPDATES_HOT.STOP_ID, RT_STOP_TIME_UPDATES_HOT.ASSIGNED_STOP_ID))))
                    .where(RT_STOP_TIME_UPDATES_HOT.TRIP_UPDATE_ID.eq(tripUpdateId))
                    .orderBy(RT_STOP_TIME_UPDATES_HOT.STOP_SEQUENCE.asc())
                    .fetch()
                    .map(r -> new StopTimeUpdateDto(
                            r.get(RT_STOP_TIME_UPDATES_HOT.TRIP_UPDATE_ID),
                            r.get(RT_STOP_TIME_UPDATES_HOT.STOP_SEQUENCE),
                            r.get(RT_STOP_TIME_UPDATES_HOT.STOP_ID),
                            utc(r, "arrival_time"),
                            r.get("arrival_delay", Integer.class),
                            utc(r, "scheduled_arrival_time"),
                            utc(r, "departure_time"),
                            r.get("departure_delay", Integer.class),
                            utc(r, "scheduled_departure_time"),
                            r.get("schedule_relationship", String.class),
                            r.get(RT_STOP_TIME_UPDATES_HOT.ASSIGNED_STOP_ID),
                            r.get(STATIC_STOPS.STOP_NAME),
                            r.get(STATIC_STOPS.STOP_LAT),
                            r.get(STATIC_STOPS.STOP_LON),
                            utc(r, "last_seen_at"),
                            true));
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// The trip's static schedule, with scheduled times turned into absolute instants.
    ///
    /// GTFS times are local to the agency's time zone and may exceed 24:00:00, so the service
    /// date, the overflow days and the agency time zone all participate in the conversion.
    private List<StopTimeUpdateDto> scheduledStops(long tripUpdateId) {
        var context = tripContext(tripUpdateId);
        if (context == null) {
            return List.of();
        }
        try {
            return dsl.select(
                            STATIC_STOP_TIMES.STOP_SEQUENCE,
                            STATIC_STOP_TIMES.STOP_ID,
                            STATIC_STOP_TIMES.ARRIVAL_TIME,
                            STATIC_STOP_TIMES.ARRIVAL_TIME_OVERFLOW_DAYS,
                            STATIC_STOP_TIMES.DEPARTURE_TIME,
                            STATIC_STOP_TIMES.DEPARTURE_TIME_OVERFLOW_DAYS,
                            STATIC_STOPS.STOP_NAME,
                            STATIC_STOPS.STOP_LAT,
                            STATIC_STOPS.STOP_LON)
                    .from(STATIC_STOP_TIMES)
                    .leftJoin(STATIC_STOPS)
                    .on(STATIC_STOPS
                            .FEED_ID
                            .eq(STATIC_STOP_TIMES.FEED_ID)
                            .and(STATIC_STOPS.STOP_ID.eq(STATIC_STOP_TIMES.STOP_ID)))
                    .where(STATIC_STOP_TIMES
                            .FEED_ID
                            .eq(feedEnum(context.feedId()))
                            .and(STATIC_STOP_TIMES.TRIP_ID.eq(context.tripId())))
                    .orderBy(STATIC_STOP_TIMES.STOP_SEQUENCE.asc())
                    .fetch()
                    .map(r -> {
                        Short arrOverflow = r.get(STATIC_STOP_TIMES.ARRIVAL_TIME_OVERFLOW_DAYS);
                        Short depOverflow = r.get(STATIC_STOP_TIMES.DEPARTURE_TIME_OVERFLOW_DAYS);
                        return new StopTimeUpdateDto(
                                tripUpdateId,
                                r.get(STATIC_STOP_TIMES.STOP_SEQUENCE),
                                r.get(STATIC_STOP_TIMES.STOP_ID),
                                null,
                                null,
                                scheduledAt(
                                        context.startDate(),
                                        r.get(STATIC_STOP_TIMES.ARRIVAL_TIME),
                                        arrOverflow == null ? null : arrOverflow.intValue(),
                                        context.zone()),
                                null,
                                null,
                                scheduledAt(
                                        context.startDate(),
                                        r.get(STATIC_STOP_TIMES.DEPARTURE_TIME),
                                        depOverflow == null ? null : depOverflow.intValue(),
                                        context.zone()),
                                "SCHEDULED",
                                null,
                                r.get(STATIC_STOPS.STOP_NAME),
                                r.get(STATIC_STOPS.STOP_LAT),
                                r.get(STATIC_STOPS.STOP_LON),
                                null,
                                false);
                    });
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// Resolves the trip's feed, static trip id, service date and agency time zone. Returns
    /// {@code null} when the trip has no matching static trip, in which case only live rows remain.
    private TripContext tripContext(long tripUpdateId) {
        // The agency time zone resolves through the trip's route agency, then any agency of the
        // feed, then UTC - the same fallback chain the schedule conversion relies on.
        var routeAgencyTz = DSL.field(dsl.select(STATIC_AGENCY.AGENCY_TIMEZONE)
                .from(STATIC_AGENCY)
                .where(STATIC_AGENCY
                        .FEED_ID
                        .eq(RT_TRIP_UPDATES_HOT.FEED_ID)
                        .and(STATIC_AGENCY.AGENCY_ID.eq(DSL.coalesce(STATIC_ROUTES.AGENCY_ID, "")))));
        var anyAgencyTz = DSL.field(dsl.select(STATIC_AGENCY.AGENCY_TIMEZONE)
                .from(STATIC_AGENCY)
                .where(STATIC_AGENCY.FEED_ID.eq(RT_TRIP_UPDATES_HOT.FEED_ID))
                .limit(1));
        try {
            var row = dsl.select(
                            RT_TRIP_UPDATES_HOT.FEED_ID.cast(String.class).as("feed_id"),
                            RT_TRIP_UPDATES_META.TRIP_ID,
                            RT_TRIP_UPDATES_META.START_DATE,
                            DSL.coalesce(routeAgencyTz, anyAgencyTz, DSL.val("UTC"))
                                    .as("time_zone"))
                    .from(RT_TRIP_UPDATES_HOT)
                    .leftJoin(RT_TRIP_UPDATES_META)
                    .on(RT_TRIP_UPDATES_META.ID.eq(RT_TRIP_UPDATES_HOT.TRIP_UPDATE_ID))
                    .leftJoin(STATIC_ROUTES)
                    .on(STATIC_ROUTES
                            .FEED_ID
                            .eq(RT_TRIP_UPDATES_HOT.FEED_ID)
                            .and(STATIC_ROUTES.ROUTE_ID.eq(RT_TRIP_UPDATES_META.ROUTE_ID)))
                    .where(RT_TRIP_UPDATES_HOT.TRIP_UPDATE_ID.eq(tripUpdateId))
                    .fetchOne();
            if (row == null) {
                return null;
            }
            var tripId = row.get(RT_TRIP_UPDATES_META.TRIP_ID);
            if (tripId == null || tripId.isBlank()) {
                return null;
            }
            return new TripContext(
                    row.get("feed_id", String.class),
                    tripId,
                    row.get(RT_TRIP_UPDATES_META.START_DATE),
                    zoneOf(row.get("time_zone", String.class)));
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    private static OffsetDateTime scheduledAt(
            LocalDate serviceDate, LocalTime time, Integer overflowDays, ZoneId zone) {
        if (serviceDate == null || time == null) {
            return null;
        }
        var days = overflowDays == null ? 0 : overflowDays;
        return serviceDate.plusDays(days).atTime(time).atZone(zone).toOffsetDateTime();
    }

    private static ZoneId zoneOf(String timeZone) {
        try {
            return timeZone == null || timeZone.isBlank() ? ZoneOffset.UTC : ZoneId.of(timeZone);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    /// Parses the retained validation samples of the latest run from the jsonb column the feed
    /// query aggregates; realtime rows and runs without validation read as an empty list.
    private static List<ValidationSampleDto> validationSamples(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            var samples = new ArrayList<ValidationSampleDto>();
            for (var node : JSON.readTree(json)) {
                samples.add(new ValidationSampleDto(
                        node.get("file").stringValue(),
                        node.get("line").asLong(),
                        node.get("field").stringValue(),
                        node.get("message").stringValue(),
                        node.path("type").stringValue(),
                        node.path("severity").stringValue()));
            }
            return samples;
        } catch (JacksonException e) {
            throw new IllegalStateException("could not parse validation samples", e);
        }
    }

    /// The text of a jsonb column as the driver returns it (a PGobject), or null.
    private static String jsonText(Record r, String column) {
        var value = r.get(column, Object.class);
        if (value instanceof org.postgresql.util.PGobject pg) {
            return pg.getValue();
        }
        return value == null ? null : value.toString();
    }

    private record TripContext(String feedId, String tripId, LocalDate startDate, ZoneId zone) {}

    private static void bind(PreparedStatement statement, List<Object> parameters) throws SQLException {
        for (var i = 0; i < parameters.size(); i++) {
            statement.setObject(i + 1, parameters.get(i));
        }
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

    private static void addLike(List<Object> parameters, String term) {
        parameters.add(likePattern(term));
    }

    /// The escaped %term% pattern of the ILIKE predicates; backslash is their ESCAPE character.
    static String likePattern(String term) {
        var escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static String sortColumn(Map<String, String> allowed, String requested, String fallback) {
        return requested == null ? fallback : allowed.getOrDefault(requested, fallback);
    }

    private static String direction(String requested) {
        return "desc".equalsIgnoreCase(requested) ? "DESC" : "ASC";
    }

    /// The jOOQ sort order for a request direction.
    private static SortOrder sortOrder(String requested) {
        return "desc".equalsIgnoreCase(requested) ? SortOrder.DESC : SortOrder.ASC;
    }

    /// The generated feed enum for a request feed id. Unknown literals keep the old
    /// CAST(? AS feed_id_enum) failure mode - a server error, not an empty page - because
    /// lookupLiteral returns null and .eq(null) would silently render IS NULL.
    private static FeedIdEnum feedEnum(String feedId) {
        var feed = FeedIdEnum.lookupLiteral(feedId);
        if (feed == null) {
            throw new IllegalStateException(
                    "Failed to query GTFS data", new IllegalArgumentException("unknown feed id: " + feedId));
        }
        return feed;
    }

    /// Pages a jOOQ DSL list query over {@code table}: clamps page/size, applies the conditions,
    /// sorts by the requested column with the tiebreak column, and runs the count. Sort columns
    /// resolve by name, so callers keep using the existing sort-key maps. With
    /// {@code filterFirst} the filtered select is wrapped in a derived table with OFFSET 0,
    /// which bars the planner from flattening it so a trigram-indexed filter is answered from
    /// the index and only the matches are sorted; without it the planner may walk the sort
    /// index and stop after the page.
    private <T> PageResponse<T> jooqPage(
            Table<?> table,
            SelectWhereStep<?> pageBase,
            List<Condition> conditions,
            String orderColumn,
            SortOrder sortOrder,
            String tiebreakColumn,
            boolean filterFirst,
            int page,
            int size,
            Function<Record, T> mapper) {
        var pageIndex = Math.clamp(page, 0, MAX_PAGE);
        var pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        try {
            List<T> items;
            if (filterFirst) {
                var filtered = pageBase.where(conditions).offset(0).asTable("_filtered");
                items = dsl.selectFrom(filtered)
                        .orderBy(
                                DSL.field(DSL.name("_filtered", orderColumn)).sort(sortOrder),
                                DSL.field(DSL.name("_filtered", tiebreakColumn)).asc())
                        .limit(pageSize)
                        .offset((long) pageIndex * pageSize)
                        .fetch()
                        .map(mapper::apply);
            } else {
                // Unqualified sort columns resolve against the single scanned table; unlike
                // Table.field they also work for plain-SQL tables, which know no fields.
                items = pageBase.where(conditions)
                        .orderBy(
                                DSL.field(DSL.name(orderColumn)).sort(sortOrder),
                                DSL.field(DSL.name(tiebreakColumn)).asc())
                        .limit(pageSize)
                        .offset((long) pageIndex * pageSize)
                        .fetch()
                        .map(mapper::apply);
            }
            Long total = dsl.selectCount().from(table).where(conditions).fetchOne(0, Long.class);
            var totalPages = (int) Math.min((total + pageSize - 1) / pageSize, (long) MAX_PAGE + 1);
            return new PageResponse<>(items, pageIndex, pageSize, total, totalPages);
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static OffsetDateTime offsetDateTime(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class);
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        var value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    /// An aggregated text array as a list; absent stays empty rather than null.
    /// The string array of a text[] column; null reads as an empty list. jOOQ may already have
    /// converted the driver's array, so every representation is accepted.
    private static List<String> stringList(Record r, String column) {
        var value = r.get(column, Object.class);
        if (value instanceof String[] strings) {
            return List.of(strings);
        }
        if (value instanceof Object[] objects) {
            return Arrays.stream(objects).map(String::valueOf).toList();
        }
        if (value instanceof java.sql.Array array) {
            try {
                return List.of((String[]) array.getArray());
            } catch (SQLException e) {
                throw new IllegalStateException("could not read array column " + column, e);
            }
        }
        return List.of();
    }

    /// A timestamptz column normalized to UTC, matching what the JDBC driver's
    /// getObject(OffsetDateTime.class) returned before the DSL conversion.
    private static OffsetDateTime utc(Record r, String column) {
        var value = r.get(column, OffsetDateTime.class);
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC);
    }
}
