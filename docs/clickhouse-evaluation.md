# ClickHouse evaluation for GTFSynq

First evaluation of introducing ClickHouse alongside (or instead of) the current
PostgreSQL/TimescaleDB storage. Compares three shapes — pure ClickHouse, ClickHouse reached
through a Postgres extension, and dual-ingest into both — and estimates where speed would
actually improve. Provenance labels follow the `clickhouse-architecture-advisor` skill:
**official** (backed by ClickHouse docs), **derived** (follows from documented behaviour),
**field** (heuristic, workload-dependent).

## Implementation status (A/B test)

The pure-ClickHouse backend is implemented as a test, behind config flags that are off outside
dev:

- **Infra**: `clickhouse` service in `docker-compose.dev.yaml` (clickhouse-server 26.11);
  Quarkiverse `quarkus-jdbc-clickhouse` 4.0.0 extension (`db-kind: clickhouse`) in store-app
  and api-app; schema in `modules/store-app/src/main/resources/clickhouse/schema.sql`, applied
  by store-app at startup (`ClickHouseSchema`).
- **Dual-write** (store-app, `gtfsynq.clickhouse.enabled`, on in `%dev`): realtime chunks
  mirrored at the sink flush (`ClickHouseTripUpdateWriter`); static revisions mirrored
  post-commit from PostgreSQL (`ClickHouseStaticMirror`, async); bookkeeping tables mirrored by
  read-back (`ClickHouseBookkeepingMirror`); merge tables replaced via staging +
  `EXCHANGE TABLES` (`ClickHouseMergeMirror`). All writes best-effort; PostgreSQL stays the
  system of record.
- **Backend selection** (api-app): per request via `backend=postgres|clickhouse` — gRPC
  metadata header (`BackendGrpcInterceptor`) or REST query parameter / `X-GTFSynq-Backend`
  header (`BackendRestFilter`); `BackendRouter` dispatches to `GtfsQueryRepository` (Postgres)
  or `ClickHouseQueryRepository` (ClickHouse). Default: `gtfsynq.api.backend` (postgres).
- **Console** (ui-app): navbar database icon switches the backend per session; the choice is
  sent as the `backend` gRPC metadata header by `BackendClientInterceptor`. Default:
  `gtfsynq.ui.backend` (postgres). The app-wide marker watch stream follows the backend active
  when the stream opened; unary calls honor the session choice.
- **Schema design**: ClickHouse-native, not copied Postgres indexes — see the design notes in
  `schema.sql` (ReplacingMergeTree versions, TTL retention, read-time derivation of the derived
  tables, revision-filtered static reads, native `Time` type for PG `TIME` columns,
  `non_replicated_deduplication_window` on the append-only history table). Version-sensitive
  choices were checked against the official docs (clickhouse.com/docs/*.md) for 26.11, not
  from memory.

## Metrics and shadow reads (evaluating the A/B)

**API side.** Every query method of both backends is timed by the existing `TimedInterceptor`
as `gtfs.api.query.duration` tagged `class` (`GtfsQueryRepository` vs
`ClickHouseQueryRepository`) and `method`, with percentile histograms. On top of that,
`gtfsynq.api.shadow-reads` (on in `%dev`) makes `BackendRouter` execute **every request on both
backends**: the selected backend answers and is returned; the other runs on a virtual thread
afterwards so it never delays the response, and is tracked in:

- `gtfs.api.shadow.duration` — timer, tags `backend`, `method`, `outcome` (success|error):
  both backends measured under the identical request load.
- `gtfs.api.shadow.mismatch` — counter, tag `method`: the two backends returned different
  results (result comparison via `gtfsynq.api.shadow-compare-results`, default true).
- `gtfs.api.shadow.errors` — counter, tags `backend`, `method`: the shadow query failed; the
  primary answer was still returned.

The ClickHouse datasource pools in both apps expose `agroal_*` pool metrics (tagged with the
pool name). The marker snapshot refreshes **both** backends on its timer, so map markers are
comparable without shadow reads.

**Ingestion side.** `ClickHouseWriteMetrics` records, next to the existing PostgreSQL
`gtfs.sink.db.write` timers:

- `gtfs.sink.clickhouse.write.duration` — timer, tag `op` (descriptors, history, hot_trips,
  hot_stops, static_feed, bookkeeping, merge, schema).
- `gtfs.sink.clickhouse.write.rows` — counter, tag `table`.
- `gtfs.sink.clickhouse.write.failures` — counter, tag `op`: failed dual-writes, i.e. how far
  the ClickHouse mirror lags behind the PostgreSQL system of record.

All meters flow into VictoriaMetrics through the existing OTLP pipeline; example queries:

```promql
# p95 query latency per backend and method
histogram_quantile(0.95, sum by (le, class, method) (rate(gtfs_api_query_duration_bucket[5m])))
# shadow-read latency per backend (same requests, both backends)
histogram_quantile(0.95, sum by (le, backend, method) (rate(gtfs_api_shadow_duration_bucket[5m])))
# result mismatches between backends
sum by (method) (rate(gtfs_api_shadow_mismatch_total[5m]))
# dual-write lag: failures per operation
sum by (op) (rate(gtfs_sink_clickhouse_write_failures_total[5m]))
# ingestion write latency: Postgres vs ClickHouse
histogram_quantile(0.95, sum by (le, op) (rate(gtfs_sink_db_write_bucket[5m])))
histogram_quantile(0.95, sum by (le, op) (rate(gtfs_sink_clickhouse_write_duration_bucket[5m])))
```

## Runtime verification log (dev stack, 2026-12-29)

Bugs found and fixed while bringing the stack up (all in the new code, none in existing code):

1. **Schema runner split on `;` before stripping `--` comments** — comment semicolons became
   executable fragments. Fixed by stripping comments from the whole file first.
2. **PG JDBC result-set buffering** — the copier read with autoCommit on, so the driver buffered
   entire result sets in heap (45M stop_times rows → OOM that also broke Kafka consumers).
   Fixed with `autoCommit=false` + `fetchSize` streaming (~60K rows/s sustained).
3. **Timezone shift on extra columns** — `setObject(Timestamp)` takes a different driver code
   path than `setTimestamp` and rendered values in the JVM zone, shifting extra columns
   (`loaded_at`, `updated_at`) by +1h while regular columns were correct; the revision filter
   then matched nothing. Fixed with type-aware extra-column binding plus
   `clickhouse.use-time-zone: UTC` on both apps' ClickHouse datasources. Verified: mirrored
   `feed_ts`/`loaded_at` now match PostgreSQL exactly (ms-truncated by `DateTime64(3)`).
4. **Missing CDI scope on the gRPC interceptor** — `@GlobalInterceptor` is not a scope;
   `@ApplicationScoped` added.
5. **Copier broke on deliberately-slim ClickHouse tables** — the marker copy did `SELECT *`
   from Postgres `static_feeds`, naming columns the ClickHouse schema intentionally omits
   (route/stop/trip counters, etags), so it failed with `NO_SUCH_COLUMN` and the revision
   marker never moved. Fixed in `ClickHouseCopy`: the INSERT column list is intersected with
   the target table's `system.columns` (cached per table, skipped columns logged once), with
   ResultSet indices carried explicitly so filtering cannot shift bindings. Verified by force
   re-mirroring `polish-trains`: 385,458 rows copied, marker moved, FINAL counts match
   Postgres exactly.
6. **Wrong property names in the datasource block** — `health.exclude` is actually
   `health-exclude` (`DataSourceBuildTimeConfig.healthExclude`), and per-datasource pool
   metrics live at `jdbc.metrics.enabled` (agroal), not datasource-level `metrics.enabled`.
   Verified: `/q/health` now lists only `<default>`; a ClickHouse outage cannot fail readiness.
7. **"Unrecognized configuration property" warnings on the named datasource** — false
   positives from Quarkus' unknown-property tracker: every property of a single-word named
   datasource was flagged ("it will be ignored") although the values bind and work — proven in
   prod mode with Dev Services off (datasource created, URL connected, `use-time-zone` alias
   applied, `health-exclude` honored, CH queries returning data). Quoting the key (the
   canonical `quarkus.datasource."name".*` form) did not help; a **dashed name does** (same
   reason `feed-poll-state` never warned). Renamed the datasource `clickhouse` → `click-house`
   (6 `@Agroal DataSource` injection sites + both `application.yaml` blocks); startup is now
   free of datasource warnings. The backend *parameter* value stays `clickhouse`.

Dual-write is now **on by default**: `gtfsynq.clickhouse.enabled: true` in store-app's
`application.yaml` and `GTFSYNQ_CLICKHOUSE_ENABLED:-true` in `docker-compose.yaml` (opt out
explicitly). The API still serves PostgreSQL unless `backend=clickhouse` is passed;
`GTFS_API_BACKEND` / `GTFS_API_SHADOW_READS` remain opt-in.

8. **Prod auth failure (Code 194, REQUIRED_PASSWORD)** — the `clickhouse-server:26.11` image
   restricts the `default` user to loopback unless a password is set, so container-to-
   container app connections were rejected while host-run dev apps (published port) worked.
   Reproduced locally from a client container, then fixed and verified end-to-end the
   documented way: setting `CLICKHOUSE_PASSWORD` on the container makes the image listen on
   all interfaces and accept the user from any host (clickhouse.com/docs/install/docker,
   "Listening for connections from other hosts"); compose passes the same variable to
   api-app/store-app, whose datasource blocks expand it. An earlier variant mounted a
   users.d override file instead — dropped because bind-mount permissions on the host
   (umask / home-directory traversal / SELinux) made the file unreadable inside the
   container and crash-looped the server. Also fixed both healthchecks: the image is
   shell-less, so the old `bash`/`CMD-SHELL` probes could never pass — they now use
   exec-form `clickhouse-client` with the password.
9. **Native image missing `clickhouse/schema.sql`** — Quarkus bundles no application
   resources by default (`NativeConfig.ResourcesConfig`: "By default, no resources are
   included"), so the store-app native binary crash-looped at startup with
   `NullPointerException: clickhouse/schema.sql missing` (JVM mode was unaffected because
   the jar carries the resource). Fixed with `quarkus.native.resources.includes:
   clickhouse/schema.sql` in store-app's `application.yaml`, plus hardening in
   `ClickHouseSchema`: a missing resource now throws `UncheckedIOException` (caught by the
   existing best-effort handler) instead of an NPE that killed startup.

First parity results (dev data: 3 feeds, 720K stops, 2.1M trips, 25K routes, 1.76M history rows):

- `stops`, `routes`, `trips`, `feeds`: **byte-identical responses** on both backends, totals
  included (25,173 routes; 2,133,565 trips).
- `overview`: static counts identical; health sub-objects differed only because the
  bookkeeping backfill had not run yet at measurement time.
- First latency data point, `GET /api/static/stops?size=25` (avg of 5, single dev machine,
  directional only): **PostgreSQL ~215 ms vs ClickHouse ~43 ms (~5x)** on a paged list over
  720K stops.

Scale note (production ~1B history rows, 50M+ live updates): the JDBC row-copier is a dev
backfill tool only. A production-scale backfill should use ClickHouse's `postgresql` table
function (server-side pull) or native bulk formats; the steady-state dual-write path is
batched (10K-row inserts) and unaffected.

Note on the "unified stack" blog post (clickhouse.com/blog/postgres-clickhouse-oss): its
split-writes pattern is what the dual-write implements, and its CDC variant (PeerDB) could
replace the tee later — but CDC would replicate Postgres's delete-then-insert derived-table
pattern into ClickHouse as mutations, while the tee writes ClickHouse-native semantics
(ReplacingMergeTree versions, TTLs) directly.

## Workload summary

- **Workload**: mixed OLTP + OLAP. GTFS-Realtime polling (60 s cadence per feed, 15+ European
  feeds) → Kafka → `store-app` batch consumer → TimescaleDB; `api-app` serves station boards,
  a live map and live filters over current state plus static GTFS schedule data.
- **Latency target**: `api-app` datasource has a 15 s `statement_timeout`; the live map and
  station board already hit it before derived tables were introduced (map marker query ~20 s at
  3M hot trips, station board 13.46 s against a ~56M-row descriptor history — see
  `V20261206_02__trip_latest_stop.sql`, `V20261228_01__trip_live_key.sql`).
- **Data shape**:
  - `rt_stop_time_updates_ht` — append-only hypertable, 1-day chunks, compressed after 1 day,
    30-day retention. `V20261209_01__history_retention.sql` states **nothing reads this table
    today**; it is history kept for later analytics.
  - `rt_trip_updates_meta` — descriptor history, ~56M rows in production.
  - Hot current-state tables (`rt_trip_updates_hot`, `rt_stop_time_updates_hot`,
    `rt_trip_latest_stop`, `rt_trip_live_key`) — ~3M hot trips, maintained by upserts at write
    time, pruned after 1 h, cascade deletes.
  - Static GTFS tables (`static_stops`, `static_routes`, `static_trips`, `static_stop_times`,
    …) — one current revision per feed, replaced wholesale on redelivery; one feed's static zip
    is 464 MB.
- **Primary query patterns**: point lookups per stop/trip on current state; multi-branch joins
  between static dimension tables and realtime current-state tables (8-branch `UNION` in
  `GtfsQueryRepository`); trigram filters on route/stop names; append-only history that no query
  touches yet.
- **Operational constraints**: `store-app` is the only writer; Flyway owns the schema; the
  TimescaleDB image is `timescale/timescaledb:2.32.3-pg18`; Kafka 4.4 is already in the stack.

## Key decisions

1. **The hot path is not the target.** Station board and live map are current-state point
   lookups; they were fixed with write-time derived tables in Postgres. ClickHouse's strengths
   (columnar scans, aggregates over history) do not apply there. **derived**
2. **The history table is the target.** `rt_stop_time_updates_ht` is append-only, unread, and
   retained for exactly the analytics ClickHouse exists for. It is the lowest-risk A/B candidate.
   **derived**
3. **Current-state tables are the wrong fit for ClickHouse.** ~3M hot rows with per-poll upserts,
   1 h retention and cascade deletes is mutable-state OLTP; ClickHouse would need
   `ReplacingMergeTree` + `FINAL`/`argMax` and would trade Postgres's indexed point lookups for
   merge pressure. Per `decision-late-arriving-upserts.md`, append + latest-state logic fits event
   streams, not this. **official/derived**
4. **Kafka already exists**, so a second consumer (or ClickHouse Kafka engine + materialized
   view) is the natural dual-ingest path — no new broker needed. Per
   `decision-ingestion-strategy.md`, Kafka engine + MV is the derived recommendation when
   decoupling/replay matter. **derived**

## Options compared

| Option | Hot path (board/map) | History analytics | Static data | Risk | Verdict |
|---|---|---|---|---|---|
| A. Pure ClickHouse (replace Postgres) | Likely **slower** (point lookups, upserts) | Much faster | Awkward (revision swaps = mutations) | High | Not recommended |
| B. ClickHouse via Postgres extension (`pg_clickhouse` FDW) | Unchanged (still Postgres) | Faster, but cross-store joins pull data through Postgres | Stays in Postgres | Medium (custom image, 0.x maturity, limited pushdown) | Watch item; poor fit for joins |
| C. Dual-ingest sidecar (Postgres = system of record, ClickHouse = history/analytics) | Unchanged | Much faster | Stays in Postgres, optionally mirrored as dictionary | Low | **Recommended first A/B** |

## Recommendations

### 1. A/B test: mirror `rt_stop_time_updates_ht` into ClickHouse (dual-ingest)

**What**
Add a ClickHouse node (single container next to `timescaledb` in `docker-compose.dev.yaml`) and
feed it the same stop-time-update stream `store-app` already consumes from Kafka — either a
second consumer group in `store-app` or a ClickHouse Kafka-engine table + incremental
materialized view. Target table mirrors the hypertable:

```sql
CREATE TABLE rt_stop_time_updates (
    trip_update_id Int64,
    feed_id LowCardinality(String),
    feed_ts DateTime64(3),
    stop_sequence Int32,
    stop_id String,
    arrival_delay Int32,
    departure_delay Int32,
    delay_seconds Int32,
    effective_arrival_time DateTime64(3),
    -- …the rest of the hypertable columns
) ENGINE = MergeTree
ORDER BY (feed_id, feed_ts, trip_update_id)
TTL feed_ts + INTERVAL 30 DAY;
```

**Why**
The table is append-only, nothing reads it in Postgres today, and its retention/compression
story maps 1:1 onto ClickHouse primitives (TTL instead of a TimescaleDB retention policy,
column codecs instead of chunk compression). Zero risk to existing queries; immediate
analytics capability over 30 days of history. Per `insert-mutation-avoid-update` and
`decision-late-arriving-upserts.md`, append-only streams are ClickHouse's home turf.

**How**
- ORDER BY leads with the columns queries filter on (`feed_id`, `feed_ts`) per
  `schema-pk-prioritize-filters` / `schema-pk-filter-on-orderby`.
- `LowCardinality(String)` for `feed_id` (a handful of feeds) per `schema-types-lowcardinality`.
- Batch inserts at 10K–100K rows per `insert-batch-size`; the store-app batch consumer already
  buffers, so prefer direct batched inserts; fall back to `async_insert` for small per-feed
  batches per `insert-async-small-batches`.
- No partitioning initially (`schema-partition-start-without`); TTL handles lifecycle
  (`schema-partition-lifecycle`).

**Category**
derived (design follows from official docs; the fit-for-this-workload judgement is derived)

**Confidence**
high for the design, medium for the payoff (must be measured — see validation)

**Source**
- https://clickhouse.com/docs/best-practices/selecting-an-insert-strategy
- https://clickhouse.com/docs/en/guides/replacing-merge-tree (contrast: what we avoid)
- https://clickhouse.com/docs/materialized-view/incremental-materialized-view
- rules: `insert-batch-size`, `insert-async-small-batches`, `schema-pk-prioritize-filters`,
  `schema-types-lowcardinality`, `schema-partition-start-without`, `schema-partition-lifecycle`

**Validation**
Run the same aggregate on both stores and compare (see A/B plan below).

### 2. Expected speed improvements (to be confirmed by the A/B)

| Query class | Today (TimescaleDB) | ClickHouse expectation | Category |
|---|---|---|---|
| Delay percentiles per route/stop/feed over 7–30 days (p50/p95/p99) | Row-store scan + aggregate over compressed chunks | **10–100× faster**; columnar scan reads only the delay columns | field (heuristic; official docs claim order-of-magnitude gains for analytical scans, exact factor is workload-dependent) |
| Storage of the same history | Compressed hypertable chunks | Typically **5–10× smaller** with LZ4/ZSTD column codecs | field |
| Ingest of the append-only stream | Batch COPY into hypertable | Comparable or better at 10K–100K-row batches; watch part counts | derived |
| Station board / live map (current state) | Indexed point lookups + derived tables | **No improvement expected** — wrong tool for point lookups | derived |
| Static `stop_times` scans (e.g. all trips serving a stop across a day) | Partitioned table + indexes | Fast columnar scans if mirrored; but per-stop point lookups stay better in Postgres | derived |

The honest headline: **ClickHouse wins where GTFSynq currently has no fast answer at all
(history analytics), not where it already fixed its slow queries (the hot path).**

### 3. Enrichment: static dimensions as dictionaries, not runtime joins

**What**
If history analytics need stop names, route names or agencies, load the small static tables
(`static_stops`, `static_routes`, `static_agency`) into ClickHouse **dictionaries** (or
`LowCardinality` dimension tables) instead of joining across stores.

**Why**
Per `decision-join-enrichment.md`: small, slowly changing lookup tables used in many queries →
dictionary. Cross-store joins (Postgres static × ClickHouse history) would pull rows through
the application — the exact pattern that made the station board slow.

**Category**
official (dictionaries) / derived (apply here)

**Confidence**
high

**Source**
- https://clickhouse.com/docs/en/sql-reference/dictionaries
- https://clickhouse.com/docs/best-practices/minimize-optimize-joins
- rule: `query-join-consider-alternatives`

**Validation**
Compare a dictionary lookup vs a runtime JOIN on the same query with `EXPLAIN`.

### 4. Option B (pg_clickhouse extension) — keep as a watch item

**What**
`pg_clickhouse` is a Postgres foreign-data wrapper that lets SQL in Postgres query ClickHouse
tables, with query pushdown and TLS (PGXN, 0.x releases, PG 13+).

**Why not now**
- The stack runs `timescale/timescaledb:2.32.3-pg18`; the extension is not in that image, so it
  means building and operating a custom Postgres image.
- Pushdown covers scans/aggregates on the foreign table; joins between local Postgres tables
  and ClickHouse foreign tables are not pushed down — data flows through Postgres, which is the
  slow pattern this project already paid for once.
- 0.x maturity on the one database every app depends on.

**When it makes sense**
Ad-hoc analytics from `psql`/Grafana against ClickHouse history without adding a second
datasource to `api-app`. Revisit once the sidecar in recommendation 1 proves the payoff.

**Category**
field (maturity and image concerns are situational)

**Confidence**
medium

**Source**
- https://pgxn.org/dist/pg_clickhouse/
- https://clickhouse.com/docs/en/integrations/postgresql (ClickHouse-side Postgres integration,
  the reverse direction)

**Validation**
If trialled: run a cross-store join and check `EXPLAIN (VERBOSE)` for what actually pushes down.

### 5. Option A (pure ClickHouse) — rejected for the hot path

**What**
Move ingestion and all queries to ClickHouse, demoting Postgres.

**Why not**
- Hot current-state tables are mutable state with upserts, 1 h retention and cascade deletes;
  ClickHouse would need `ReplacingMergeTree` with `FINAL` or `argMax` grouping, and frequent
  small upserts create part pressure (`insert-mutation-avoid-update`,
  `decision-late-arriving-upserts.md`).
- Static feed revision swap (replace one feed's slice wholesale) is a delete+bulk-insert
  mutation pattern.
- The api-app query shapes are point lookups and multi-branch joins against current state —
  Postgres with the derived tables now serves them within the 15 s timeout.

**Category**
derived

**Confidence**
high

**Source**
- https://clickhouse.com/docs/en/guides/replacing-merge-tree
- rules: `insert-mutation-avoid-update`, `insert-mutation-avoid-delete`,
  `decision-late-arriving-upserts.md`

## Proposed A/B plan (next step)

1. Add a ClickHouse container to `docker-compose.dev.yaml` (no changes to store-app yet).
2. Dual-write only `rt_stop_time_updates` (recommendation 1) from the store-app Kafka consumer,
   behind a config flag so Postgres remains the system of record.
3. Benchmark set, run against both stores on the same data window:
   - p50/p95/p99 `arrival_delay` per `feed_id`, per route (via trip descriptor), over 7 and 30 days;
   - delay distribution per stop for one large feed;
   - updates per feed per hour (ingest-rate cross-check);
   - `SELECT count()` full-history scan as a raw throughput baseline.
4. Record: query latency (p50/p95 over repeated runs), rows read (`EXPLAIN`), storage size on
   disk, insert lag and part count (`system.parts`).
5. Decide from measurements: keep the sidecar for analytics, extend it to static dimensions as
   dictionaries, or stop.

Success criterion: history aggregates at least 10× faster than the equivalent TimescaleDB query
with identical results, at acceptable ingest lag — otherwise the operational cost of a second
store is not justified.
