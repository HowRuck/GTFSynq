-- Ingestion runs of GTFS static feeds, one row per event the store app takes through
-- validation and persistence.
--
-- static_feeds only gains a row when a revision's partition swap commits, so an in-progress
-- ingestion is invisible there. This table records each run from the moment its event is
-- taken up, through its stage (validating, then persisting), to its outcome, so the console
-- can show which feed is ingesting right now. A run is in progress while finished_at is
-- NULL; outcome then carries the same tag the ingestion metrics use (loaded, unchanged,
-- invalid, checksum_mismatch, fetch_failed, disabled, failed, error), plus 'interrupted'
-- for a run a stopped store app left unfinished. feed_id is TEXT, not feed_id_enum, so a
-- feed can be tracked before its enum value exists.
--
-- Runs are written through the small "feed-poll-state" pool, so a long-running static-feed
-- transaction on the main pool cannot starve them. The table stays small: one row per
-- ingested archive, and archives only change when a poll brings a new body.
CREATE TYPE static_ingestion_stage AS ENUM ('validating', 'persisting');

CREATE TABLE static_ingestion_runs (
    run_id      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    feed_id     TEXT                   NOT NULL,
    sha256      TEXT                   NOT NULL,
    stage       static_ingestion_stage NOT NULL,
    outcome     TEXT,
    started_at  TIMESTAMPTZ            NOT NULL,
    finished_at TIMESTAMPTZ
);

CREATE INDEX static_ingestion_runs_feed_started
    ON static_ingestion_runs (feed_id, started_at DESC);
