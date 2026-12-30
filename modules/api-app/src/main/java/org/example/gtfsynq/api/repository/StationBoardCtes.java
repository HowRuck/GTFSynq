package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.jooq.tables.StaticRoutes.STATIC_ROUTES;
import static org.example.gtfsynq.jooq.tables.StaticStopAliases.STATIC_STOP_ALIASES;
import static org.example.gtfsynq.jooq.tables.StaticStopTimes.STATIC_STOP_TIMES;
import static org.example.gtfsynq.jooq.tables.StaticStops.STATIC_STOPS;
import static org.example.gtfsynq.jooq.tables.StaticTrips.STATIC_TRIPS;

import java.time.LocalTime;
import org.example.gtfsynq.jooq.enums.FeedIdEnum;
import org.jooq.DSLContext;
import org.jooq.DataType;
import org.jooq.Field;
import org.jooq.impl.DSL;

/// Builds the WITH clause of the station board query through jOOQ's CTE API: the recursive
/// stop family (withRecursive) and the materialized station schedule (asMaterialized). The
/// rest of the statement stays plain SQL in GtfsQueryRepository.stationBoard - the
/// AT TIME ZONE expressions, the COALESCE event-time branches, the enum casts and the
/// row-value IN have no clean DSL form.
///
/// Verified before replacing the hand-written CTEs: EXPLAIN (COSTS OFF) identical on all
/// 1521 plan lines and result rows identical, hand-written vs DSL-rendered CTEs spliced
/// into the same statement.
///
/// Gotchas for future edits, both bind-related:
/// - String literals bind by default: ne("") renders <> ? and shifts every subsequent
///   bind. Literals must go through DSL.inline.
/// - limit(n) binds as well; limit(DSL.inline(n)) keeps it a constant (it renders as
///   FETCH NEXT, which PostgreSQL accepts and plans identically to LIMIT).
final class StationBoardCtes {

    private StationBoardCtes() {}

    private static <T> Field<T> col(String table, String column, DataType<T> type) {
        return DSL.field(DSL.name(table, column), type);
    }

    /// Renders the two CTEs and returns the WITH clause text with the stop uid as its
    /// single bind (?), ready to splice into the station board statement ahead of the
    /// remaining plain-SQL CTEs.
    static String withClause(DSLContext dsl, String stopUid) {
        // The recursive stop family: the aliased stop plus its parent station and every
        // sibling platform, walked until no new stop appears. UNION (not UNION ALL) dedups
        // so the walk terminates.
        var a = STATIC_STOP_ALIASES.as("a");
        var anchor = dsl.select(a.FEED_ID, a.STOP_ID).from(a).where(a.STOP_UID.eq(stopUid));

        var f = DSL.table(DSL.name("family")).as("f");
        Field<FeedIdEnum> fFeedId = col("f", "feed_id", STATIC_STOPS.FEED_ID.getDataType());
        Field<String> fStopId = col("f", "stop_id", STATIC_STOPS.STOP_ID.getDataType());

        var s = STATIC_STOPS.as("s");
        var c = STATIC_STOPS.as("c");
        var parents = dsl.select(s.FEED_ID, s.PARENT_STATION.as("stop_id"))
                .from(s)
                .where(s.FEED_ID
                        .eq(fFeedId)
                        .and(s.STOP_ID.eq(fStopId))
                        .and(s.PARENT_STATION.isNotNull())
                        .and(s.PARENT_STATION.ne(DSL.inline(""))));
        var children = dsl.select(c.FEED_ID, c.STOP_ID)
                .from(c)
                .where(c.FEED_ID.eq(fFeedId).and(c.PARENT_STATION.eq(fStopId)));
        var n = DSL.lateral(parents.unionAll(children)).as("n");
        Field<FeedIdEnum> nFeedId = col("n", "feed_id", STATIC_STOPS.FEED_ID.getDataType());
        Field<String> nStopId = col("n", "stop_id", STATIC_STOPS.STOP_ID.getDataType());
        var recursive = dsl.select(nFeedId, nStopId).from(f).crossJoin(n);

        // Station-driven gap fill: read the schedule rows AT the family stops through the
        // (feed_id, stop_id) index, then keep only those whose trip is currently live. The
        // previous orientation probed the static schedule once per hot trip, so the board
        // cost grew with the whole hot table - seconds at a hundred thousand hot trips,
        // past the datasource statement timeout at production sizes - while nearly every
        // probe found nothing because most live trips never serve the selected station.
        // Trip, route and stop lookups are correlated LATERALs rather than plain joins:
        // the recursive family estimate is far too high, which otherwise makes the planner
        // hash-scan every static partition instead of probing rows by primary key.
        var f2 = DSL.table(DSL.name("family")).as("f");
        Field<FeedIdEnum> f2FeedId = col("f", "feed_id", STATIC_STOPS.FEED_ID.getDataType());
        Field<String> f2StopId = col("f", "stop_id", STATIC_STOPS.STOP_ID.getDataType());

        var st = STATIC_STOP_TIMES.as("st");
        var stLat = DSL.lateral(dsl.select(
                                st.FEED_ID,
                                st.STOP_SEQUENCE,
                                st.STOP_ID,
                                st.TRIP_ID,
                                st.ARRIVAL_TIME,
                                st.ARRIVAL_TIME_OVERFLOW_DAYS,
                                st.DEPARTURE_TIME,
                                st.DEPARTURE_TIME_OVERFLOW_DAYS)
                        .from(st)
                        .where(st.FEED_ID.eq(f2FeedId).and(st.STOP_ID.eq(f2StopId))))
                .as("st");
        Field<FeedIdEnum> stFeedId = col("st", "feed_id", STATIC_STOP_TIMES.FEED_ID.getDataType());
        Field<Integer> stStopSeq = col("st", "stop_sequence", STATIC_STOP_TIMES.STOP_SEQUENCE.getDataType());
        Field<String> stStopId = col("st", "stop_id", STATIC_STOP_TIMES.STOP_ID.getDataType());
        Field<String> stTripId = col("st", "trip_id", STATIC_STOP_TIMES.TRIP_ID.getDataType());
        Field<LocalTime> stArr = col("st", "arrival_time", STATIC_STOP_TIMES.ARRIVAL_TIME.getDataType());
        Field<Short> stArrOv =
                col("st", "arrival_time_overflow_days", STATIC_STOP_TIMES.ARRIVAL_TIME_OVERFLOW_DAYS.getDataType());
        Field<LocalTime> stDep = col("st", "departure_time", STATIC_STOP_TIMES.DEPARTURE_TIME.getDataType());
        Field<Short> stDepOv =
                col("st", "departure_time_overflow_days", STATIC_STOP_TIMES.DEPARTURE_TIME_OVERFLOW_DAYS.getDataType());

        var t = STATIC_TRIPS.as("t");
        var tLat = DSL.lateral(dsl.select(t.ROUTE_ID)
                        .from(t)
                        .where(t.FEED_ID.eq(stFeedId).and(t.TRIP_ID.eq(stTripId)))
                        .limit(DSL.inline(1)))
                .as("t");
        Field<String> tRouteId = col("t", "route_id", STATIC_TRIPS.ROUTE_ID.getDataType());

        var r = STATIC_ROUTES.as("r");
        var rLat = DSL.lateral(dsl.select(r.ROUTE_SHORT_NAME, r.AGENCY_ID)
                        .from(r)
                        .where(r.FEED_ID.eq(stFeedId).and(r.ROUTE_ID.eq(tRouteId)))
                        .limit(DSL.inline(1)))
                .as("r");
        Field<String> rShortName = col("r", "route_short_name", STATIC_ROUTES.ROUTE_SHORT_NAME.getDataType());
        Field<String> rAgencyId = col("r", "agency_id", STATIC_ROUTES.AGENCY_ID.getDataType());

        var s2 = STATIC_STOPS.as("s");
        var sLat = DSL.lateral(dsl.select(s2.STOP_NAME)
                        .from(s2)
                        .where(s2.FEED_ID.eq(stFeedId).and(s2.STOP_ID.eq(stStopId)))
                        .limit(DSL.inline(1)))
                .as("s");
        Field<String> sStopName = col("s", "stop_name", STATIC_STOPS.STOP_NAME.getDataType());

        var stationSchedule = dsl.select(
                        stFeedId,
                        stStopSeq,
                        stStopId,
                        stTripId,
                        stArr,
                        stArrOv,
                        stDep,
                        stDepOv,
                        tRouteId,
                        rShortName,
                        rAgencyId,
                        sStopName)
                .from(f2)
                .crossJoin(stLat)
                .crossJoin(tLat)
                .leftJoin(rLat)
                .on(DSL.trueCondition())
                .leftJoin(sLat)
                .on(DSL.trueCondition());

        var rendered = dsl.render(dsl.withRecursive("family", "feed_id", "stop_id")
                .as(anchor.union(recursive))
                .with("station_schedule")
                .asMaterialized(stationSchedule)
                .select(DSL.inline(1)));
        var cut = rendered.lastIndexOf(" select ");
        if (cut < 0) {
            throw new IllegalStateException("unexpected CTE render: " + rendered);
        }
        return rendered.substring(0, cut).strip();
    }
}
