-- Rebuild the derived latest-stop cursor for every live trip.
--
-- Mirrors INSERT_LATEST_STOPS_SQL in TripUpdateRepository: recomputes the reached stop against
-- now(), sets next_stop_time to the earliest future event time after it (or infinity), and inserts
-- rows for trips whose first stop is still in the future so their cursor can advance when it
-- comes due. Nothing is deleted here: existing rows are updated through the primary-key conflict,
-- and rows for trips that no longer have any stop-time update are left to the hot-table cascade.
--
-- One heavy INSERT statement in its own migration, per the migration rules.
INSERT INTO rt_trip_latest_stop (
    trip_update_id,
    feed_id,
    stop_sequence,
    stop_id,
    stop_time,
    delay_seconds,
    next_stop_time,
    updated_at
)
SELECT h.trip_update_id,
       h.feed_id,
       ls.stop_sequence,
       ls.stop_id,
       ls.stop_time,
       COALESCE(
           ls.stop_delay,
           (SELECT s.delay_seconds
            FROM rt_stop_time_updates_hot s
            WHERE s.trip_update_id = h.trip_update_id
              AND s.delay_seconds IS NOT NULL
              AND (COALESCE(
                       s.effective_arrival_time,
                       s.effective_departure_time,
                       s.arrival_time,
                       s.departure_time,
                       s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
                       s.scheduled_departure_time + make_interval(secs => s.departure_delay),
                       s.scheduled_arrival_time,
                       s.scheduled_departure_time) IS NULL
                   OR COALESCE(
                       s.effective_arrival_time,
                       s.effective_departure_time,
                       s.arrival_time,
                       s.departure_time,
                       s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
                       s.scheduled_departure_time + make_interval(secs => s.departure_delay),
                       s.scheduled_arrival_time,
                       s.scheduled_departure_time) <= now())
            ORDER BY s.stop_sequence DESC
            LIMIT 1)),
       COALESCE(nx.next_stop_time, 'infinity'::timestamptz),
       NOW()
FROM rt_trip_updates_hot h
LEFT JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
LEFT JOIN LATERAL (
    SELECT s.stop_sequence,
           COALESCE(s.assigned_stop_id, s.stop_id) AS stop_id,
           COALESCE(
               s.effective_arrival_time,
               s.effective_departure_time,
               s.arrival_time,
               s.departure_time,
               s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
               s.scheduled_departure_time + make_interval(secs => s.departure_delay),
               s.scheduled_arrival_time,
               s.scheduled_departure_time) AS stop_time,
           s.delay_seconds AS stop_delay
    FROM rt_stop_time_updates_hot s
    LEFT JOIN static_stop_times st
           ON st.feed_id = s.feed_id
          AND st.trip_id = m.trip_id
          AND st.stop_sequence = s.stop_sequence
    WHERE s.trip_update_id = h.trip_update_id
      AND (t.trip_id IS NULL OR st.stop_sequence IS NOT NULL)
      AND (COALESCE(
               s.effective_arrival_time,
               s.effective_departure_time,
               s.arrival_time,
               s.departure_time,
               s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
               s.scheduled_departure_time + make_interval(secs => s.departure_delay),
               s.scheduled_arrival_time,
               s.scheduled_departure_time) IS NULL
           OR COALESCE(
               s.effective_arrival_time,
               s.effective_departure_time,
               s.arrival_time,
               s.departure_time,
               s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
               s.scheduled_departure_time + make_interval(secs => s.departure_delay),
               s.scheduled_arrival_time,
               s.scheduled_departure_time) <= now())
    ORDER BY s.stop_sequence DESC
    LIMIT 1
) ls ON TRUE
LEFT JOIN LATERAL (
    SELECT min(COALESCE(
               s.effective_arrival_time,
               s.effective_departure_time,
               s.arrival_time,
               s.departure_time,
               s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
               s.scheduled_departure_time + make_interval(secs => s.departure_delay),
               s.scheduled_arrival_time,
               s.scheduled_departure_time)) AS next_stop_time
    FROM rt_stop_time_updates_hot s
    LEFT JOIN static_stop_times st
           ON st.feed_id = s.feed_id
          AND st.trip_id = m.trip_id
          AND st.stop_sequence = s.stop_sequence
    WHERE s.trip_update_id = h.trip_update_id
      AND (t.trip_id IS NULL OR st.stop_sequence IS NOT NULL)
      AND COALESCE(
              s.effective_arrival_time,
              s.effective_departure_time,
              s.arrival_time,
              s.departure_time,
              s.scheduled_arrival_time + make_interval(secs => s.arrival_delay),
              s.scheduled_departure_time + make_interval(secs => s.departure_delay),
              s.scheduled_arrival_time,
              s.scheduled_departure_time) > now()
      AND (ls.stop_sequence IS NULL OR s.stop_sequence > ls.stop_sequence)
) nx ON TRUE
WHERE ls.stop_sequence IS NOT NULL OR nx.next_stop_time IS NOT NULL
ON CONFLICT (trip_update_id) DO UPDATE SET
    feed_id = EXCLUDED.feed_id,
    stop_sequence = EXCLUDED.stop_sequence,
    stop_id = EXCLUDED.stop_id,
    stop_time = EXCLUDED.stop_time,
    delay_seconds = EXCLUDED.delay_seconds,
    next_stop_time = EXCLUDED.next_stop_time,
    updated_at = NOW();
