-- Trigram index for the route-id filter's published-route branch.
--
-- The console's live table filters by route id substring. A live trip's effective route is its
-- static trip's route id when the trip is known to the static schedule, else the route id the
-- feed published (rt_trip_updates_meta.route_id). GtfsQueryRepository answers the filter with one
-- index-driven branch per case (UNION ALL); this index is the entry point of the published-route
-- branch, which also anti-joins static_trips to keep the two branches disjoint.
--
-- Built concurrently with its sibling .conf because the meta table holds one row per live trip
-- (millions) and the store app writes to it continuously; a plain build would hold a lock that
-- blocks ingest for the whole build. A failed concurrent build leaves an INVALID index that must
-- be dropped and rebuilt (see docs/development.md, "Long index builds").
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_rt_trip_updates_meta_route_trgm
    ON rt_trip_updates_meta USING gin (route_id gin_trgm_ops);
