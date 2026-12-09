-- Drop history chunks once they are 30 days old.
--
-- This applies to rt_stop_time_updates_ht only, the append-only hypertable that grows with every
-- published stop-time update. The current-state tables (rt_trip_updates_hot,
-- rt_stop_time_updates_hot, rt_trip_latest_stop) are deliberately left alone: they are pruned by
-- the application's scheduled job after gtfsynq.retention.hours (1h) and a database-side policy on
-- them would be a second, conflicting retention rule.
--
-- Granularity is the chunk, not the row: with the 1-day chunk_time_interval set in
-- V20260426_01__init_schema.sql, a chunk is dropped only once all of its rows are past 30 days, so
-- the oldest row a reader can still see is between 30 and 31 days old. Chunks are compressed after
-- one day (V20260429_01__add_compression.sql); a compressed chunk is dropped as a catalog
-- operation without being decompressed first, so the daily job stays cheap.
--
-- Nothing reads this table today: store-app only appends to it, and no API query or continuous
-- aggregate refers to it, so dropping old chunks changes no query's result. History kept for later
-- analytics is therefore capped at 30 days from this migration onward.
--
-- Lock level: the call only inserts a row into the TimescaleDB job catalog, so it takes no lock on
-- the hypertable and returns immediately; it is safe inside Flyway's transaction. No backfill.
-- Rollback: SELECT remove_retention_policy('rt_stop_time_updates_ht'); - chunks already dropped are
-- not restored, so a rollback only stops further dropping.
--
-- if_not_exists keeps the call repeatable against a copied database: adding a second policy for the
-- same hypertable would raise instead, and an existing 30-day policy needs no reset.
SELECT add_retention_policy(
    'rt_stop_time_updates_ht',
    INTERVAL '30 days',
    if_not_exists => TRUE
);
