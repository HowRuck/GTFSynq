-- One row per live trip: the final stop of its static schedule and that stop's planned-time
-- offset, materialized by store-app as it writes the hot tables (see TripUpdateRepository). The
-- live map reads this instead of resolving the terminal stop with a lateral subquery per hot trip
-- on every refresh.
--
-- Why the table exists: the same story as rt_trip_latest_stop (V20261206_02). The marker query
-- resolved "the trip's final static stop" with a lateral probe into the partitioned
-- static_stop_times for every hot row, so a map refresh paid millions of correlated probes at
-- production hot-table sizes and measured past the api-app datasource's 15s statement_timeout -
-- where a timed-out refresh is swallowed and the map silently keeps its last good snapshot. The
-- terminal stop is a property of the static schedule, so the probe is paid once per published
-- update at write time instead of once per refresh, forever.
--
-- last_stop_offset is the terminal stop's event time as an interval since midnight of the
-- service day: COALESCE(arrival_time, departure_time) plus its overflow days, the same
-- expression the read-time lateral computed. The reader adds it to the trip's start_date and
-- resolves the agency timezone, which keeps the timezone join in the read where the agency row
-- already is. The offset is NULL when the terminal stop publishes no time at all; the row is
-- still inserted because last_stop_sequence alone already tells a finished trip from a running
-- one.
--
-- No index beyond the primary key: the marker query joins on trip_update_id, and the by-feed
-- delete that a static revision swap triggers is rare enough to scan.
--
-- The cascade mirrors rt_trip_latest_stop: the retention job prunes rt_trip_updates_hot, and a
-- trip that is pruned must not leave a terminal row behind.
CREATE TABLE IF NOT EXISTS rt_trip_terminal_stop (
    trip_update_id BIGINT NOT NULL,
    feed_id feed_id_enum NOT NULL,
    last_stop_sequence INT NOT NULL,
    last_stop_offset INTERVAL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (trip_update_id),
    CONSTRAINT fk_rt_trip_terminal_stop_trip_update
        FOREIGN KEY (trip_update_id)
        REFERENCES rt_trip_updates_hot (trip_update_id)
        ON DELETE CASCADE
);
