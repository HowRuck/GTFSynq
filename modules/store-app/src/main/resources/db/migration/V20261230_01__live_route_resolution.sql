-- One row per live trip: the trip's effective route, route type and agency resolved against the
-- static schedule, materialized at write time. The live trip list filters by agency, route id and
-- route type; resolved at read time those filters join the hot rows to the static schedule through
-- COALESCE(t.route_id, m.route_id) and COALESCE(r.agency_id, ''), expressions no index can serve,
-- so every filter change walked the whole hot table and probed the static partitions per row. The
-- api-app answered with eight hand-written branch queries whose cost followed the match count;
-- against a dense filter (routeType=2) even the count exceeded the 15s statement_timeout.
--
-- The resolution is a pure function of the descriptor and the static schedule, so store-app
-- recomputes it in the same transaction that upserts the hot row (see TripUpdateRepository, next
-- to the latest-stop and terminal-stop rebuilds). The api-app then filters on plain indexed
-- columns of this table and the branch queries collapse into one.
--
-- Semantics mirror the read-time resolution exactly:
--   * effective_route_id is the static trip's route id when the trip exists in the static
--     schedule, else the route id the feed published;
--   * the agency behind a route is the route's agency_id, with NULL meaning the feed's single
--     '' agency (single-agency feeds leave agency_id out of routes.txt);
--   * a trip whose effective route has no route row resolves to the '' agency, exactly what
--     COALESCE(r.agency_id, '') resolved to at read time.
--
-- Keyed per trip_update_id, not per (feed_id, trip_id): one trip can be published under several
-- descriptors whose published route ids disagree, and the read-time query resolved each hot row
-- through its own descriptor.
--
-- The cascade mirrors rt_trip_latest_stop: the retention job prunes rt_trip_updates_hot, and a
-- trip that is pruned must not leave a resolution behind.
--
-- Staleness: a static merge replaces the schedule this row was resolved against. Like the other
-- derived tables, the row is rebuilt on the trip's next published update; feeds poll every
-- 10-60s, so live trips self-heal within a poll cycle.
CREATE TABLE rt_trip_route_resolution (
    trip_update_id BIGINT NOT NULL,
    feed_id feed_id_enum NOT NULL,
    effective_route_id TEXT,
    route_type SMALLINT,
    agency_name TEXT,
    resolved_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (trip_update_id),
    CONSTRAINT fk_rt_trip_route_resolution_trip_update
        FOREIGN KEY (trip_update_id)
        REFERENCES rt_trip_updates_hot (trip_update_id)
        ON DELETE CASCADE
);

-- The agency filter drives from the matching resolutions to the hot rows over the primary key.
CREATE INDEX idx_rt_trip_route_resolution_agency
    ON rt_trip_route_resolution (agency_name);

-- The route-type filter drives the same way; dense types fall back to a scan the planner chooses.
CREATE INDEX idx_rt_trip_route_resolution_route_type
    ON rt_trip_route_resolution (route_type);

-- The route id filter is a substring match (ILIKE), served by a trigram index; the feed leading
-- column keeps a feed-scoped route filter from scanning other feeds' resolutions.
CREATE INDEX idx_rt_trip_route_resolution_route_trgm
    ON rt_trip_route_resolution USING gin (effective_route_id gin_trgm_ops);

CREATE INDEX idx_rt_trip_route_resolution_feed_route
    ON rt_trip_route_resolution (feed_id, effective_route_id);

-- Backfill for the trips that are live at migration time; store-app maintains the rows from here.
INSERT INTO rt_trip_route_resolution (
    trip_update_id, feed_id, effective_route_id, route_type, agency_name, resolved_at)
SELECT h.trip_update_id, h.feed_id,
       COALESCE(t.route_id, m.route_id),
       r.route_type,
       a.agency_name,
       NOW()
FROM rt_trip_updates_hot h
JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
LEFT JOIN static_routes r ON r.feed_id = h.feed_id AND r.route_id = COALESCE(t.route_id, m.route_id)
LEFT JOIN static_agency a ON a.feed_id = h.feed_id AND a.agency_id = COALESCE(r.agency_id, '')
ON CONFLICT (trip_update_id) DO NOTHING;
