-- Index the hot stop time updates by stop for the station board.
--
-- The board of one merged stop cluster selects the predictions at its member
-- stops across feeds, so the lookup leads with (feed_id, stop_id) and filters
-- the event time per stop.
--
-- Built as a plain transactional index, not CONCURRENTLY: Flyway holds its
-- migration lock through a transaction-level advisory lock whose snapshot
-- spans the whole migration run, and a concurrent build started after that
-- snapshot waits for the lock connection, which waits for the run — the
-- startup stalls. The tradeoff is a write pause on this table for the build;
-- the hot table holds only recent rows, so the build stays bounded.
CREATE INDEX IF NOT EXISTS idx_rt_stop_time_updates_hot_stop
    ON rt_stop_time_updates_hot (feed_id, stop_id);
