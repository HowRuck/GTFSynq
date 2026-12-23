-- Adds the three feed ids configured in ingest-app's application.yaml in December 2026 to
-- feed_id_enum: finland-national, riga-satiksme, italy-trenitalia.
--
-- Without these values every statement that casts the feed id to the enum fails with
-- 'invalid input value for enum feed_id_enum': StaticRevisionEpochs.loadDigest and
-- StaticStopTimeLookup read with CAST(? AS feed_id_enum), and the enum-typed tables
-- (rt_trip_updates_meta, rt_stop_time_updates_ht, static_feeds and the static_* partitions)
-- reject rows for an unknown id.
--
-- The values are added without being referenced: PostgreSQL cannot use a new enum value in the
-- transaction that adds it, and nothing here references any of them. No partition is created
-- either - StaticFeedWriter attaches the staging schema as the feed's partition with
-- ATTACH PARTITION ... FOR VALUES IN on the first load, and detaches whatever already exists.
-- IF NOT EXISTS keeps the migration a no-op on a database whose enum was extended by hand.
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'finland-national';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'riga-satiksme';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'italy-trenitalia';
