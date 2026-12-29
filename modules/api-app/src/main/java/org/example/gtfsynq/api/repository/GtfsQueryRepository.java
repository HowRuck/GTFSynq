package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.api.repository.QuerySupport.*;
import static org.example.gtfsynq.jooq.tables.RtStopTimeUpdatesHot.RT_STOP_TIME_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesHot.RT_TRIP_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesMeta.RT_TRIP_UPDATES_META;
import static org.example.gtfsynq.jooq.tables.StaticAgency.STATIC_AGENCY;
import static org.example.gtfsynq.jooq.tables.StaticRoutes.STATIC_ROUTES;
import static org.example.gtfsynq.jooq.tables.StaticStopTimes.STATIC_STOP_TIMES;
import static org.example.gtfsynq.jooq.tables.StaticStops.STATIC_STOPS;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.example.gtfsynq.api.dto.PageResponse;
import org.example.gtfsynq.api.dto.StationBoardEntryDto;
import org.example.gtfsynq.api.dto.StopTimeUpdateDto;
import org.example.gtfsynq.api.dto.TripUpdateDto;
import org.example.gtfsynq.api.observability.Timed;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

/// Read-only SQL access used by the UI.
///
/// The queries are intentionally hand-written instead of mapped through Hibernate ORM: the
/// existing schema mixes TimescaleDB hypertables, composite primary keys and PostgreSQL enums, and
/// the UI only needs to list and filter rows.
@ApplicationScoped
@Timed
public class GtfsQueryRepository {

    private static final Map<String, String> LIVE_SORTS = Map.of(
            "lastSeenAt", "h.last_seen_at",
            "feedTs", "h.feed_ts",
            "tripId", "m.trip_id",
            "routeId", "m.route_id");

    /// The descriptor search predicate, shared by the plain and the filtered live queries; the
    /// trigram index on rt_trip_updates_meta mirrors this expression exactly.
    private static final String SEARCH_CONDITION =
            "(coalesce(m.entity_id, '') || ' ' || coalesce(m.trip_id, '') || ' ' || coalesce(m.route_id, ''))"
                    + " ILIKE ? ESCAPE '\\'";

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

    /// The sources of a filtered live page: the hot row, its descriptor and its write-time route
    /// resolution. Lean on purpose - the page query selects only trip_update_id, so the static
    /// joins and the latest-stop lateral of {@link #LIVE_TRIP_UPDATE_FROM} would only tax the rows
    /// the sort walks past; the full projection runs afterwards for the ids of the page alone.
    /// The descriptor join is inner for the same reason as in {@link #LIVE_TRIP_UPDATE_FROM}: the
    /// store writes descriptor and hot row in one transaction.
    private static final String LIVE_FILTERED_FROM = """
        FROM rt_trip_updates_hot h
        JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
        JOIN rt_trip_route_resolution res ON res.trip_update_id = h.trip_update_id
        """;

    private static final String LIVE_FILTERED_COUNT = "SELECT count(*) " + LIVE_FILTERED_FROM;

    private final DataSource dataSource;

    /// jOOQ context over the same pooled datasource; the DSL pilot queries run through it.
    private final DSLContext dsl;

    @Inject
    public GtfsQueryRepository(DataSource dataSource) {
        this.dataSource = dataSource;
        this.dsl = DSL.using(dataSource, SQLDialect.POSTGRES);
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
            // Agency, route and route-type filters read the trip's effective route, route type and
            // agency from rt_trip_route_resolution, which store-app maintains at write time (see
            // the migration for the reasoning). Read time used to resolve the same values through
            // COALESCE(t.route_id, m.route_id) and COALESCE(r.agency_id, '') joins no index could
            // serve, answered by eight hand-written branch queries plus a drive/walk form choice
            // and a count cache; a dense filter could not even be counted inside the statement
            // timeout. The resolution makes every filter a plain predicate on an indexed column,
            // so one query answers every combination.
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
            if (hasText(agency)) {
                conditions.add("res.agency_name = ?");
                parameters.add(agency);
            }
            if (hasText(route)) {
                conditions.add("res.effective_route_id ILIKE ? ESCAPE '\\'");
                addLike(parameters, route);
            }
            if (routeType != null) {
                conditions.add("res.route_type = ?");
                parameters.add(routeType);
            }
            var order = sortColumn(LIVE_SORTS, sort, "h.last_seen_at") + " " + direction(direction)
                    + ", h.trip_update_id DESC";
            return livePage(
                    LIVE_FILTERED_COUNT, LIVE_FILTERED_FROM, conditions, parameters, order, page, size, includeTotal);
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
        return livePage(count, LIVE_TRIP_UPDATE_FROM, conditions, parameters, order, page, size, includeTotal);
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
            String from,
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

            var ids = livePageIds(connection, from, where, parameters, order, pageIndex, pageSize);
            var items = liveRows(connection, ids);
            var totalPages = includeTotal ? (int) Math.min((total + pageSize - 1) / pageSize, (long) MAX_PAGE + 1) : -1;
            return new PageResponse<>(items, pageIndex, pageSize, total, totalPages);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// The ids of one page of live trips, ordered like the full projection would be.
    private List<Long> livePageIds(
            Connection connection,
            String from,
            String where,
            List<Object> parameters,
            String order,
            int pageIndex,
            int pageSize)
            throws SQLException {
        var sql = "SELECT h.trip_update_id " + from + where + " ORDER BY " + order + " LIMIT ? OFFSET ?";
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

    private record TripContext(String feedId, String tripId, LocalDate startDate, ZoneId zone) {}
}
