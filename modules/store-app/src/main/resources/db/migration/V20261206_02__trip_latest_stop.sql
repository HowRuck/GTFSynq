-- One row per live trip: the stop it has most recently reached, with the event time and the delay
-- already resolved. The live map reads this instead of re-deriving the same row for every trip on
-- every refresh.
--
-- Why the table exists: the map marker query used to resolve "latest reached stop" with a lateral
-- subquery per hot trip. Against a hot table holding millions of trip updates that is millions of
-- correlated index probes into the partitioned static_stop_times, and the query measured ~20s at 3M
-- hot trips - past the 15s statement_timeout on the api-app datasource, where a timed-out refresh
-- is swallowed and the map silently freezes on its last good snapshot.
--
-- The rows are maintained by store-app as it upserts rt_stop_time_updates_hot (see
-- TripUpdateRepository), which is the only writer. Keeping the derivation at write time means the
-- expensive "latest reached stop" work is paid once per published update rather than once per map
-- refresh, forever.
--
-- stop_time and delay_seconds store what the reader would otherwise derive:
--   * stop_time is the reached stop's event time: published effective arrival, else the static plan
--     shifted by the delay, as STOP_EVENT_TIME did at read time;
--   * delay_seconds is the current delay: the reached stop's own delay when it has one, else the
--     highest stop sequence that reports a delay, matching the read-time COALESCE.
--
-- The cascade mirrors rt_stop_time_updates_hot: the retention job prunes rt_trip_updates_hot, and a
-- trip that is pruned must not leave a marker behind.
CREATE TABLE IF NOT EXISTS rt_trip_latest_stop (
    trip_update_id BIGINT NOT NULL,
    feed_id feed_id_enum NOT NULL,
    stop_sequence INT NOT NULL,
    stop_id TEXT,
    stop_time TIMESTAMPTZ,
    delay_seconds INT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (trip_update_id),
    CONSTRAINT fk_rt_trip_latest_stop_trip_update
        FOREIGN KEY (trip_update_id)
        REFERENCES rt_trip_updates_hot (trip_update_id)
        ON DELETE CASCADE
);

-- The marker query joins this to static_stops on (feed_id, stop_id); the primary key covers the
-- trip_update_id join, and this keeps the position lookup from falling back to a scan.
CREATE INDEX IF NOT EXISTS idx_rt_trip_latest_stop_feed_stop
    ON rt_trip_latest_stop (feed_id, stop_id);
