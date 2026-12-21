-- Trigram index for the route-id filter's static-trip branch.
--
-- Entry point of the branch that resolves a live trip's effective route through its static trip
-- (static_trips.route_id); see V20261221_01 for the other branch and the reason the filter is
-- answered as disjoint UNION ALL branches instead of one COALESCE-joined query.
--
-- static_trips is partitioned by feed_id, and PostgreSQL cannot build an index CONCURRENTLY on a
-- partitioned parent, so this is a plain build: it runs inside Flyway's transaction and holds a
-- SHARE lock on the parent and each partition for the duration. That blocks static revision loads
-- (the only writers of these tables) but not realtime ingest, which writes the hot tables.
-- store-app disables idle_in_transaction_session_timeout and raises maintenance_work_mem for the
-- migration connection (docs/development.md, "Long index builds"). The index propagates to
-- partitions attached later (static revision swaps), so new feeds are covered automatically.
-- Rollback: DROP INDEX idx_static_trips_route_trgm (cascades to the per-partition indexes).
CREATE INDEX IF NOT EXISTS idx_static_trips_route_trgm
    ON static_trips USING gin (route_id gin_trgm_ops);
