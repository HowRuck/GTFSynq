-- Adds the Trafiklab GTFS Sweden source under its feed id, trafiklab.
--
-- The source was configured as gtfs-sweden, an id no migration ever added to feed_id_enum,
-- so no static or realtime row could ever be persisted for it on a by-the-book database.
-- The rename to trafiklab is the moment the id enters the enum. The value is added on its
-- own: PostgreSQL cannot use a new enum value in the transaction that adds it, and nothing
-- here references it. No partition is created either - StaticFeedWriter attaches the
-- staging schema as the feed's partition with ATTACH PARTITION ... FOR VALUES IN on the
-- first load, and detaches whatever already exists.
ALTER TYPE feed_id_enum ADD VALUE IF NOT EXISTS 'trafiklab';
