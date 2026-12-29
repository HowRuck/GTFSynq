-- Materialized read models for the cluster views (stop clusters + station-level fold).
--
-- Until now both views were answered by query-time SQL over stop_clusters +
-- static_stop_aliases + static_stops: an aggregate join counting members per cluster, and for
-- the station level a fold of every cluster into its canonical stop's parent station cluster
-- (DISTINCT ON display_uid). At full data scale (1.1M clusters) that cost ~1-3 s per page and
-- the station level once exceeded the api-app 15 s statement_timeout outright.
--
-- The merge service already recomputes the whole merge in one transaction
-- (StaticStopMergeRepository.replaceMergeTables), so the read models are maintained there at
-- write time, in the same transaction as the merge tables themselves:
--
--   stop_clusters.member_count   members per cluster (was: count() over static_stop_aliases
--                                at query time)
--   stop_stations                one row per station-level fold target (display_uid), the row
--                                the fold would keep: the station's own cluster when present
--   stop_station_feeds           station -> feeds of its member clusters, so the feed filter
--                                keeps its pre-fold semantics ("a station whose member clusters
--                                include this feed")
--
-- Readers (api-app GtfsQueryRepository.stopClusters) become single-table scans with plain
-- indexes - no query-time join, aggregate or fold. Measured on the full dataset: clusters
-- count 956 ms -> 28 ms, clusters page 1355 ms -> <1 ms, stationLevel count 2188 ms -> 19 ms,
-- stationLevel page 2840 ms -> <1 ms.
--
-- Filter semantics note: member-count and search filters now apply to the displayed row (the
-- station's own row) instead of to each contributing cluster before the fold. The displayed
-- row is always the station's own, matching the documented intent of the fold.

ALTER TABLE stop_clusters ADD COLUMN IF NOT EXISTS member_count INT NOT NULL DEFAULT 0;

-- Backfill member_count from the alias mapping (every stop resolves to exactly one cluster,
-- so every cluster has at least its own singleton alias).
UPDATE stop_clusters c
SET member_count = sub.n
FROM (
    SELECT stop_uid, count(*) AS n
    FROM static_stop_aliases
    GROUP BY stop_uid
) sub
WHERE sub.stop_uid = c.stop_uid;

CREATE TABLE IF NOT EXISTS stop_stations (
    stop_uid TEXT PRIMARY KEY,
    stop_name TEXT NOT NULL,
    stop_lat DOUBLE PRECISION,
    stop_lon DOUBLE PRECISION,
    canonical_feed feed_id_enum NOT NULL,
    canonical_stop_id TEXT NOT NULL,
    feed_count INT NOT NULL,
    member_count INT NOT NULL,
    computed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Backfill the station-level fold: each cluster folds into its canonical stop's parent
-- station cluster (the parent's own stop_uid), or stays its own cluster when the canonical
-- stop has no parent station. DISTINCT ON keeps the station's own row when several clusters
-- fold into it, so the name and position shown are the station's.
INSERT INTO stop_stations (
    stop_uid, stop_name, stop_lat, stop_lon,
    canonical_feed, canonical_stop_id, feed_count, member_count, computed_at
)
SELECT DISTINCT ON (d.display_uid)
       d.display_uid,
       d.stop_name, d.stop_lat, d.stop_lon,
       d.canonical_feed, d.canonical_stop_id, d.feed_count, d.member_count,
       now()
FROM (
    SELECT c.stop_uid, c.stop_name, c.stop_lat, c.stop_lon,
           c.canonical_feed, c.canonical_stop_id, c.feed_count, c.member_count,
           COALESCE(pa.stop_uid, c.stop_uid) AS display_uid
    FROM stop_clusters c
    LEFT JOIN static_stops s
           ON s.feed_id = c.canonical_feed AND s.stop_id = c.canonical_stop_id
    LEFT JOIN static_stop_aliases pa
           ON pa.feed_id = s.feed_id AND pa.stop_id = s.parent_station
) d
ORDER BY d.display_uid, (d.stop_uid = d.display_uid) DESC, d.stop_uid;

CREATE TABLE IF NOT EXISTS stop_station_feeds (
    stop_uid TEXT NOT NULL REFERENCES stop_stations (stop_uid),
    feed_id feed_id_enum NOT NULL,
    PRIMARY KEY (stop_uid, feed_id)
);

-- Backfill the station -> feed junction: a station carries the feeds of every member cluster
-- that folds into it, which preserves the pre-fold feed-filter semantics.
INSERT INTO stop_station_feeds (stop_uid, feed_id)
SELECT DISTINCT d.display_uid, a.feed_id
FROM (
    SELECT c.stop_uid,
           COALESCE(pa.stop_uid, c.stop_uid) AS display_uid
    FROM stop_clusters c
    LEFT JOIN static_stops s
           ON s.feed_id = c.canonical_feed AND s.stop_id = c.canonical_stop_id
    LEFT JOIN static_stop_aliases pa
           ON pa.feed_id = s.feed_id AND pa.stop_id = s.parent_station
) d
JOIN static_stop_aliases a ON a.stop_uid = d.stop_uid;

-- Page-sort indexes (the console sorts by stop_name by default) and trigram indexes matching
-- the repository's search expression, so name search is index-answered like static_stops.
CREATE INDEX IF NOT EXISTS idx_stop_clusters_name ON stop_clusters (stop_name, stop_uid);
CREATE INDEX IF NOT EXISTS idx_stop_stations_name ON stop_stations (stop_name, stop_uid);
CREATE INDEX IF NOT EXISTS idx_stop_station_feeds_feed ON stop_station_feeds (feed_id, stop_uid);

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX IF NOT EXISTS idx_stop_clusters_search
    ON stop_clusters USING GIN (((stop_uid || ' ' || stop_name || ' ' || canonical_stop_id)) gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_stop_stations_search
    ON stop_stations USING GIN (((stop_uid || ' ' || stop_name || ' ' || canonical_stop_id)) gin_trgm_ops);
