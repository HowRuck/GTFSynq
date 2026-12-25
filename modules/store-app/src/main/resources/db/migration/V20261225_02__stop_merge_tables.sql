-- Cross-feed stop merging.
--
-- Every static feed keeps its own stop_id namespace in static_stops (keyed by feed_id, stop_id),
-- so the same physical stop appears once per feed. The merge layer maps every (feed_id, stop_id)
-- to one shared cluster:
--
--   stop_clusters        one row per physical stop; the canonical member's attributes
--   static_stop_aliases  the merge mapping (feed_id, stop_id) -> stop_uid, with is_canonical
--   stop_merge_state     which static_feeds.sha256 each feed was last merged at (dirty check)
--   stop_merge_runs      one row per merge run, for the console and for auditing
--
-- Matching runs in the store app (StaticStopMergeService): cross-feed pairs within a radius
-- (earthdistance, indexed by the GiST expression index below) whose normalized names are similar
-- enough (pg_trgm) are clustered transitively; the most-used, most-complete stop wins the
-- canonical row. stop_uid is the lexicographically smallest member key "feed<US>stop_id" (US = unit
-- separator), so it is stable while that member exists.
--
-- The GiST index on static_stops is a plain build, like the other post-partitioning static
-- indexes (V20261221_03): Flyway runs it at app startup before traffic, and PG cannot build an
-- index CONCURRENTLY on a partitioned table. It becomes a partitioned index, so partitions
-- attached later get it automatically.

CREATE EXTENSION IF NOT EXISTS cube;
CREATE EXTENSION IF NOT EXISTS earthdistance;
CREATE EXTENSION IF NOT EXISTS unaccent;

CREATE TABLE IF NOT EXISTS stop_clusters (
    stop_uid TEXT PRIMARY KEY,
    stop_name TEXT NOT NULL,
    stop_lat DOUBLE PRECISION,
    stop_lon DOUBLE PRECISION,
    canonical_feed feed_id_enum NOT NULL,
    canonical_stop_id TEXT NOT NULL,
    feed_count INT NOT NULL,
    computed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS static_stop_aliases (
    feed_id feed_id_enum NOT NULL,
    stop_id TEXT NOT NULL,
    stop_uid TEXT NOT NULL REFERENCES stop_clusters (stop_uid),
    is_canonical BOOLEAN NOT NULL,
    PRIMARY KEY (feed_id, stop_id)
);

CREATE INDEX IF NOT EXISTS idx_static_stop_aliases_stop_uid ON static_stop_aliases (stop_uid);

CREATE TABLE IF NOT EXISTS stop_merge_state (
    feed_id feed_id_enum PRIMARY KEY,
    sha256 TEXT NOT NULL,
    merged_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS stop_merge_runs (
    run_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    pairs INT NOT NULL DEFAULT 0,
    clusters INT NOT NULL DEFAULT 0,
    aliases INT NOT NULL DEFAULT 0,
    outcome TEXT NOT NULL
);

-- Cube-based earthdistance (PG 18: earth() is in meters, ll_to_earth takes latitude, longitude).
-- The pairs query drives this index with earth_box(...) @> ll_to_earth(b.stop_lat, b.stop_lon).
CREATE INDEX IF NOT EXISTS idx_static_stops_geo
    ON static_stops USING GIST (ll_to_earth(stop_lat, stop_lon));
