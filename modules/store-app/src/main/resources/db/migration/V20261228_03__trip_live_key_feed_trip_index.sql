-- Serves the station board's correlated (feed_id, trip_id) probes into the current live keys.
-- The backfill runs first so this build does not slow the bulk insert. The current mapping holds
-- roughly 200k rows at production scale, below the few-million-row threshold for a concurrent
-- build; store-app also applies migrations before consuming new writes.
--
-- Lock level: a plain CREATE INDEX allows reads and blocks writes for this short build.
-- Rollback: DROP INDEX idx_rt_trip_live_key_feed_trip.
CREATE INDEX IF NOT EXISTS idx_rt_trip_live_key_feed_trip
    ON rt_trip_live_key (feed_id, trip_id);
