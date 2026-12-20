-- Adds the thirteen transport.data.gouv.fr feed ids configured in ingest-app to feed_id_enum:
-- star-rennes, tam-montpellier, lignes-d-azur, tisseo-toulouse, naolib-nantes, ilevia-lille,
-- normandie-atoumod, aleop-pays-de-la-loire, lio-occitanie, remi-centre-val-de-loire, renfe-ave,
-- eurostar, flixbus.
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
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'star-rennes';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'tam-montpellier';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'lignes-d-azur';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'tisseo-toulouse';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'naolib-nantes';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'ilevia-lille';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'normandie-atoumod';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'aleop-pays-de-la-loire';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'lio-occitanie';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'remi-centre-val-de-loire';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'renfe-ave';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'eurostar';
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'flixbus';
