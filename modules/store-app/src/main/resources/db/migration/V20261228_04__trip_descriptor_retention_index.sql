-- Bounded descriptor retention selects expired rows in (feed_ts, id) order. The production table
-- holds tens of millions of rows, so build this covering index concurrently while writes continue.
-- A failed concurrent build leaves an INVALID index: drop it with DROP INDEX CONCURRENTLY, resolve
-- the build failure, and retry the migration after the failed Flyway entry has been addressed.
-- The assertion prevents IF NOT EXISTS from accepting such a leftover invalid index as success.
-- No backfill or data deletion belongs to this migration; cleanup runs in bounded app batches.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_rt_trip_updates_meta_feed_ts_id
    ON rt_trip_updates_meta (feed_ts, id);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_index i
        JOIN pg_class c ON c.oid = i.indexrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public'
          AND c.relname = 'idx_rt_trip_updates_meta_feed_ts_id'
          AND i.indisvalid
          AND i.indisready
    ) THEN
        RAISE EXCEPTION 'idx_rt_trip_updates_meta_feed_ts_id is missing, invalid, or not ready';
    END IF;
END;
$$;
