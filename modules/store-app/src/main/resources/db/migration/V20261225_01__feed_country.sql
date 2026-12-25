-- Registry of known feeds, one row per feed id: the country (ISO 3166-1 alpha-2 code)
-- configured on the ingest app's source for that feed. feed_id is TEXT, not feed_id_enum,
-- so a feed can be registered before its enum value exists - the same rule feed_poll_state
-- follows. The ingest app publishes the country with every poll outcome and static
-- ingestion event; both consumers upsert it here, and api-app LEFT JOINs this table when
-- listing feeds so the console can show where each feed is from.
CREATE TABLE IF NOT EXISTS feeds (
    feed_id TEXT PRIMARY KEY,
    country TEXT
);
