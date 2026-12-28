-- Backfill the current live-trip keys for hot rows already present at deploy time.
--
-- Mirrors UPSERT_LIVE_KEYS_SQL in TripUpdateRepository. Without this backfill, an existing live
-- trip would be absent from station-board gap filling until its next realtime update, and a trip
-- that never publishes again would stay absent throughout its retention window.
--
-- One heavy INSERT statement in its own migration, per the migration rules. It reads the hot and
-- descriptor tables and writes only the new derived table; it does not update or bloat the hot
-- rows. ON CONFLICT DO UPDATE keeps the statement re-runnable. Store-app applies migrations before
-- consuming new updates, so the backfill and subsequent index build run before new writes begin.
--
-- Rollback: DELETE FROM rt_trip_live_key; the mapping is derived and can be rebuilt.
INSERT INTO rt_trip_live_key (
    trip_update_id,
    feed_id,
    trip_id,
    start_date,
    updated_at
)
SELECT h.trip_update_id,
       m.feed_id,
       m.trip_id,
       m.start_date,
       NOW()
FROM rt_trip_updates_hot h
JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
ON CONFLICT (trip_update_id) DO UPDATE SET
    feed_id = EXCLUDED.feed_id,
    trip_id = EXCLUDED.trip_id,
    start_date = EXCLUDED.start_date,
    updated_at = NOW();
