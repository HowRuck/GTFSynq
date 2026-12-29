-- ClickHouse schema for the A/B test backend (docs/clickhouse-evaluation.md).
--
-- Applied by store-app at startup when gtfsynq.clickhouse.enabled is true
-- (ClickHouseSchema). store-app remains the only schema owner; these statements
-- are idempotent (IF NOT EXISTS) and never alter an existing table.
--
-- Design notes (ClickHouse best practices, .agents/skills/clickhouse-best-practices):
-- * Table names match the Postgres originals so queries can be compared 1:1.
--   The database is gtfsynq; every statement is fully qualified so the JDBC
--   connection can stay on the default database.
-- * ORDER BY keys lead with the low-cardinality filter columns queries use
--   (feed_id first), per schema-pk-cardinality-order / schema-pk-prioritize-filters.
--   Postgres secondary indexes are deliberately NOT copied: ClickHouse joins are
--   hash joins and its sparse primary index works on granules, so the access
--   patterns are served by the ordering key, TTLs and read-time derivation.
-- * feed_id and other enum columns become LowCardinality(String)
--   (schema-types-lowcardinality); numeric types are sized to their PG widths
--   (schema-types-minimize-bitwidth).
-- * Nullable is kept only where GTFS semantics distinguish "not published" from
--   a default value (delays, optional times, optional ids) - see
--   schema-types-avoid-nullable ("unless semantically required").
-- * Postgres TIME columns use the native ClickHouse Time type (second precision, Int32
--   seconds internally, range -999:59:59..999:59:59). Verified on 26.11: inserts of
--   'HH:MM:SS' strings parse into Time, Nullable(Time) works, and interval arithmetic
--   (t + toIntervalMinute(n)) and toInt32(t) work, so GTFS overflow times like 25:15:00
--   fit. Writers keep binding strings; the server parses them
--   (https://clickhouse.com/docs/reference/data-types/time).
-- * Current-state tables use ReplacingMergeTree with the feed timestamp as the
--   version (decision-late-arriving-upserts: natural replacement semantics with
--   version ordering). Readers must apply latest-version semantics (FINAL or
--   argMax) - the api-app ClickHouse backend does.
-- * Time-based retention is a TTL, not a scheduled delete job
--   (schema-partition-lifecycle): history 30 days, hot state 1 hour (mirrors
--   gtfsynq.retention.hours / descriptor-history defaults).
-- * The derived tables rt_trip_live_key, rt_trip_latest_stop and
--   rt_trip_terminal_stop deliberately do NOT exist here. Postgres materializes
--   them because read-time derivation measured ~20s; the ClickHouse backend
--   derives the same state at read time from the base tables, which is the
--   native pattern for a columnar store and removes the delete-then-insert
--   maintenance entirely. If read-time derivation ever measures slow, the
--   follow-up is an incremental materialized view (query-mv-incremental), not a
--   return to mutation-maintained tables.
-- * Static tables carry a loaded_at version column and use
--   ReplacingMergeTree(loaded_at): a feed revision reload inserts a new version
--   of every row instead of deleting the old one (insert-mutation-avoid-delete).
--   Queries filter to the current revision via static_feeds (max loaded_at per
--   feed), so unmerged old versions never leak into results.

CREATE DATABASE IF NOT EXISTS gtfsynq;

-- Mirror of the Postgres feed_id_enum values, refreshed by store-app at startup.
-- feedIds() lists these and probes them, exactly like enum_range() does in Postgres.
CREATE TABLE IF NOT EXISTS gtfsynq.feed_ids (
    feed_id LowCardinality(String)
) ENGINE = ReplacingMergeTree
ORDER BY feed_id;

-- ---- Realtime -------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gtfsynq.rt_trip_updates_meta (
    id Int64,
    entity_id String,
    feed_id LowCardinality(String),
    trip_id Nullable(String),
    route_id Nullable(String),
    start_date Nullable(Date),
    start_time Nullable(Time),
    start_time_overflow_days Nullable(Int16),
    feed_ts DateTime64(3)
) ENGINE = ReplacingMergeTree(feed_ts)
ORDER BY (feed_id, id)
TTL feed_ts + INTERVAL 30 DAY DELETE;

-- Append-only stop-time history (the TimescaleDB hypertable rt_stop_time_updates_ht).
-- ORDER BY leads with feed_id and the day grain so time-range scans prune granules.
CREATE TABLE IF NOT EXISTS gtfsynq.rt_stop_time_updates_ht (
    trip_update_id Int64,
    feed_id LowCardinality(String),
    feed_ts DateTime64(3),
    stop_sequence Int32,
    stop_id Nullable(String),
    arrival_time Nullable(DateTime64(3)),
    arrival_delay Nullable(Int32),
    scheduled_arrival_time Nullable(DateTime64(3)),
    departure_time Nullable(DateTime64(3)),
    departure_delay Nullable(Int32),
    scheduled_departure_time Nullable(DateTime64(3)),
    schedule_relationship LowCardinality(Nullable(String)),
    assigned_stop_id Nullable(String),
    delay_seconds Nullable(Int32),
    effective_arrival_time Nullable(DateTime64(3)),
    effective_departure_time Nullable(DateTime64(3)),
    effective_arrival_delay Nullable(Int32),
    effective_departure_delay Nullable(Int32)
) ENGINE = MergeTree
ORDER BY (feed_id, toDate(feed_ts), trip_update_id, stop_sequence)
TTL feed_ts + INTERVAL 30 DAY DELETE
-- Block-level insert dedup for exact retries of the same batch (whole-block hash, see
-- https://clickhouse.com/docs/reference/settings/merge-tree-settings/other#non_replicated_deduplication_window).
SETTINGS non_replicated_deduplication_window = 1000;

CREATE TABLE IF NOT EXISTS gtfsynq.rt_trip_updates_hot (
    trip_update_id Int64,
    feed_id LowCardinality(String),
    feed_ts DateTime64(3),
    last_seen_at DateTime64(3)
) ENGINE = ReplacingMergeTree(feed_ts)
ORDER BY (feed_id, trip_update_id)
TTL last_seen_at + INTERVAL 1 HOUR DELETE;

CREATE TABLE IF NOT EXISTS gtfsynq.rt_stop_time_updates_hot (
    trip_update_id Int64,
    feed_id LowCardinality(String),
    feed_ts DateTime64(3),
    stop_sequence Int32,
    stop_id Nullable(String),
    arrival_time Nullable(DateTime64(3)),
    arrival_delay Nullable(Int32),
    scheduled_arrival_time Nullable(DateTime64(3)),
    departure_time Nullable(DateTime64(3)),
    departure_delay Nullable(Int32),
    scheduled_departure_time Nullable(DateTime64(3)),
    schedule_relationship LowCardinality(Nullable(String)),
    assigned_stop_id Nullable(String),
    delay_seconds Nullable(Int32),
    effective_arrival_time Nullable(DateTime64(3)),
    effective_departure_time Nullable(DateTime64(3)),
    effective_arrival_delay Nullable(Int32),
    effective_departure_delay Nullable(Int32),
    last_seen_at DateTime64(3)
) ENGINE = ReplacingMergeTree(feed_ts)
ORDER BY (feed_id, trip_update_id, stop_sequence)
TTL last_seen_at + INTERVAL 1 HOUR DELETE;

-- ---- Static GTFS (revision-versioned) ---------------------------------------

CREATE TABLE IF NOT EXISTS gtfsynq.static_feeds (
    feed_id LowCardinality(String),
    sha256 String,
    bucket String,
    object_key String,
    source_url Nullable(String),
    size_bytes Int64,
    ingested_at DateTime64(3),
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY feed_id;

CREATE TABLE IF NOT EXISTS gtfsynq.static_agency (
    feed_id LowCardinality(String),
    agency_id String,
    agency_name String,
    agency_url String,
    agency_timezone String,
    agency_lang Nullable(String),
    agency_fare_url Nullable(String),
    agency_email Nullable(String),
    agency_phone Nullable(String),
    cemv_support Nullable(Int16),
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, agency_id);

CREATE TABLE IF NOT EXISTS gtfsynq.static_stops (
    feed_id LowCardinality(String),
    stop_id String,
    stop_name String,
    stop_lat Nullable(Float64),
    stop_lon Nullable(Float64),
    stop_url Nullable(String),
    location_type Nullable(Int16),
    parent_station Nullable(String),
    stop_timezone Nullable(String),
    wheelchair_boarding Nullable(Int16),
    stop_code Nullable(String),
    tts_stop_name Nullable(String),
    stop_desc Nullable(String),
    zone_id Nullable(String),
    level_id Nullable(String),
    platform_code Nullable(String),
    stop_access Nullable(Int16),
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, stop_id);

CREATE TABLE IF NOT EXISTS gtfsynq.static_routes (
    feed_id LowCardinality(String),
    route_id String,
    route_short_name Nullable(String),
    route_long_name Nullable(String),
    route_type Int16,
    route_url Nullable(String),
    route_color Nullable(String),
    route_text_color Nullable(String),
    route_sort_order Nullable(Int32),
    continuous_pickup Nullable(Int16),
    continuous_drop_off Nullable(Int16),
    agency_id Nullable(String),
    route_desc Nullable(String),
    network_id Nullable(String),
    cemv_support Nullable(Int16),
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, route_id);

CREATE TABLE IF NOT EXISTS gtfsynq.static_trips (
    feed_id LowCardinality(String),
    trip_id String,
    route_id String,
    service_id String,
    direction_id Nullable(Int16),
    wheelchair_accessible Nullable(Int16),
    bikes_allowed Nullable(Int16),
    trip_headsign Nullable(String),
    trip_short_name Nullable(String),
    block_id Nullable(String),
    shape_id Nullable(String),
    cars_allowed Nullable(Int16),
    safe_duration_factor Nullable(Float64),
    safe_duration_offset Nullable(Float64),
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, trip_id);

CREATE TABLE IF NOT EXISTS gtfsynq.static_stop_times (
    feed_id LowCardinality(String),
    trip_id String,
    stop_sequence Int32,
    stop_id String,
    arrival_time Nullable(Time),
    arrival_time_overflow_days Nullable(Int16),
    departure_time Nullable(Time),
    departure_time_overflow_days Nullable(Int16),
    pickup_type Nullable(Int16),
    drop_off_type Nullable(Int16),
    shape_dist_traveled Nullable(Float64),
    timepoint Nullable(Int16),
    location_group_id Nullable(String),
    location_id Nullable(String),
    stop_headsign Nullable(String),
    start_pickup_drop_off_window Nullable(Time),
    start_pickup_drop_off_window_overflow_days Nullable(Int16),
    end_pickup_drop_off_window Nullable(Time),
    end_pickup_drop_off_window_overflow_days Nullable(Int16),
    continuous_pickup Nullable(Int16),
    continuous_drop_off Nullable(Int16),
    pickup_booking_rule_id Nullable(String),
    drop_off_booking_rule_id Nullable(String),
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, trip_id, stop_sequence);

CREATE TABLE IF NOT EXISTS gtfsynq.static_calendar (
    feed_id LowCardinality(String),
    service_id String,
    monday Nullable(Int16),
    tuesday Nullable(Int16),
    wednesday Nullable(Int16),
    thursday Nullable(Int16),
    friday Nullable(Int16),
    saturday Nullable(Int16),
    sunday Nullable(Int16),
    start_date Date,
    end_date Date,
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, service_id);

CREATE TABLE IF NOT EXISTS gtfsynq.static_calendar_dates (
    feed_id LowCardinality(String),
    service_id String,
    date Date,
    exception_type Int16,
    loaded_at DateTime64(3)
) ENGINE = ReplacingMergeTree(loaded_at)
ORDER BY (feed_id, service_id, date);

-- ---- Bookkeeping ------------------------------------------------------------

CREATE TABLE IF NOT EXISTS gtfsynq.feeds (
    feed_id LowCardinality(String),
    country Nullable(String),
    updated_at DateTime64(3) DEFAULT now64(3)
) ENGINE = ReplacingMergeTree(updated_at)
ORDER BY feed_id;

CREATE TABLE IF NOT EXISTS gtfsynq.feed_poll_state (
    kind LowCardinality(String),
    feed_id LowCardinality(String),
    source_url String,
    source_etag Nullable(String),
    source_last_modified Nullable(String),
    sha256 Nullable(String),
    size_bytes Int64,
    last_status LowCardinality(String),
    last_changed_at Nullable(DateTime64(3)),
    last_polled_at DateTime64(3)
) ENGINE = ReplacingMergeTree(last_polled_at)
ORDER BY (kind, feed_id, source_url);

CREATE TABLE IF NOT EXISTS gtfsynq.static_ingestion_runs (
    run_id Int64,
    feed_id LowCardinality(String),
    sha256 String,
    stage LowCardinality(String),
    outcome Nullable(String),
    started_at DateTime64(3),
    finished_at Nullable(DateTime64(3)),
    violations Nullable(Int64),
    warnings Nullable(Int64),
    skipped_rows Nullable(Int64),
    updated_at DateTime64(3) DEFAULT now64(3)
) ENGINE = ReplacingMergeTree(updated_at)
ORDER BY run_id;

CREATE TABLE IF NOT EXISTS gtfsynq.static_ingestion_violations (
    violation_id Int64,
    run_id Int64,
    file String,
    line Int64,
    field String,
    message String,
    type String,
    severity LowCardinality(String)
) ENGINE = MergeTree
ORDER BY (run_id, violation_id);

-- ---- Stop merge (cross-feed stop clusters) -----------------------------------
-- stop_clusters and static_stop_aliases are fully replaced on every merge run;
-- the mirror writes a staging table and exchanges it atomically (EXCHANGE TABLES),
-- the ClickHouse-native equivalent of Postgres's single-transaction replace.

CREATE TABLE IF NOT EXISTS gtfsynq.stop_clusters (
    stop_uid String,
    stop_name String,
    stop_lat Nullable(Float64),
    stop_lon Nullable(Float64),
    canonical_feed LowCardinality(String),
    canonical_stop_id String,
    feed_count Int32,
    computed_at DateTime64(3)
) ENGINE = MergeTree
ORDER BY stop_uid;

CREATE TABLE IF NOT EXISTS gtfsynq.static_stop_aliases (
    feed_id LowCardinality(String),
    stop_id String,
    stop_uid String,
    is_canonical UInt8
) ENGINE = MergeTree
ORDER BY (feed_id, stop_id);

CREATE TABLE IF NOT EXISTS gtfsynq.stop_merge_state (
    feed_id LowCardinality(String),
    sha256 String,
    merged_at DateTime64(3)
) ENGINE = ReplacingMergeTree(merged_at)
ORDER BY feed_id;
