-- Index the hot stop time updates by stop for the station board.
--
-- The board of one merged stop cluster selects the predictions at its member
-- stops across feeds, so the lookup leads with (feed_id, stop_id) and filters
-- the event time per stop. Built concurrently with its sibling .conf because
-- the hot table takes live writes.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_rt_stop_time_updates_hot_stop
    ON rt_stop_time_updates_hot (feed_id, stop_id);
