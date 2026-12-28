-- One row per current hot trip, carrying the descriptor key the station board needs.
--
-- The board used to probe rt_trip_updates_meta once per static stop-time row. At production
-- sizes that searched a roughly 56M-row descriptor history and checked about 70,000 historical
-- descriptors to find roughly 700 current ones, taking 13.46s before the rest of the board.
-- This derived table holds only current hot trips, so the same lookup reads a small, indexed
-- current-state mapping instead. feed_id, trip_id and start_date come from the descriptor,
-- preserving the read query's original join semantics; the latter two stay nullable like it.
--
-- Store-app maintains the rows in the same transaction as the descriptor and hot-parent writes.
-- The cascade mirrors rt_trip_latest_stop and rt_trip_terminal_stop: retention prunes the hot
-- parent and the mapping disappears with it, so no separate cleanup job is needed.
--
-- Lock level: creating the new table takes a brief AccessExclusiveLock on that table only.
-- Rollback: DROP TABLE rt_trip_live_key; the rows are derived and can be rebuilt.
CREATE TABLE IF NOT EXISTS rt_trip_live_key (
    trip_update_id BIGINT NOT NULL,
    feed_id feed_id_enum NOT NULL,
    trip_id TEXT,
    start_date DATE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (trip_update_id),
    CONSTRAINT fk_rt_trip_live_key_trip_update
        FOREIGN KEY (trip_update_id)
        REFERENCES rt_trip_updates_hot (trip_update_id)
        ON DELETE CASCADE
);
