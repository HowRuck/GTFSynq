package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.api.repository.QuerySupport.*;
import static org.example.gtfsynq.jooq.tables.StaticAgency.STATIC_AGENCY;
import static org.example.gtfsynq.jooq.tables.StaticRoutes.STATIC_ROUTES;
import static org.example.gtfsynq.jooq.tables.StaticStopAliases.STATIC_STOP_ALIASES;
import static org.example.gtfsynq.jooq.tables.StaticStops.STATIC_STOPS;
import static org.example.gtfsynq.jooq.tables.StaticTrips.STATIC_TRIPS;
import static org.example.gtfsynq.jooq.tables.StopClusters.STOP_CLUSTERS;
import static org.example.gtfsynq.jooq.tables.StopStationFeeds.STOP_STATION_FEEDS;
import static org.example.gtfsynq.jooq.tables.StopStations.STOP_STATIONS;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.RouteDto;
import org.example.gtfsynq.api.dto.StaticFeedDto;
import org.example.gtfsynq.api.dto.StopClusterDto;
import org.example.gtfsynq.api.dto.StopDto;
import org.example.gtfsynq.api.dto.TripDto;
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

/// The static schedule reads: the feed list, routes, stops, trips, and the merged stop
/// cluster/station views, all paged list queries over the static tables and the read models
/// the store-app maintains. The shared paging helper lives here because only these list
/// endpoints use it.
@ApplicationScoped
@Timed
public class StaticQueryRepository {

    private final DSLContext dsl;

    @Inject
    public StaticQueryRepository(
            DataSource dataSource,
            @ConfigProperty(name = "gtfsynq.api.query-timeout", defaultValue = "30s") Duration queryTimeout) {
        this.dsl = DSL.using(dataSource, SQLDialect.POSTGRES, settings(queryTimeout));
    }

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
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            conditions.add(STATIC_AGENCY.FEED_ID.eq(feedEnum(feedId)));
        }
        try {
            return dsl.selectDistinct(STATIC_AGENCY.AGENCY_NAME)
                    .from(STATIC_AGENCY)
                    .where(conditions)
                    .orderBy(STATIC_AGENCY.AGENCY_NAME)
                    .fetch(STATIC_AGENCY.AGENCY_NAME);
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to list agencies", e);
        }
    }

    public PageResponse<RouteDto> routes(
            String feedId, String search, Integer routeType, int page, int size, String sort, String direction) {
        var conditions = new ArrayList<Condition>();
        if (hasText(feedId)) {
            conditions.add(STATIC_ROUTES.FEED_ID.eq(feedEnum(feedId)));
        }
        var searchTerm = normalizedSearch(search);
        if (searchTerm != null) {
            // The concat renders with inlined literals so the parse tree keeps matching the
            // trigram expression index (EXPLAIN-verified: identical plans old vs new).
            conditions.add(DSL.concat(
                            STATIC_ROUTES.ROUTE_ID,
                            DSL.inline(" "),
                            DSL.coalesce(STATIC_ROUTES.ROUTE_SHORT_NAME, DSL.inline("")),
                            DSL.inline(" "),
                            DSL.coalesce(STATIC_ROUTES.ROUTE_LONG_NAME, DSL.inline("")))
                    .likeIgnoreCase(likePattern(searchTerm), '\\'));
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
            // The concat renders with inlined literals so the parse tree keeps matching the
            // trigram expression index (EXPLAIN-verified: identical plans old vs new).
            conditions.add(DSL.concat(STATIC_STOPS.STOP_ID, DSL.inline(" "), STATIC_STOPS.STOP_NAME)
                    .likeIgnoreCase(likePattern(searchTerm), '\\'));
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
            // Built from the scanned table's fields (clusters or stations) with inlined literals, so
            // the parse tree keeps matching that table's trigram expression index
            // (EXPLAIN-verified: identical plans old vs new).
            conditions.add(DSL.concat(
                            table.field(DSL.name("stop_uid"), String.class),
                            DSL.inline(" "),
                            table.field(DSL.name("stop_name"), String.class),
                            DSL.inline(" "),
                            table.field(DSL.name("canonical_stop_id"), String.class))
                    .likeIgnoreCase(likePattern(searchTerm), '\\'));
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
            // The concat renders with inlined literals so the parse tree keeps matching the
            // trigram expression index (EXPLAIN-verified: identical plans old vs new).
            conditions.add(DSL.concat(
                            STATIC_TRIPS.TRIP_ID,
                            DSL.inline(" "),
                            STATIC_TRIPS.ROUTE_ID,
                            DSL.inline(" "),
                            STATIC_TRIPS.SERVICE_ID)
                    .likeIgnoreCase(likePattern(searchTerm), '\\'));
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
}
