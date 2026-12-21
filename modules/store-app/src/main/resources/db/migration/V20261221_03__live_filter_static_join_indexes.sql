-- B-tree entry points for the agency and route-type branches of the live table filters.
--
-- The agency filter starts from static_agency (agency_name), walks to the feed's routes through
-- (feed_id, agency_id) — the join also matches routes whose agency_id is NULL, which single-agency
-- feeds leave out of routes.txt; the empty agency id stands for that feed's one agency — and from
-- there to trips, live descriptors and hot rows over the existing indexes. The route-type filter
-- starts from static_routes (feed_id, route_type). All three tables are small against the hot
-- tables, so these are plain builds inside one transaction; they propagate to partitions attached
-- later like any parent index. See V20261221_01 for the branch structure these indexes serve.
CREATE INDEX IF NOT EXISTS idx_static_agency_name
    ON static_agency (agency_name);

CREATE INDEX IF NOT EXISTS idx_static_routes_feed_agency
    ON static_routes (feed_id, agency_id);

CREATE INDEX IF NOT EXISTS idx_static_routes_feed_type
    ON static_routes (feed_id, route_type);
