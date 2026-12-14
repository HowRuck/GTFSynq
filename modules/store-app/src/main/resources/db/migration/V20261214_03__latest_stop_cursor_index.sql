-- Index the latest-stop cursor for the advancer's due-row scan.
--
-- The advancer selects rows where next_stop_time <= now() ORDER BY next_stop_time LIMIT n.
-- Finished trips carry infinity and never become due, so the partial predicate leaves them out
-- of the index entirely. Built concurrently with its sibling .conf because the table can hold
-- millions of live trips.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_rt_trip_latest_stop_next_stop_time
    ON rt_trip_latest_stop (next_stop_time)
    WHERE next_stop_time < 'infinity'::timestamptz;
