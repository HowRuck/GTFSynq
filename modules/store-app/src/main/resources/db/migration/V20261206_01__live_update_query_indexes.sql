-- Indexes for the live trip table at millions of live updates.
--
-- The console filters the live set by feed, agency, route and route type and searches entity,
-- trip and route ids. Each of those filters used to be answered by scanning the whole hot table
-- and joining it to the static schedule, so one filter change cost seconds once the hot table held
-- a few million trips. These indexes let the planner start from the selective side instead.
--
-- The search index mirrors the expression in GtfsQueryRepository exactly (coalesce + single
-- spaces, entity then trip then route); a trigram index only serves the query whose expression it
-- was built from. It is written on every new descriptor, but a redelivered trip leaves trip, route
-- and entity ids unchanged, so the upsert stays a HOT update and does not touch this index.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX IF NOT EXISTS idx_rt_trip_updates_meta_search_trgm ON rt_trip_updates_meta USING gin (
    (coalesce(entity_id, '') || ' ' || coalesce(trip_id, '') || ' ' || coalesce(route_id, '')) gin_trgm_ops
);

-- Joining the live set to static_trips (route, agency and route-type filters) needs the reverse
-- direction of the existing (id) key: from the static trip to its live descriptor. The feed is
-- part of the key because the static tables are partitioned by it.
CREATE INDEX IF NOT EXISTS idx_rt_trip_updates_meta_feed_trip
    ON rt_trip_updates_meta (feed_id, trip_id);

-- Sorting the live table by trip or route is served from these two, so paging a sorted view no
-- longer sorts every live row. trip_update_id is the tie-break of the page query's ORDER BY, which
-- an index on (trip_id) or (route_id) alone cannot supply; the incremental sort above the index
-- scan then only reorders the duplicate keys.
CREATE INDEX IF NOT EXISTS idx_rt_trip_updates_meta_trip
    ON rt_trip_updates_meta (trip_id);

CREATE INDEX IF NOT EXISTS idx_rt_trip_updates_meta_route
    ON rt_trip_updates_meta (route_id);
