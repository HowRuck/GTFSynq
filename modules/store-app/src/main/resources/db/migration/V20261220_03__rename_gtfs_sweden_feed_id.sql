-- Moves rows stored under the old gtfs-sweden feed id to trafiklab, so the console does
-- not keep showing the old id next to the renamed feed.
--
-- Only the TEXT-keyed tables are touched: feed_poll_state and static_ingestion_runs key
-- feed_id as TEXT precisely so a feed can be tracked before its enum value exists, and the
-- update is a no-op when the feed never polled. Migrations run at store-app startup before
-- any event is consumed, so no trafiklab rows can exist yet and the feed_poll_state primary
-- key (kind, feed_id, source_url) cannot collide.
--
-- The enum-typed tables (static_feeds, the static_* partitions, the hot trip-update
-- tables) are deliberately not touched: moving those rows means moving LIST partitions,
-- which exist only once StaticFeedWriter attached them, and no migration ever put
-- gtfs-sweden into feed_id_enum - a database migrated only through these files holds no
-- such rows. A server whose enum was extended by hand may hold them; migrating those is a
-- separate, state-dependent step.
UPDATE feed_poll_state SET feed_id = 'trafiklab' WHERE feed_id = 'gtfs-sweden';

UPDATE static_ingestion_runs SET feed_id = 'trafiklab' WHERE feed_id = 'gtfs-sweden';
