# ClickHouse evaluation for GTFSynq

> **Historical record.** ClickHouse was fully ripped out of the codebase on 2026-12-29
> (app code, A/B routing, compose services, build deps, infra) after the benchmarks below
> showed it only won the heavy static list views while costing a second system. The chosen
> direction is plain TimescaleDB with materialized read models maintained at write time -
> see "Final direction" below, where the materialized model beats every ClickHouse number
> measured here. Everything above is kept as the evidence trail.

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
10. **Duplicate counting on static reads (missing `FINAL`)** — the static and bookkeeping
    tables are ReplacingMergeTree, which dedups only at merge time, but the reads filtered to
    the current revision without `FINAL`. Re-copying a revision (a restart between the table
    copies and the marker write, or the unconditional bookkeeping backfill at every startup)
    inserts byte-identical rows with the same version, and both copies matched the revision
    filter, so counts inflated until background merges collapsed them (observed: stops
    +12,366, trips +18,656; routes had already merged and read correct — visibility was pure
    merge timing). Fixed by adding `FINAL` to every ReplacingMergeTree read in
    `ClickHouseQueryRepository` (~50 sites; the plain-MergeTree tables — violations,
    clusters, aliases, history — correctly untouched). Verified: overview totals now match
    Postgres exactly, every edited query shape executes, and the latency win is retained
    (numbers below).

First parity results (dev data: 3 feeds, 720K stops, 2.1M trips, 25K routes, 1.76M history rows):

- `stops`, `routes`, `trips`, `feeds`: **byte-identical responses** on both backends, totals
  included (25,173 routes; 2,133,565 trips).
- `overview`: static counts identical; health sub-objects differed only because the
  bookkeeping backfill had not run yet at measurement time.
- First latency data point, `GET /api/static/stops?size=25` (avg of 5, single dev machine,
  directional only): **PostgreSQL ~215 ms vs ClickHouse ~43 ms (~5x)** on a paged list over
  720K stops.

Latency re-measured after the `FINAL` fix (item 10; JVM dev api-app, avg of 5, same machine):
`GET /api/static/stops?size=25` **PostgreSQL ~202 ms vs ClickHouse ~29 ms (~7x)** and
`GET /api/static/trips?size=25` **~483 ms vs ~57 ms (~8x)**. While unmerged duplicate parts
are present, `FINAL` pays the dedup at query time (~65 ms on stops); once background merges
(or `OPTIMIZE TABLE ... FINAL`) collapse them it returns to ~29 ms, so the steady-state win
is unaffected.

Full benchmark of every `QueryBackend` method (2026-12-29 evening; dev JVM api-app, direct
repository calls through a pool-of-one DataSource, warm-up round + 5 timed rounds alternating
backends; dev data: 3 static feeds, 720K stops, 2.1M trips, 45M stop_times, 719K clusters,
~15 realtime feeds with 87-109K live trip updates at measurement time - the ingest-app was
running, so live counts drift between the two backends' calls; every method returned identical
result counts on both backends except where noted). Scripts: `/tmp/bench/BenchAll.java`
(query level), `/tmp/bench/GrpcBench.java` (gRPC facade), `/tmp/bench/rest-bench.sh` (REST).

| Method | PostgreSQL avg | ClickHouse avg | Faster |
|---|---|---|---|
| `overview()` (cache-defeated) | 24 ms | 86 ms | PG 3.6x |
| `feedIds()` | 1 ms | 16 ms | PG 16x |
| `staticFeeds(0,25)` | 8 ms | 55 ms | PG 7x |
| `staticFeeds(includeRealtime)` | 8 ms | 80 ms | PG 10x |
| `agencyNames(all / gtfs-de)` | 2 / 3 ms | 11 / 11 ms | PG 4-5x |
| `routes` page / filtered | 11 / 11 ms | 13 / 12 ms | tie |
| `stops` page | 201 ms | 26 ms | CH 7.7x |
| `stops` search / deep page | 76 / 203 ms | 34 / 27 ms | CH 2.2x / 7.5x |
| `stopClusters` page | 1118 ms | 204 ms | CH 5.5x |
| `stopClusters` stationLevel | 6097 ms | 549 ms | CH 11x |
| `stopClusters` filtered | 40 ms | 274 ms | PG 6.9x |
| `trips` page / filtered | 461 / 610 ms | 34 / 30 ms | CH 14-20x |
| `liveTripUpdates` page+total | 11 ms | 134 ms | PG 12x |
| `liveTripUpdates` feedId=gtfs-de | 10 ms | 317 ms | PG 32x |
| `liveTripUpdate(id)` | 4 ms | 66 ms | PG 16x |
| `liveTripMarkers()` | 610 ms | 1553 ms | PG 2.5x |
| `liveStopTimeUpdates(id)` | 4 ms | 32 ms | PG 8x |
| `stationBoard` ARRIVALS / DEPARTURES | 27 / 25 ms | 684 / 666 ms | PG 25-27x |

The gRPC facade (what the console actually calls, `backend` metadata header) shows the same
pattern with transport overhead added: `ListStops` 201 vs 36 ms, `ListTrips` 482 vs 55 ms,
`ListStopClusters` 1142 vs 369 ms, stationLevel 6253 vs 759 ms, `ListTripUpdates` 31 vs 283 ms,
`GetStationBoard` 36 vs 1127 ms. The marker RPCs are served from the `MarkerSnapshot` cache, so
console-perceived marker latency is identical on both backends (`ListTripMarkers` 43 vs 42 ms,
`WatchTripMarkers` first message 40 vs 43 ms for ~17K markers) - the backend only matters for
the background refresh query cost above.

Reading: ClickHouse wins the static analytical scans decisively (columnar over 720K stops /
2.1M trips / 719K clusters) but PostgreSQL wins every live path and every small lookup at dev
scale. Two scaling signals measured directly: the ClickHouse live queries degrade roughly
linearly with hot-table growth (filtered live query 29 ms at 7.7K live rows -> 317 ms at 31K;
markers 197 ms -> 1553 ms at 87K) because they full-scan the hot tables with FINAL, while
PostgreSQL stays flat on its indexes and store-app-materialized `rt_trip_latest_stop` /
`rt_trip_terminal_stop` tables; and the station-board gap fill filters `static_stop_times`
(45M rows) by `(feed_id, stop_id)`, which is not its sorting key `(feed_id, trip_id,
stop_sequence)`, so it full-scans with FINAL. Both need schema work (hot-table sorting keys or
projections matching the live query patterns; a stop-keyed projection or materialized view for
the gap fill; possibly ClickHouse-side materialization of the reached/terminal stop state the
way store-app does for Postgres) before any production conclusion about the live paths. The
earlier small-data marker win (CH 197 vs PG 354 ms at 7.7K live rows) reversed as data grew -
small-dev-scale results do not extrapolate.

11. **Merge tables never reached ClickHouse** — `ClickHouseMergeMirror` existed and was wired
    into the merge service, but the merge is digest-debounced and no run had happened since
    the mirror was added, and the startup backfill covered only the static and bookkeeping
    mirrors - so `stop_clusters` / `static_stop_aliases` / `stop_merge_state` stayed empty and
    the cluster views and station boards returned empty on `backend=clickhouse`. Fixed with
    `ClickHouseMergeMirror.backfillIfStale()`, called from `ClickHouseSchema`'s backfill
    thread: it compares `max(merged_at)` on both sides (with a one-second tolerance for
    `DateTime64(3)` truncation) and runs the existing staging + `EXCHANGE TABLES` mirror when
    Postgres is newer. Verified: 718,961 clusters / 720,264 aliases / 3 state rows mirrored,
    counts and `is_canonical` distribution identical to Postgres, cluster pages byte-identical
    on both backends (totals included), station boards answer identically.
12. **api-app tests did not compile** — `MarkerSnapshot` / `GtfsQueryGrpcService` took the
    concrete `GtfsQueryRepository` before the A/B router existed and `BackendRouter` after it,
    so the two grpc test classes passed a `CountingRepository` where a router is expected.
    Fixed by building a real `BackendRouter` around the fakes (counting Postgres fake plus an
    empty ClickHouse fake, no request context, shadow reads off) and moving the marker tests
    to the per-backend API (`current(Backend)`, `refresh(Backend)`, `watch(Backend, ...)`).
    All 57 api-app tests pass.
13. **`overview.lastTripUpdateAt` was the epoch instead of `null`** when the hot table is
    empty (ClickHouse `max()` over zero rows returns the type default). Fixed with
    `maxOrNull(last_seen_at)`; verified `null` on both backends.

Scale note (production ~1B history rows, 50M+ live updates): the JDBC row-copier is a dev
backfill tool only. A production-scale backfill should use ClickHouse's `postgresql` table
function (server-side pull) or native bulk formats; the steady-state dual-write path is
batched (10K-row inserts) and unaffected.

Note on the "unified stack" blog post (clickhouse.com/blog/postgres-clickhouse-oss): its
split-writes pattern is what the dual-write implements, and its CDC variant (PeerDB) could
replace the tee later — but CDC would replicate Postgres's delete-then-insert derived-table
pattern into ClickHouse as mutations, while the tee writes ClickHouse-native semantics
(ReplacingMergeTree versions, TTLs) directly.

## Full-dataset benchmark (all token-free feeds, 2026-12-29 late evening)

Re-ran the complete suite (BenchAll query-level, GrpcBench gRPC, rest-bench.sh REST, same
scripts and methodology as above) once every accessible feed was ingested: **21 static feeds,
1,155,932 stops, 124.9M stop_times (PG) / 125.2M raw (CH), 47,830 routes, 5,450,464 trips,
1,135,264 stop clusters, ~92-131K live trip updates** (ingest-app kept polling during the run,
so live counts drift between the two backends' calls - expected, not a parity bug). Dataset
counts at benchmark start: PG 21 feeds / 1,155,932 stops / 124,852,597 stop_times / 1,135,264
clusters / 123,945 live trips; CH 21 / 1,156,008 / 125,151,169 / 1,135,264 / 102,220 (CH raw
counts run slightly ahead because old revisions are retained until merge; the revision-filtered
queries both backends serve are unaffected).

Query level (direct repository calls, pool-of-one DataSource, warm-up + 5 timed rounds
alternating backends; overview cache-defeated with 11 s sleeps):

| Method | PostgreSQL avg | ClickHouse avg | Faster |
|---|---|---|---|
| `overview()` (cache-defeated) | 514 ms | 625 ms | PG 1.2x |
| `feedIds()` | 34 ms | 37 ms | tie |
| `staticFeeds(0,25)` / incl. realtime | 36 / 25 ms | 197 / 173 ms | PG 5-7x |
| `agencyNames(all / gtfs-de)` | 9 / 5 ms | 34 / 24 ms | PG 3-5x |
| `routes` page / filtered | 46 / 32 ms | 56 / 73 ms | PG 1.2-2.3x |
| `stops` page | 697 ms | 198 ms | CH 3.5x |
| `stops` search / deep page | 242 / 579 ms | 223 / 201 ms | CH 1.1x / 2.9x |
| `stopClusters` page | 4628 ms | 1928 ms | CH 2.4x |
| `stopClusters` stationLevel | 28516 ms | 3742 ms | CH 7.6x |
| `stopClusters` filtered | 585 ms | 1446 ms | PG 2.5x |
| `trips` page / filtered | 3328 / 1658 ms | 853 / 319 ms | CH 3.9x / 5.2x |
| `liveTripUpdates` page+total | 84 ms | 2422 ms | PG 29x |
| `liveTripUpdates` feedId=gtfs-de | 101 ms | 2159 ms | PG 21x |
| `liveTripUpdate(id)` | 53 ms | 1643 ms | PG 31x |
| `liveTripMarkers()` | 3904 ms | 24124 ms | PG 6.2x |
| `liveStopTimeUpdates(id)` | 48 ms | 229 ms | PG 4.8x |
| `stationBoard` ARRIVALS / DEPARTURES | 183 / 162 ms | 4176 / 3879 ms | PG 23-24x |

Result-count parity held on every static method (identical totals on both backends). Live
methods differ only by ingestion drift between the alternating calls.

gRPC facade (`backend` metadata header, what the console calls):

| RPC | PostgreSQL avg | ClickHouse avg | Faster |
|---|---|---|---|
| `GetOverview` (cache-defeated) | 358 ms | 1024 ms | PG 2.9x |
| `ListFeedIds` | 101 ms | 102 ms | tie |
| `ListAgencyNames` (all / gtfs-de) | 48 / 38 ms | 80 / 67 ms | PG 1.7x |
| `ListStaticFeeds` | 72 ms | 210 ms | PG 2.9x |
| `ListRoutes` | 107 ms | 137 ms | PG 1.3x |
| `ListStops` / search | 1074 / 424 ms | 506 / 669 ms | CH 2.1x / PG 1.6x |
| `ListStopClusters` | 5320 ms | 2927 ms | CH 1.8x |
| `ListStopClusters` stationLevel | **FAILED (statement timeout)** - pre-fix | 5665-8638 ms (one-off) | CH only |
| `ListTrips` | 3791 ms | 1322 ms | CH 2.9x |
| `ListTripUpdates` | 135 ms | 4274 ms | PG 32x |
| `GetTripUpdate` | 60 ms | 1687 ms | PG 28x |
| `ListTripMarkers` (snapshot cache) | 297 ms | 250 ms | tie (cache) |
| `WatchTripMarkers` first message | 199 ms | 221 ms | tie (cache) |
| `ListStopTimeUpdates` | 66 ms | 351 ms | PG 5.3x |
| `GetStationBoard` | 191 ms | 5347 ms | PG 28x |

REST (`backend` query parameter, 5 alternating rounds; HTTP status verified separately):

| Endpoint | PostgreSQL avg | ClickHouse avg | Faster |
|---|---|---|---|
| `/api/feeds` | 150 ms | 68 ms | CH 2.2x |
| `/api/static/feeds` | 76 ms | 257 ms | PG 3.4x |
| `/api/static/routes` | 108 ms | 172 ms | PG 1.6x |
| `/api/static/stops` | 1112 ms | 451 ms | CH 2.5x |
| `/api/static/stops` search | 405 ms | 569 ms | PG 1.4x |
| `/api/static/trips` | 3414 ms | 1001 ms | CH 3.4x |
| `/api/static/stops/clusters` | 5220 ms | 3213 ms | CH 1.6x |
| `/api/static/stops/clusters?stationLevel=true` | **HTTP 500** (29 s) - pre-fix | 5263 ms (200) | CH only |
| `/api/rt/trip-updates` | 135 ms | 2944 ms | PG 22x |
| `/api/rt/trip-updates` filtered | 265 ms | 3251 ms | PG 12x |
| `/api/rt/trip-updates/{id}/stop-time-updates` | 77 ms | 471 ms | PG 6.1x |
| `/api/rt/station-board` | 171 ms | 6092 ms | PG 36x |
| `/api/overview` (cache-defeated) | 333-477 ms | 1041-2335 ms | PG 3-5x |

All endpoints return HTTP 200 with identical payloads on both backends **except
`stationLevel=true` clusters on PostgreSQL, which returns HTTP 500** (gRPC: `INTERNAL:
canceling statement due to statement timeout`).

Findings at full scale (measured before the stationLevel fix below):

1. **The station-level cluster view is broken on PostgreSQL through the real app.** The query
   needs ~28.5 s (direct JDBC, no timeout) but api-app's datasource sets
   `statement_timeout=15000` (application.yaml), so every app-mediated call - REST or gRPC -
   is cancelled. At the earlier 719K-cluster scale it took 6.1 s and passed; at 1.14M clusters
   / 466K station-level rows it no longer fits. ClickHouse serves the same view in 3.7 s
   (direct) / 5.7-8.6 s (via gRPC) / 5.3 s (REST), HTTP 200. This is the first endpoint where
   ClickHouse is not just faster but the only working backend at full scale.
2. **Both backends slowed on the static scans, CH more in relative terms but still ahead in
   absolute terms.** Scaling from the partial-data run (3 feeds) to full data (21 feeds):
   stops page PG 201->697 ms (3.5x) vs CH 26->198 ms (7.6x), ratio 7.7x->3.5x; trips page PG
   461->3328 ms (7.2x) vs CH 34->853 ms (25x), ratio 13.6x->3.9x; clusters page PG
   1118->4628 ms (4.1x) vs CH 204->1928 ms (9.5x), ratio 5.5x->2.4x. CH's `FINAL` reads pay
   dedup at query time over unmerged parts, so its growth outpaces PG's indexed scans as data
   volume rises - the wins narrow but do not invert. The exception is stationLevel clusters,
   where PG degraded 6.1 s -> 28.5 s and crossed the app's 15 s statement timeout (finding 1)
   while CH stayed 7.6x ahead (549 ms -> 3.7 s).
3. **The CH live-path degradation predicted at small scale is now severe and confirmed
   linear**: liveTripUpdates filtered 317 ms @ 31K rows -> 2159 ms @ 54K; markers 1553 ms @
   87K -> 24124 ms @ 32K markers (the marker query joins the hot tables, so it degrades with
   both). PostgreSQL stays flat (84-135 ms) on its indexes and derived tables. The marker
   *console* latency is unaffected on both backends because `MarkerSnapshot` serves it from
   cache (297 vs 250 ms) - but the CH background refresh now costs ~24 s per cycle, which will
   starve the snapshot refresh interval.
4. **Station board on CH degraded 684 ms -> 4176 ms** as static_stop_times grew 45M -> 125M
   rows - the known gap-fill full scan (filter on `(feed_id, stop_id)` vs sorting key
   `(feed_id, trip_id, stop_sequence)`) scales with the static table, exactly as flagged.
5. Small lookups (`feedIds`, `agencyNames`, `staticFeeds`, point lookups) remain PG wins at
   every scale - CH pays per-query overhead (~30-200 ms floor) that PG does not.

Conclusion for the A/B: at full data scale ClickHouse is the better backend for the heavy
static/analytical views (clusters, station-level clusters - where PG now fails outright -
trips, stops) and PostgreSQL remains the better backend for every live path (trip updates,
markers refresh, station board) and small lookups. The live-path gaps need the schema work
already flagged (hot-table sorting keys/projections, stop-keyed gap-fill projection) before
ClickHouse can take those views; the stationLevel timeout failure on PG needs either a query
fix/index or a higher timeout regardless of backend choice.

### Station-level clusters fix (2026-12-29, after the benchmark above)

The stationLevel failure on PostgreSQL is fixed in `GtfsQueryRepository.stopClusters` by
rewriting the folded query, not by raising the timeout. Root cause: the fold joined the
aggregate's output, where `canonical_feed` had been cast to text, so the planner had no
column statistics and estimated the joins at 32M rows against 1.1M actual - spilling hash
joins (4 batches) and the DISTINCT ON sort (59 MB) to disk, twice (page + count). The rewrite
moves the `static_stops` / parent-alias joins inside the aggregate so every join sits on
base-table columns with real statistics (estimates now within 2% of actual), and the count
takes `count(DISTINCT display_uid)` over the filtered aggregate, skipping the dedup sort.
Filters still apply after the aggregate and before the fold, so semantics are unchanged.

Verified before editing: identical counts and byte-identical pages between old and new SQL
across six filter combinations (none, feedId, search, memberCount, feedCount, combined).
Verified after: REST `stationLevel=true` returns HTTP 200 in ~5.5 s on PostgreSQL (was 500
after ~29 s) with payloads byte-identical to ClickHouse (totals 466,436 unfiltered, 51,156
feedId=entur, 25,038 search=berg - all matching the SQL equivalence runs); the gRPC
`ListStopClusters` stationLevel call answers in 5.3-7.6 s (was INTERNAL statement timeout).
All 57 api-app tests pass; lathe verify_change clean. ClickHouse remains faster on this view
(~0.9-1.3 s), but PostgreSQL now serves it within the 15 s statement timeout.

### Hypercore (TimescaleDB columnstore) evaluated and rejected (2026-12-29)

Tested whether TimescaleDB's hypercore columnstore could replace ClickHouse and keep
everything in one system. Method: single-chunk hypertable copies of `static_stops`
(1.16M rows), `static_trips` (5.45M) and `stop_clusters` (1.14M) with segmentby/orderby
matched to the query patterns, converted with `convert_to_columnstore`, then the
repository's actual query shapes run alternating rowstore vs columnstore (warm-up + 5
rounds, EXPLAIN ANALYZE, direct psql on the dev instance, full dataset).

| Query | Rowstore avg | Columnstore avg | Winner |
|---|---|---|---|
| stops count / trips count | 30 / 74 ms | 26 / 69 ms | tie |
| stops page | 334 ms | 483 ms | row 1.4x |
| stops search count / page | 38 / 70 ms | 255 / 680 ms | row 7-10x |
| trips page | 1 ms | 5 ms | row 5x |
| clusters count / page | 712 / 1438 ms | 1826 / 2704 ms | row 2-2.6x |
| stationLevel count / page | 2320 / 3188 ms | 2851 / 3724 ms | row 1.2x |

Compression was real (17-19x smaller), but **columnstore lost or tied on every query
shape**. The reason is structural: this workload's queries are index-driven, and
columnstore chunks cannot use the rowstore indexes — the trigram GIN index on
`(stop_id || ' ' || stop_name)` (search 7-10x faster rowstore), the `stop_clusters`
pkey enabling an index-ordered merge join + ordered GroupAggregate (clusters 2-2.6x
faster rowstore), and index-ordered `LIMIT 25` (trips page 1 ms vs 5 ms). Columnstore
only ties on plain `count(*)` scans. Caveat: segmentby/orderby were matched to the
query patterns but not exhaustively tuned; the index-loss problem is not tunable away.

Also note the license: hypercore ships only in TimescaleDB's Community Edition under
the **Timescale License (source-available, not open source)** — free for self-hosted
use, but not OSI-approved, unlike PeerDB's AGPL-3.0 which is compatible with this
repo's own AGPL-3.0 license.

Conclusion: hypercore is not a substitute for ClickHouse on this workload. The best
PostgreSQL-side strategy remains rowstore + query rewrites + targeted indexes (as the
stationLevel fix showed); ClickHouse remains the answer for the heavy static views if
they justify a second system. Benchmark scripts and raw numbers preserved in the
session scratchpad (`hypercore-bench-results.md`); benchmark tables dropped after
measurement.

### Final direction: plain TimescaleDB + materialized read models (2026-12-29)

ClickHouse dual-write reverted to opt-in (`gtfsynq.clickhouse.enabled: false` in
store-app; code retained). The data-model question was then settled by prototype:
materialized read models maintained at write time - the pattern store-app already uses
for live tables (`rt_trip_latest_stop` etc.) - beat every alternative measured,
including ClickHouse. Simulated as rowstore tables with an index on
`(stop_name, stop_uid)`, full dataset, same methodology as above:

| Query | Current query-time aggregate | Materialized read model | Speedup |
|---|---|---|---|
| clusters count | 956 ms | 28 ms | 34x |
| clusters page | 1355 ms | <1 ms | >1000x |
| stationLevel count | 2188 ms | 19 ms | 115x |
| stationLevel page | 2840 ms | <1 ms | >1000x |

The station-level view - broken on PostgreSQL before the query fix (28.5 s vs the 15 s
timeout), 5.5 s after it, 0.9-1.3 s on ClickHouse - becomes sub-millisecond. The proposed
model change (not yet implemented): store-app's merge service maintains `member_count`
on `stop_clusters` and a `stop_stations` table (one row per station-level fold) at merge
time via a Flyway migration, and `GtfsQueryRepository.stopClusters` reduces to
single-table indexed scans - smaller queries, no query-time joins or folds. Hypercore
remains optional for the append-only history hypertable (`rt_stop_time_updates_ht`,
nothing reads it) purely for its 17-19x disk compression, not for query speed.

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
