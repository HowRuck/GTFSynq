-- Rebuild the derived terminal-stop rows for every live trip.
--
-- Mirrors INSERT_TERMINAL_STOPS_SQL in TripUpdateRepository: the final static stop of each hot
-- trip's schedule and its planned-time offset. Without this backfill, trips already in the hot
-- tables at deploy time would keep no terminal row until their next update - and an ended trip
-- may never publish another one - so the map would draw them through the whole retention window.
--
-- One heavy INSERT statement in its own migration, per the migration rules. ON CONFLICT DO
-- UPDATE keeps the statement re-runnable.
INSERT INTO rt_trip_terminal_stop (
    trip_update_id,
    feed_id,
    last_stop_sequence,
    last_stop_offset,
    updated_at
)
SELECT h.trip_update_id,
       h.feed_id,
       term.last_stop_sequence,
       term.last_stop_offset,
       NOW()
FROM rt_trip_updates_hot h
JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
CROSS JOIN LATERAL (
    SELECT st.stop_sequence AS last_stop_sequence,
           COALESCE(st.arrival_time, st.departure_time)::interval
               + make_interval(days => COALESCE(
                     st.arrival_time_overflow_days,
                     st.departure_time_overflow_days,
                     0)) AS last_stop_offset
    FROM static_stop_times st
    WHERE st.feed_id = h.feed_id
      AND st.trip_id = m.trip_id
    ORDER BY st.stop_sequence DESC
    LIMIT 1
) term
ON CONFLICT (trip_update_id) DO UPDATE SET
    feed_id = EXCLUDED.feed_id,
    last_stop_sequence = EXCLUDED.last_stop_sequence,
    last_stop_offset = EXCLUDED.last_stop_offset,
    updated_at = NOW();
