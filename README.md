<div align="center">
  <h1>GTFSynq</h1>

  <img alt="Quarkus" src="https://img.shields.io/badge/quarkus-%234695EB.svg?style=for-the-badge&logo=quarkus&logoColor=white" />
  <img alt="Java" src="https://img.shields.io/badge/java-%23ED8B00.svg?style=for-the-badge&logo=openjdk&logoColor=white" />
  <img alt="Gradle" src="https://img.shields.io/badge/gradle-02303A.svg?style=for-the-badge&logo=gradle" />
  <img alt="TimescaleDB" src="https://img.shields.io/badge/timescaledb-36764?style=for-the-badge&logo=Timescale&logoColor=black&color=%23E6EE8A" />
  <img alt="Apache Kafka" src="https://img.shields.io/badge/Apache%20Kafka-000?style=for-the-badge&logo=apachekafka" />
  <img alt="Zed" src="https://img.shields.io/badge/zed-084CCF.svg?style=for-the-badge&logo=zedindustries&logoColor=white" />
</div>

<br />

> **🎓 Educational Project**: GTFSynq is an educational project to explore modern Java, Quarkus, time-series databases, and real-time data processing. It's functional, but not all features are implemented yet, and the code may not always follow production-grade patterns or performance optimizations.

GTFSynq is a modern Quarkus transit data platform for ingesting, processing, storing, and analyzing **GTFS-RT (General Transit Feed Specification - Real-Time)** feeds and **GTFS CSV** static feed data

<div align="center">
  <img src="docs/images/live-updates.webp" alt="GTFSynq console on the Live Trip Updates page: a clustered map of every trip with a reported position, the live trip table below it, and the detail pane with the selected trip's route map above its stop timeline" width="100%" />
  <p><em>The Live Trip Updates page: every trip with a reported position on the overview map, the live table below it, and the selected trip's map and stop timeline in the detail pane</em></p>
</div>

It is built with **Gradle**, runs on **Java 25**, and is designed to work with **Kafka** and **TimescaleDB** for real-time transit data processing and time-series storage

## Features

- **Real-time processing**: Ingest and process GTFS-RT feeds with low latency
- **Static feed ingestion**: Download GTFS static (CSV) archives, store them in S3-compatible object storage, and publish an ingestion event for validation
- **Authenticated feeds**: Per-source API keys sent as a header or query parameter (e.g. Trafiklab GTFS Sweden); the key is added to the request only, never to the configured URL, so it stays out of logs and published feed metadata
- **Agency-filtered static loads**: an optional per-feed agency allowlist (`gtfsynq.static.persistence.agency-allowlist`) loads only the configured operators' rows from a national static archive, following the agency → routes → trips → stop_times reference chain
- **Event-driven handoff**: Kafka carries GTFS-RT payloads and static feed storage references
- **Time-series storage**: Store transit data efficiently in TimescaleDB
- **Web console**: A server-side Vaadin Flow console with an overview, lazy-loaded static feed / route / stop / trip tables, and a live trip-update table with a per-trip map and stop timeline that refresh every minute; its PWA manifest makes it installable on a phone or desktop
- **Kafka integration**: Stream transit payloads through Apache Kafka
- **Protobuf support**: Encode and decode GTFS-RT messages efficiently
- **GraalVM native images**: Ahead-of-time compile any app into a standalone native executable for fast startup and low memory
- **Observability**: OpenTelemetry metrics, logs and traces (Micrometer metrics and OTLP export) stored in the VictoriaMetrics stack
- **Docker-based runtime**: Run the full stack with a single Compose command

## Tech Stack

| Component | Technology | Purpose |
|---|---|---|
| Backend | Quarkus 4.0 (beta) | Application framework for the backend apps |
| Console | Vaadin Flow 25.4 + Quarkus 4.0 (beta) | Server-side web console (shares the Quarkus platform and BOM with the other apps) |
| Build tool | Gradle | Build, test, and packaging |
| Language | Java 25 | Application language |
| Streaming | Apache Kafka | Event streaming and transport |
| Database | TimescaleDB | Time-series PostgreSQL storage |
| Serialization | Protobuf 4 | GTFS-RT message encoding |
| Monitoring | SmallRye Health + OpenTelemetry (OTLP) | Health, metrics, logs and traces |
| Images | Quarkus container-image Jib | Container image build (no Dockerfile) |
| Native image | GraalVM / Mandrel 25 | Ahead-of-time compiled native executables |

## Prerequisites

To run the project locally, you need:

- **Java 25**
- **Gradle Wrapper**
  The repository includes a Gradle wrapper, so use `./gradlew` for all build and run commands.
- **Docker** and **Docker Compose** if you want to run Kafka and TimescaleDB in containers.

## Quick Start

### 1. Clone the repository

```bash
git clone https://github.com/evogel/GTFSynq.git
cd GTFSynq
```

### 2. Build the application with Gradle

```bash
./gradlew clean build
```

This produces the Quarkus fast-jar layout for each app:

```bash
modules/api-app/build/quarkus-app/quarkus-run.jar
modules/ingest-app/build/quarkus-app/quarkus-run.jar
modules/store-app/build/quarkus-app/quarkus-run.jar
modules/ui-app/build/quarkus-app/quarkus-run.jar
```

`ui-app` also builds its production frontend bundle. Vaadin's extension downloads
the Node/pnpm toolchain for that on the first build, so the first `ui-app` build
takes longer than the backend modules.

### 3. Run the application locally

Quarkus dev mode (live reload) starts the infrastructure containers by itself,
so this is the only command needed:

```bash
./gradlew :api-app:quarkusDev     # dev mode, live reload
```

The built artifact still runs against whatever Kafka and TimescaleDB the
environment points it at:

```bash
java -jar modules/api-app/build/quarkus-app/quarkus-run.jar
```

Each app listens on its own port:

- `api-app`: `http://localhost:8080` (health: `/q/health`; gRPC shares this port)
- `ingest-app`: `http://localhost:8081`
- `store-app`: `http://localhost:8082`
- `ui-app`: `http://localhost:8083` (health: `/q/health`)

The Vaadin console lives in `modules/ui-app` (see [Web Console](#web-console)).
It is a pure gRPC client: it reads everything from `api-app` on port `8080`
(Quarkus 4 serves gRPC from the HTTP server) and never calls the REST API. Run
it in dev mode next to the API:

```bash
./gradlew :api-app:quarkusDev      # terminal 1
./gradlew :ui-app:quarkusDev       # terminal 2 → http://localhost:8083
```

Point it at a different backend with `GTFS_API_GRPC_HOST` and
`GTFS_API_GRPC_PORT`.

## Running the Full Stack with Docker

The repository includes a Docker Compose setup that starts:

- `api-app` (port 8080, REST and gRPC)
- `ui-app` (port 8083) — Vaadin console; reaches `api-app` over gRPC
- `ingest-app` (port 8081)
- `store-app` (port 8082)
- Kafka
- TimescaleDB
- S3-compatible object storage for GTFS static feeds (port 9000)

All images are built with the Quarkus Jib extension (no Dockerfile, no Docker
daemon required). Compose starts everything from the resulting images. First
create a `.env` with strong secrets (Compose refuses to start without them):

```bash
cp .env.template .env
# edit .env and set POSTGRES_PASSWORD, S3_SECRET_KEY and GF_SECURITY_ADMIN_PASSWORD
# generate each one with: openssl rand -base64 32
openssl rand -base64 32

./gradlew :api-app:imageBuild :ingest-app:imageBuild :store-app:imageBuild :ui-app:imageBuild
docker compose up -d
```

All published ports bind to `127.0.0.1` only. The apps are reachable locally on:

```bash
http://localhost:8083 # Vaadin console
http://localhost:8080 # api-app (REST + health)
http://localhost:8081 # ingest-app
http://localhost:8082 # store-app
```

To expose a service to the internet, put a reverse proxy (Pangolin/Newt, Caddy,
nginx) in front of it or use an SSH tunnel — never republish these ports on
`0.0.0.0`. Point that proxy at the console on port 8083; the console keeps all
data access server-side over gRPC, so the browser only talks to `ui-app`.

### Stopping the stack

```bash
docker compose down
```

### Viewing logs

Application logs are exported over OTLP to VictoriaLogs and are queryable in
Grafana under the **GTFSynq Logs** dashboard and **Explore** (`http://localhost:3000`,
credentials from `GF_SECURITY_ADMIN_*` in your `.env`). Each log line also carries
its `traceId`/`spanId`, so it can be correlated with a trace in VictoriaTraces. You
can also still tail them directly:

```bash
docker compose logs -f api-app
```

## Local Development Flow

Dev mode starts the infrastructure itself. Quarkus [Compose Dev
Services](https://quarkus.io/guides/compose-dev-services/) brings up Kafka,
TimescaleDB and the S3 gateway from `docker-compose.dev.yaml`, waits for their
health checks, and copies their credentials into the app (the `config_map`
labels in that file map the container environment onto `quarkus.datasource.*`
and `gtfsynq.storage.s3.*`), so nothing has to be exported.

Before making a change, follow [docs/development.md](docs/development.md). It
maps UI, database, build, Quarkus and frontend work to the matching skill under
`.agents/skills/` and lists the project-specific conventions and verification
steps that apply on top of that skill.

1. Run an app with `./gradlew :api-app:quarkusDev`.
2. Make changes in `src/main/java` — Quarkus dev mode reloads them on refresh.
3. Re-run `./gradlew test` and `./gradlew build` as needed.

The apps share one Compose project (`gtfsynq`), so a second app started in dev
mode reuses the running stack rather than starting another copy on the same host
ports. The stack is started once per build, before any dev-mode app (the root
`devInfra` task); the apps themselves only discover it. It is left running when
dev mode stops, so stop it explicitly when you are done:

```bash
docker compose -f docker-compose.dev.yaml down
```

Starting every app from one build also works with `./gradlew quarkusDev`. Add
`-Ddebug=false` to such a run: Quarkus dev mode opens a JDWP debug port per app,
and several apps starting at once would race for port 5005. Alternatively start
each app in its own terminal.

Dev mode needs a working Docker or Podman with Compose V2 (`docker compose` or
`podman compose`). Starting the infrastructure yourself with the same file still
works; dev mode then discovers the running containers instead of starting them.

### Qodana diagnostics in Zed

The repository ships a small Zed extension, [`.zed/qodana-lsp`](.zed/qodana-lsp/README.md),
that shows [Qodana](https://www.jetbrains.com/qodana/) results (configured in
[`qodana.yaml`](qodana.yaml) and run by the `qodana` workflow) as editor diagnostics. It reads
a local report from `.qodana/results/` or downloads the latest report of a Qodana Cloud
project. [`.zed/settings.json`](.zed/settings.json) already enables it for Java; the extension
itself is installed once per machine, so follow its
[README](.zed/qodana-lsp/README.md) for the prerequisites and install steps.

## Web Console

The console in `modules/ui-app` is a server-side Vaadin Flow application. It is a
pure gRPC client of `api-app`: the browser only talks to `ui-app` on port `8083`,
while every query is a unary `GtfsQueryService` call made on the server. It opens
no datasource and never calls the REST API.

`AppShell` also carries `@PWA`, so the console is installable: Vaadin serves a web
application manifest at `/manifest.webmanifest`, links it from the host page, and
generates the icon set (16–512 px, apple-touch and iOS Splash images) from
`modules/ui-app/src/main/resources/META-INF/resources/icons/icon.png`. That PNG is
the brand mark of `src/main/frontend/icons/favicon.svg` — the Kanso-blue squircle
with the white bus — rendered at 1024 px on an opaque background, so the OS masks
it cleanly and the iOS Splash gets a blue, not transparent, backdrop; the same
render supplies the 16–64 px `favicon.ico`. Manifest strings are annotation
constants and cannot be translated, which is why they are the product name and
the site's one-line description rather than translation keys.

<div align="center">
  <img src="docs/images/overview.webp" alt="GTFSynq console on the Overview page: row counts for static feeds, routes, stops, trips and live updates, plus the latest feed revisions with their kind and poll status" width="100%" />
  <p><em>The Overview page: static and realtime row counts and per-feed poll status at a glance</em></p>
</div>

| Page | Path | Contents |
|---|---|---|
| Overview | `/` | Row counts for static feeds, routes, stops, trips and live updates, plus the most recent static feed revisions |
| Feeds | `/feeds` | Static feeds (one current revision each) and polled realtime feeds (latest poll), with a kind and poll status column: agency, digest, size, object key, object and source ETags, upstream Last-Modified, source, ingestion and load times |
| Routes | `/routes` | Static routes with a feed filter and search |
| Stops | `/stops` | Stops and stations with coordinates, location type and parent station |
| Trips | `/trips` | Trips with their route, service and direction |
| Live Updates | `/live` | Current trip updates with the agency of each trip's route; select a trip to open its stop timeline and route map beside the table, plus a map of every live trip |

Behaviour shared by the tables:

- Rows load lazily as you scroll; the backend returns one page at a time, so the
  console never holds a whole table in memory.
- Tables fill the remaining viewport height and scroll internally, keeping the
  header and filters in place.
- Sortable columns sort server-side; columns are sized to their content and share
  any remaining width.
- Routes, stops and trips offer a feed selector and a search box (three or more
  characters, matching the API).
- The live view subscribes to the API's server-streaming `WatchTripMarkers`
  feed and pushes each refreshed snapshot to the browser through Vaadin server
  push, with no client polling; the same event keeps the table fresh and the open
  trip detail pane in sync, and there is a manual refresh button. A vertical split
  between the map and the table can be dragged to resize them. The overview map
  plots one marker per live trip at the most advanced stop the trip has actually
  reached (a stop whose predicted time is not in the future), independently of the
  table's filters and paging: the API computes one unpaged `TripMarkersReply` in the
  background every `gtfsynq.api.markers.refresh-interval` (30 s) and serves it from
  memory to both streaming watchers and unary readers, so neither ever waits for the
  query; a failed refresh keeps the previous snapshot, and only a cold start waits
  once. The console keeps one stream per ui-app instance and reconnects with bounded
  backoff (`gtfsynq.ui.map.stream-retry`) if it drops. A trip is
  removed once it has reached its final static stop and that stop's predicted (or
  planned) time is older than `gtfsynq.api.markers.ended-grace` (5 min), rather than
  staying on the map until the hot row is pruned an hour later. Which stop counts as
  reached is resolved by `store-app` as it writes each flush, into `rt_trip_latest_stop`,
  so the marker query is a join rather than a per-trip subquery: deriving it at read time
  measured ~20 s against 3M hot trips, past the API's 15 s `statement_timeout`. Because
  deduplication drops unchanged updates before they reach the database, that row also stores the
  event time of the trip's next stop; a `store-app` job rebuilds the rows whose next stop time has
  passed every `gtfsynq.markers.advance-interval` (10 s, up to
  `gtfsynq.markers.advance-batch-size` rows), so markers advance with the clock even while a feed
  republishes a stable prediction. It clusters
  markers client-side and falls back to raster tiles when the vector basemap is
  unreachable. Each marker's delay-coloured dot carries a small white glyph for
  the trip's GTFS route type (bus, tram, rail, subway, ferry, and the other base
  modes; extended route types map to the closest base mode). Marker loads are
  bounded twice:
  the call has its own deadline (`gtfsynq.ui.map.deadline-seconds`, 10 s) and the view
  releases its loading state if no reply arrives within it, so one slow refresh cannot
  leave the map spinning or block the next poll. Marker snapshots travel as compact
  `[lat, lon, label, detail, delay, reachedMinutesAgo, tripUpdateId, routeType]`
  tuples (the update id as a quoted string, since it can exceed JavaScript's safe
  integer range)
  and are only pushed when they change; co-located trips are spread a few metres so a
  cluster's number matches the markers that become visible when zooming in. The
  popup also says how long ago the trip reached that stop and offers a link that
  opens the trip's detail pane. Trip, route and stop labels prefer their static
  names and fall back to ids when no matching static name is available; long ids
  are shortened to 32 characters, with the full value in a tooltip, in the tables,
  map popups and the detail header. Each trip row also
  shows the agency of its route and its current delay, taken from the last stop that
  reports one.
- Selecting a trip from the table or from a map popup opens the same full-height
  detail pane to the right of the map and table. A draggable vertical splitter separates the overview and the detail pane,
  like the horizontal one between the map and the table, and remembers the width the
  user dragged it to. The pane has a small map at the top with the trip's path through its
  stops and a pin on the current stop, followed by a scrollable timeline of every
  stop; a second draggable splitter divides those two, so the route can be made taller
  at the cost of the stop list and the other way round. Reached stops are green, the current stop carries a pin and a badge, upcoming
  stops are muted, skipped stops are marked, and schedule-filled stops are labelled
  as such. Stop times and delays come from the merged static/live stop list, loaded
  off the UI thread so the session lock is never held while the backend answers.
  A centred progress indicator fills the pane until the stop list arrives, keeping
  the selected trip's header visible instead of showing an empty sidebar.
- gRPC failures appear as notifications instead of breaking the view. The API
  host and port come from `GTFS_API_GRPC_HOST` / `GTFS_API_GRPC_PORT`.
- All text goes through Vaadin's I18N provider
  (`src/main/resources/vaadin-i18n/translations.properties`); English, German and
  French are bundled, the initial language follows the browser and a navbar
  switcher overrides it for the session. The look comes from the Aura theme
  configured in `META-INF/resources/aura-theme.css` (Inter font, the Kanso
  palette: pearl in light mode, ink in dark mode, with Kanso's blue accent).

## Project Structure

```text
GTFSynq/
├── build.gradle
├── settings.gradle
├── docker-compose.yaml
├── docker-compose.dev.yaml
├── modules/
│   ├── shared/
│   ├── ingest-app/
│   ├── store-app/
│   ├── api-app/
│   └── ui-app/
├── monitoring/
├── .zed/
│   ├── settings.json
│   └── qodana-lsp/
└── README.md
```

`.zed/` holds the Zed editor settings and the Qodana LSP extension (see
[Qodana diagnostics in Zed](#qodana-diagnostics-in-zed)).

Each application module keeps its runtime configuration in
`modules/<app>/src/main/resources/application.yaml`, and `store-app` keeps
its Flyway migrations in `modules/store-app/src/main/resources/db/migration`.

## Modules

### `modules/shared`
Contains code reused by multiple apps:

- GTFS domain models and DTOs
- protobuf-generated types, including the `GtfsQueryService` gRPC contract
  (`src/main/proto/gtfs-query.proto`) shared by `api-app` and `ui-app`
- message envelope encoding/decoding
- hashing utilities
- off-heap state store utilities
- GTFS formatting helpers
- JVM extras metrics binders

### `modules/ingest-app`
Responsible for getting data into Kafka and object storage:

- scheduled GTFS-RT polling on virtual threads
- native GTFS-RT parsing
- Kafka publishing
- scheduled GTFS static download, content-addressed S3 storage and ingestion events
- feed/source configuration

### `modules/store-app`
Responsible for getting data out of Kafka and into PostgreSQL/TimescaleDB:

- Kafka consumer (SmallRye Reactive Messaging)
- GTFS static feed validation (fetch from object storage, verify the digest, stream-validate)
- GTFS static feed persistence (stream the validated archive into the `static_*` tables)
- deduplication
- stop-sequence completion for feeds that publish only `stop_id`
- batch persistence
- Flyway migrations
- JDBC-based repository writes

### `modules/api-app`
The read API used by the console and by external clients:

- Quarkus application
- PostgreSQL-backed read access
- REST resources and query models on port `8080`
- `GtfsQueryService` gRPC service (served from the HTTP port), the console's only data source

### `modules/ui-app`
The Vaadin Flow web console (see [Web Console](#web-console)):

- server-side views for `Overview`, `Static Feeds`, `Routes`, `Stops`, `Trips` and
  `Live Updates`, with top navigation and localized page titles
- lazy-loaded grids backed by paged unary `GtfsQueryService` calls, with
  server-side sorting, content-sized columns that fill the grid, feed filters and
  search
- a flat live trip table whose rows open a resizable detail pane, split off from
  the overview, with a stop timeline, a per-trip path map and the trip's current
  position, refreshed from the API's marker stream through server push
- a live trip overview map that loads every positioned trip independently of the
  table's paging, so the overview stays complete while the table stays lazy
- English, German and French translations via Vaadin I18N, Aura theme with the
  Inter font and the Kanso palette (pearl for light, ink for dark, blue accent)
- no database access and no REST calls — it is a pure gRPC client of `api-app`

## Runtime Flow

```mermaid
flowchart TB
  subgraph L1["Inputs"]
    RTS["GTFS-RT"]
    STS["GTFS static"]
  end

  subgraph L2["2 · Ingestion"]
    ING["ingest-app"]
    STORE["store-app"]
  end

  subgraph L3["3 · Messaging and storage"]
    KAFKA[["Kafka"]]
    S3[("S3")]
    DB[("TimescaleDB")]
    OBS["OTLP"]
  end

  subgraph L4["4 · Read and presentation"]
    API["api-app"]
    UI["ui-app"]
  end

  subgraph L5["5 · Outputs"]
    EXT["REST clients"]
    BR["Browser"]
  end

  RTS --> ING
  STS --> ING
  ING --> KAFKA
  ING --> S3
  KAFKA --> STORE
  S3 --> STORE
  STORE --> DB
  DB --> API
  API -->|"gRPC"| UI
  API -->|"REST"| EXT
  UI --> BR
  L2 -.-> OBS
  L4 -.-> OBS
```

Arrows follow the data, not the request: `api-app` → `ui-app` and `api-app` →
REST clients mean the API answers them. Dashed arrows are telemetry exports.

## Static Feed Ingestion

Every source that has a `gtfs.sources.<id>.static-config.url` is polled on the static
schedule (`gtfsynq.static-polling.interval`, every five minutes by default), independently of the
GTFS-RT polling cadence. A source may configure only a static feed or only realtime
feeds; the missing side is simply skipped.

1. The request is conditional on the previous response: the feed's `ETag` is sent back as
   `If-None-Match` and its `Last-Modified` value as `If-Modified-Since`. A `304 Not Modified`
   answer ends the poll there - no archive is transferred and downstream is not woken up.
   Origin servers that send neither header simply keep receiving unconditional GETs.
2. Otherwise the archive is streamed to a temporary file while its SHA-256 digest is computed.
   The `ETag` and `Last-Modified` of that response are remembered for the next poll.
3. The archive is uploaded to S3-compatible object storage under a content-addressed key,
   `static/<feed-id>/<sha256>.zip`, so a revision is stored exactly once and every revision
   is kept.
4. A `StaticFeedIngested` protobuf event (feed id, bucket, key, source URL, size, digest,
   ingestion time, storage ETag, upstream ETag and Last-Modified) is published to the
   `gtfs-static-feeds` topic, keyed by feed id.

Conditional validators are held in memory per feed and tied to the configured URL. After a
restart the first poll transfers the archive once more; the content-addressed store recognises
the digest and nothing is re-uploaded or republished.

GTFS-RT polls are conditional too: the realtime poller sends `If-None-Match` / `If-Modified-Since`
from the last successfully parsed response (held in memory) and skips parsing on `304`. After
every poll of a static or realtime feed, ingest publishes a `FeedPolled` event (kind, status, ETag,
Last-Modified, size, body SHA-256) to the `gtfs-feed-polls` topic (ingest creates it at startup if the broker does not have it; the trip-update and static topics are created the same way. Partitions and replication factor come from `gtfsynq.kafka.topic-partitions` and `gtfsynq.kafka.topic-replication-factor`, both 1 by default). `store-app` upserts each event
into the single `feed_poll_state` table, keyed by kind, feed and URL; the Feeds page joins it to
`static_feeds` for static feeds and lists realtime feeds from it directly, with a `Kind` and a
last poll status column.

When the digest of a polled archive already exists in the bucket, the upload and the event
are both skipped: downstream consumers are only woken up by an actual revision change.
The archive itself never travels over Kafka - consumers fetch and validate the referenced
object themselves. A poll answered with `304` is counted separately in
`gtfs.static.download.not_modified{feed=...}`; both that and a content match after a full
download are reported as the `unchanged` ingestion outcome.

An origin that answers `429 Too Many Requests` pauses that feed instead of failing it: the
`Retry-After` value (seconds or an HTTP date) is honoured, with fifteen minutes as the fallback
when the header is absent, and the feed is skipped until then. The pause is logged once as a
warning without a stack trace and counted as the `rate_limited` ingestion outcome, so a
deliberate throttle stays distinguishable from a broken feed.

## Static Feed Validation

`store-app` consumes `gtfs-static-feeds` and validates each revision before anything is
persisted, so rows only reach the database once they are known good:

1. The archive is streamed out of object storage to a temporary file while its SHA-256 digest
   is computed.
2. The digest is compared against the one recorded at ingestion. A mismatch means the object is
   not the revision the event describes, so the archive is rejected unvalidated.
3. The archive is validated by the `shared` streaming validator (`GtfsStaticArchiveValidator`),
   which walks each entry once, checks row-level rules with YAVI, and answers referential
   questions - duplicate primary keys, `trips.route_id`, `stop_times.trip_id`/`stop_id`, and
   per-trip `stop_sequence` ordering - from hashed id indexes.
   `routes.route_type` accepts the standard values (`0-7`, `11`, `12`) and the extended
   Hierarchical Vehicle Type families (`100-117`, `200-209`, `300`, `400-405`, `500-503`, `600`,
   `700-717`, `800`, `900-906`, `1000-1021`, `1100-1114`, `1200`, `1300-1307`, `1400-1402`,
   `1500-1507`, `1700-1702`); real feeds such as HSL publish those instead of the base codes.
4. The outcome is reported as metrics and logs; an invalid feed is not handed on for
   persistence, so the last good revision stays in place.

The validator reads the archive exactly once per entry and holds only hashed ids, so peak
memory does not grow with archive size. Two guards bound it further: violation details are
capped per file, and both the per-trip sequence tracking and the id indexes stop growing at a
configured limit - when that limit is hit the affected files are reported as *not fully
checked* rather than validated against partial state.

Every outcome is acknowledged. Validation is idempotent and repeatable, so retrying would
re-fetch the same archive without changing the answer; failures surface through the
`gtfs.static.validation.*` meters (`feeds{result=...}`, `violations{file=...}`, `duration`,
`rows`) instead of a retry loop.

## Static Feed Persistence

A revision that passed validation is written to the `static_*` tables. Validation gates it, so
the feed in the database is always a revision that was checked end to end:

1. `StaticFeedRepository` compares the digest the event carries against the one recorded in
   `static_feeds`. An event for the revision already loaded opens a writer that discards the
   rows it is handed, so a redelivery after a restart costs a fetch and a validation, not a
   rewrite.
2. Any other revision clears that feed's rows from every `static_*` table and streams the
   archive back in through `GtfsStaticArchiveReader`, the same entry order the validator used,
   into `StaticFeedWriter`.
3. The `static_feeds` row naming the loaded revision is written last, so the revision marker and
   the rows it describes are committed together. It also records the storage ETag and the
   upstream `ETag` / `Last-Modified` the event carried, so a stored revision can be traced back
   to what the origin advertised; those columns are diagnostic and do not drive conditional
   requests.

The replace and the insert share one transaction on a single pooled connection, so a feed is
either fully at the new revision or fully at the old one - a failure halfway through a
multi-million row load rolls back and the previous revision stays queryable. Loads are
serialised per feed with a transaction-scoped advisory lock, so two events for one feed cannot
interleave even when consumed concurrently, while loads of different feeds never block each
other.

Rows stream entry by entry in batches (`gtfsynq.static.persistence.batch-size`, 5000 by
default) from the reader into JDBC batches, so peak memory depends on the batch size rather than
on archive size. `gtfsynq.static.persistence.enabled=false` stops after validation and leaves
the stored revision untouched.

A GTFS time may run past midnight (`25:10:00`), which a `TIME` column cannot hold, so
`static_stop_times` stores the time of day beside the day overflow - the same split the realtime
tables use for a trip descriptor's start time. Cells are typed at that boundary: the row shapes
the validator checked are all strings, and the writer converts them once, per row, on the way in.
A cell that will not convert means the validator and the reader disagree about the same bytes;
the load fails loudly rather than writing a placeholder.

The persistence stage reports through `gtfs.static.persistence.*` meters - `revisions{result=loaded |
unchanged | failed | disabled}`, total and per-table `rows`, per-table `batch.duration`, `batch.rows`,
`batch.attempts` and `batch.failures`, plus `transaction.phase.duration{phase=...}` for connection
acquisition, advisory-lock wait, revision lookup, clearing, commit and rollback. Ingestion-wide
`gtfs.static.ingestion.*` meters track `queue.age`, `archive.size`, end-to-end `duration{outcome=...}`,
and the active `in_flight` long-task timer. The `GTFSynq Domain` Grafana dashboard includes panels
for these signals. The `unchanged` outcome keeps a redelivery visibly distinct from a real replacement.

| Property | Default | Purpose |
|---|---|---|
| `gtfsynq.static.persistence.enabled` | `true` | Master switch for the write stage; when false, a validated archive is dropped and the stored revision stays |
| `gtfsynq.static.persistence.batch-size` | `5000` | Rows per reader callback and JDBC batch |

Storage is configured under `gtfsynq.storage.s3` in both apps - `ingest-app` writes archives
to it, `store-app` reads them back - so one set of deployment values serves both:

| Property | Default | Purpose |
|---|---|---|
| `enabled` | `true` | Master switch; when false, `ingest-app` polls and uploads nothing and `store-app` acknowledges static events without fetching |
| `endpoint` | `http://localhost:9000` | Endpoint of the S3-compatible service; leave empty for AWS S3 |
| `region` | `us-east-1` | Region requests are signed for |
| `bucket` | `gtfsynq-static` | Bucket holding the archives; created on first upload when missing, and only used as a fallback on the read path, which prefers the bucket named by the event |
| `access-key` / `secret-key` | empty | Static credentials; when empty the AWS default credentials chain is used |
| `path-style-access` | `true` | Address buckets as `endpoint/bucket`, as local S3 services require (`quarkus.s3.path-style-access`) |

## Realtime Trip Update Ingestion

The realtime path is independent of the static one: a source may configure either side, and a
realtime feed is never blocked by a static revision that is missing or late.

1. `ingest-app` polls every configured `gtfs.sources.<id>.realtime-config.urls` entry on its
   `poll-interval-seconds` (60s by default), parses the protobuf natively and keeps entities whose
   bytes changed since the previous poll. The change-detection key is the entity's `trip_id` plus
   `start_date`, falling back to the `FeedEntity` id for a feed that publishes no `trip_id` (HSL
   does not): without that fallback every entity of such a feed reads as invalid and is dropped.
2. Each changed entity is published to `gtfs-trip-updates`, keyed by feed id, as an envelope of the
   original `FeedEntity` bytes plus its type and timestamp.
3. `store-app` consumes the topic in batches. Deduplication compares each stop update against the
   previous one held in the off-heap store: a stop is kept when its metadata (ids, scheduled times,
   schedule relationship) changed, or when its arrival or departure delay moved by more than
   sixty seconds. A feed that publishes a `time` and no `delay` for an event (HSL) has that time
   compared instead, bucketed to the minute, so its prediction changes still reach the database.
   The deduplication key scopes a trip to its feed and uses the same stable identity as ingest:
   `trip_id` plus `start_date` when `trip_id` is present, falling back to the `FeedEntity` id
   otherwise. A feed that renumbers its entity ids therefore keeps one off-heap key per trip
   instead of creating a new entry on every poll.
4. Kept updates enter an in-memory buffer that flushes every `gtfsynq.sink.flush-interval` (10s),
   and early when the buffer reaches `gtfsynq.sink.max-buffer-size` (20,000) updates or
   `gtfsynq.sink.max-buffer-stop-rows` (200,000) stop-time rows. Those limits are hard caps: a
   consumer that tries to add past either one waits for a background flush to free space instead
   of growing the in-memory buffer. Each flush's database write is bounded by
   `gtfsynq.sink.write-timeout` (120s); a timed-out write is halved and each half retried with a
   fresh budget, so one oversized batch cannot wedge ingestion, and the channel's throttled-commit
   watchdog is disabled so a database outage pauses consumption at the
   buffer cap instead of closing the Kafka client permanently. A flush maps and writes its drained
   batch in chunks of at most `gtfsynq.sink.flush-chunk-max-updates` (2,000) updates or
   `gtfsynq.sink.flush-chunk-max-stop-rows` (100,000) stop-time rows, whichever comes first, so
   the mapper never holds the row structures of the whole batch at once. All updates of one trip
   stay in the same chunk, preserving latest-wins collapsing across its updates; a single trip
   can therefore exceed a chunk limit on its own. Each chunk writes the trip descriptor, the
   append-only history (`rt_stop_time_updates_ht`) and the current-state tables
   (`rt_trip_updates_hot`, `rt_stop_time_updates_hot`) and the derived latest-reached-stop row per
   trip (`rt_trip_latest_stop`, including its next-stop cursor) on one pooled connection. A job
   runs every `gtfsynq.markers.advance-interval` (10 s) and rebuilds the rows whose next stop time
   has passed, so a marker advances when its next stop comes due even though deduplication dropped
   the unchanged feed update; it advances at most `gtfsynq.markers.advance-batch-size` (5,000) rows
   per run. Hot rows are
   pruned after `gtfsynq.retention.hours` (1h) by a job that runs every
   `gtfsynq.retention.rate` (15m). The history hypertable is compressed after one day and its
   chunks are dropped once they are 30 days old by a TimescaleDB retention policy; that policy is
   the only retention applied to the hypertable, and the hot tables are left to the job above.

### Stop identification

GTFS Realtime allows a `StopTimeUpdate` to carry either `stop_sequence` or `stop_id`, and producers
tend to publish only one of them: SNCF's trip updates carry no sequence at all, HSL's carry it on a
handful of updates, and PKP PLK's long-distance feed carries sequences but almost no stop ids. Both
directions need completing, because the hot table is keyed by `(trip_update_id, stop_sequence)`,
while the stop name and the map position come from `stops.txt` through the stop id. A row missing
its sequence used to be dropped before it reached the database - the trip appeared in the console
with no stop timeline, no delay and no map marker - and a row missing its stop id still shows a
stop timeline but cannot be placed on the map.

`StopSequenceResolver` completes both at flush time, off the Kafka consumer thread. Sequences are
filled with three rules, applied in order:

1. a published sequence is kept as is;
2. otherwise the stop is matched against the trip's `static_stop_times` rows, walking the message in
   order with a cursor so a loop route that visits the same stop twice resolves to successive
   visits;
3. if any stop of the trip cannot be matched - an `ADDED` trip, a frequency-based descriptor without
   a `trip_id`, or a static revision that is not loaded - the whole message is renumbered 1..n in
   message order, which keeps the rows unique and ordered.

A missing stop id is filled afterwards, by looking the row's sequence up in the same static rows.
That only happens when the sequences can be trusted - a published one, or one matched against the
static schedule - because the numbers of rule 3 describe message order, not stops, and a lookup by
them would name the wrong stop. A sequence the static schedule does not know is left unidentified
rather than guessed at.

Only updates with a missing identifier trigger a lookup, and it is one query per feed per flush
chunk (`trip_id = ANY(...)` against the `(feed_id, trip_id, stop_sequence)` primary key). Feeds that
publish both - `gtfs-de`, `ovapi` - never touch the static table. A failed lookup fails the flush
and is retried, because writing approximate identifiers for a trip the static schedule does describe
would overwrite rows that deduplication may never rewrite.

Two related changes keep such a feed coherent: the deduplication key of a stop is now the sequence
plus the stop id when one is published, and the stop id alone when not (the absent sequence used to
put every stop of a trip on one `:null` key), and the trip descriptor is carried through an
otherwise deduplicated update so the resolver can identify the trip.

Resolution is cheap: on the SNCF snapshot (971 trip updates, 8,760 stop updates) it takes about
1.2 ms per full batch (~0.13 µs per row) and holds roughly 1 MB of static stop records while it
runs. The cost that does change is write volume - stop-time rows now exist for these feeds, and an
unchanged descriptor is rewritten alongside a changed stop - so the history table grows where it
used to stay empty. Resolution time lands in the existing `gtfs.sink.map.duration` timer; the flush
phases are already timed under `gtfs.sink.*`.

Deduplication compares a delay when the feed publishes one, and the predicted time when it does
not. The latter is bucketed to the minute, which gives a time-only producer (HSL) the same
sixty-second sensitivity as the delay comparison: a stop whose prediction moves into another minute
is rewritten, so its hot row stays fresh and the map follows the vehicle. The cost lands where the
delay path pays nothing - a time-only feed writes each stop again whenever its prediction moves, so
its history grows with its update rate rather than staying flat.

A feed that publishes a prediction and no delay still shows one where the plan is known: the sink
derives it at write time and stores it in `delay_seconds` (published `arrival_delay`, else
`departure_delay`, else `time - static_stop_times` for the same stop), and resolves
`effective_arrival_time` / `effective_departure_time` from the published time, else the static plan
shifted by the delay. The derivation uses the descriptor's `start_date` and the agency's timezone
(and the overflow days of a GTFS time that passes midnight). A feed whose stops cannot be tied to a
static trip - HSL, whose descriptors carry no `trip_id` - keeps `NULL`. The published columns stay
untouched, so the stored row remains a faithful copy of what the producer sent. The read path no
longer derives anything: the live table, the map markers and the trip detail read `delay_seconds`.
Rows written before the columns existed stay `NULL` and show no delay until they age out of the hot
tables; history aggregates are only valid from the migration's deploy time onward.

| Property | Default | Purpose |
|---|---|---|
| `gtfsynq.sink.enabled` | `true` | Master switch for buffered trip-update persistence |
| `gtfsynq.sink.flush-interval` | `10s` | How often the buffer is drained and written |
| `gtfsynq.sink.max-buffer-size` | `20000` | Buffered updates that trigger an early flush and hard-cap the buffer |
| `gtfsynq.sink.max-buffer-stop-rows` | `200000` | Buffered stop-time rows that trigger an early flush and hard-cap the buffer |
| `gtfsynq.sink.flush-chunk-max-updates` | `2000` | Updates mapped and written per chunk of a flush |
| `gtfsynq.sink.flush-chunk-max-stop-rows` | `100000` | Stop-time rows mapped and written per chunk of a flush |
| `gtfsynq.sink.write-timeout` | `120s` | Wall-clock bound on one sink write, covering its query and socket timeouts |
| `gtfsynq.markers.advance-interval` | `10s` | How often the latest-stop cursor advancer runs |
| `gtfsynq.markers.advance-batch-size` | `5000` | Due latest-stop rows rebuilt per advancer run |
| `gtfsynq.retention.hours` | `1h` | Age after which a hot row is pruned |
| `gtfsynq.retention.rate` | `15m` | How often the pruning job runs |

These properties cover the hot tables only. History retention is a TimescaleDB policy rather than
an application setting: chunks of `rt_stop_time_updates_ht` are dropped once they are 30 days old,
as of the `V20261209_01__history_retention.sql` migration.

## Configuration

Runtime configuration lives in each app's
`modules/<app>/src/main/resources/application.yaml` and is overridden by
environment variables (Quarkus maps `gtfsynq.storage.s3.bucket` to
`GTFSYNQ_STORAGE_S3_BUCKET`, `kafka.bootstrap.servers` to
`KAFKA_BOOTSTRAP_SERVERS`, and so on).

Important defaults:

- Kafka bootstrap server: `localhost:9092`
- PostgreSQL / TimescaleDB: `localhost:5432`, database `gtfsynq`
- S3-compatible object storage: `http://localhost:9000`, bucket `gtfsynq-static`; dev mode's
  Compose gateway uses `http://localhost:9010` because port 9000 is commonly taken by local
  services such as the Lemonade server
- Static persistence: enabled, batch size `5000` rows
- Realtime polling: per-source `poll-interval-seconds` (default `30s`), one programmatic scheduler job per feed URL; static polling: per-source `static-config.poll-interval-seconds` (default `300s`), processed sequentially one download at a time (due-check tick `30s`)
- Buffered sink flush interval: `10s`; marker cursor advance every `10s` (batch `5000`); hot data
  retention `1h`
- Management endpoints: `/q/health` (the apps never start Dev
  Services containers; external infrastructure comes from Compose)
- Console backend: `GTFS_API_GRPC_HOST` (default `localhost`) and
  `GTFS_API_GRPC_PORT` (default `8080`, the api-app HTTP port)
- Live-map transport overlay: disabled by default. Set
  `GTFS_MAP_TRANSPORT_OVERLAY_URL` to a Thunderforest Transport raster template
  (API key required) and optionally `GTFS_MAP_TRANSPORT_OVERLAY_OPACITY`
  (default `0.55`). The tiles are attributed to OpenStreetMap contributors and
  Thunderforest; their usage terms apply.

When running through Docker Compose, these values are overridden with container hostnames.

## Database Migrations

Database schema migrations are managed with Flyway and are located in:

```text
modules/store-app/src/main/resources/db/migration
```

Migrations are applied automatically on startup
(`quarkus.flyway.migrate-at-start=true`).

## Build and Test Commands

### Run tests

```bash
./gradlew test
```

### Build the application artifacts

```bash
./gradlew build
```

### Clean and build from scratch

```bash
./gradlew clean build
```

### Build scans

Every build publishes a [Develocity build scan](https://scans.gradle.com) — a
shareable report of what the build did (tasks, tests, timings, cache hits).
Publishing happens on developer machines and in CI alike; in CI the scan URL is
also collected into the GitHub Actions job summary by `gradle/actions/setup-gradle`.

```bash
./gradlew build --no-scan              # skip publishing for this build
./gradlew build -Dscan.uploadInBackground=false  # wait for the upload before exiting
```

### Run an app from Gradle (dev mode, live reload)

```bash
./gradlew :api-app:quarkusDev   # backend
./gradlew :ui-app:quarkusDev    # console → http://localhost:8083
```

## Container Image Build

All images are built with the Quarkus Jib extension — no Dockerfile and no
Docker daemon needed. Every app, including the Vaadin console, is also compiled
to a GraalVM native executable (see below):

```bash
# Every app (JVM)
./gradlew :api-app:imageBuild :ingest-app:imageBuild :store-app:imageBuild :ui-app:imageBuild

# Or a single app
./gradlew :api-app:imageBuild
```

On `main`, the `images` workflow detects which apps actually changed and builds
only those; a change under `modules/shared/`, `build-logic/` or the root Gradle
files selects every app, and a manual dispatch builds all four. Each selected
app still gets both its JVM and native image.

The Gradle commands produce local JVM images named
`ghcr.io/howruck/gtfsynq-<app>:0.0.1-SNAPSHOT` (e.g.
`ghcr.io/howruck/gtfsynq-api-app:0.0.1-SNAPSHOT`); `docker-compose.yaml`
references the `-native` variants. Registry, group, name and tag are configured
in each app's `application.yaml` and can be overridden on the command line, e.g.:

```bash
./gradlew :api-app:imageBuild -Dquarkus.container-image.push=true
```

### GraalVM native images

Quarkus builds native executables out of the box. For a local (non-container)
binary you need GraalVM (or Mandrel) 25 on `PATH`:

```bash
./gradlew :api-app:build -Dnative
```

Alternatively let Quarkus run the native build in a container (Docker/Podman
required, ~8 GB RAM recommended, first build takes 5-15 min per service):

```bash
./gradlew :api-app:build -Dquarkus.native.enabled=true \
  -Dquarkus.native.container-build=true -Dquarkus.package.jar.enabled=false
```

`quarkus.package.jar.enabled=false` is required: the Quarkus Gradle plugin cannot
emit a JAR and a native binary in the same build.

`ingest-app` and `store-app` pass the shared-arena flag their off-heap state store
requires via `quarkus.native.additional-build-args` in `application.yaml`:
`-H:+UnlockExperimentalVMOptions -H:+SharedArenaSupport`
(`OffHeapLongTable` uses `Arena.ofShared()`, which GraalVM disables by default).

The Vaadin console (`ui-app`) is native-capable too: Vaadin's Quarkus extension
ships the native-image build steps (Atmosphere/websocket patches, reflection and
resource registrations) and embeds the production frontend bundle, so it needs no
extra flags or GraalVM configuration. The build renders the PWA icon set into
`META-INF/VAADIN/webapp/pwa-icons` (`TaskGeneratePWAIcons`), so a native image
serves those PNGs instead of running the AWT-based icon generator at startup.

Compose already references the `-native` tags; swap them for the plain tags to
run the JVM images instead. The native run image is based on UBI micro, which
still provides `bash` and `/bin/sh` but no `curl`, so the app healthchecks use
bash's `/dev/tcp` pseudo-device. Podman does not pass the container environment
to healthcheck commands, so each probe hardcodes its service port instead of
reading `QUARKUS_HTTP_PORT`.

## Monitoring

The `docker-compose.monitoring.yaml` stack provides metrics, logs and traces. All
three signals are exported by the apps as OTLP and fanned out by a single
OpenTelemetry Collector to dedicated VictoriaMetrics stores:

| Component | URL | Purpose |
|---|---|---|
| Grafana | http://localhost:3000 | Dashboards for metrics, logs and traces (credentials from `GF_SECURITY_ADMIN_*` in `.env`) |
| OpenTelemetry Collector | http://localhost:4317 | Single OTLP intake (gRPC `:4317`, HTTP `:4318`) fanning out to the stores below |
| VictoriaMetrics | http://localhost:8428 | Metrics storage (Prometheus/MetricsQL-compatible; ingests OTLP) |
| VictoriaLogs | http://localhost:9428 | Log storage (LogsQL; ingests OTLP) |
| VictoriaTraces | http://localhost:10428 | Trace storage; serves the Jaeger query API (Grafana Jaeger datasource) |

The apps export telemetry via OpenTelemetry:

- **Metrics** are produced by Micrometer — including the custom `gtfs.*` /
  `offheap.*` domain meters, JVM extras, Agroal pool and Kafka client metrics — and
  exported over OTLP by the `quarkus-micrometer-opentelemetry` bridge.
- **Logs** are exported over OTLP by `quarkus-opentelemetry` (`quarkus.otel.logs.enabled`).
- **Traces** are on by default and cover the HTTP → Kafka → JDBC path.

Because metrics are pushed rather than scraped, the apps no longer expose a
Prometheus `/q/metrics` endpoint and there is no scrape job for them.

The console has a **Metrics** tab that reads the last hour from VictoriaMetrics
over its HTTP query API and charts ingest rate, feed validation results, the
trip update and stop time update rates, Kafka consumer lag and JVM heap usage.
The navbar also shows aggregate CPU and heap usage for the Java processes plus
the database connection count, database size, and the TimescaleDB container's
CPU and memory — all from the same source and refreshed every 30 seconds. It
stays hidden when no VictoriaMetrics URL is configured.
It uses `GTFS_METRICS_URL` (default `http://victoriametrics:8428`;
`http://localhost:8428` in dev mode); set it to an empty value to disable the
view's data source.

If the apps run without this monitoring stack, they log repeated
`Failed to export ... otel-collector` warnings. Either start the stack with the
apps (`docker compose up -d` includes `docker-compose.monitoring.yaml`) or set
`QUARKUS_OTEL_SDK_DISABLED=true` in `.env` to turn the SDK off. The collector
endpoint is configurable through `QUARKUS_OTEL_EXPORTER_OTLP_ENDPOINT`.

The applications expose health endpoints on their own port:

- `GET /q/health`
- `GET /q/health/live`
- `GET /q/health/ready`

The host's rootless Podman socket (via `PODMAN_SOCKET` in `.env`) is read by the
`prometheus-podman-exporter` for container metrics:

```bash
PODMAN_SOCKET=/var/run/docker.sock docker compose up -d          # Docker
PODMAN_SOCKET=/run/podman/podman.sock docker compose up -d       # rootful Podman
```

## Educational Project

GTFSynq is primarily intended for educational and exploratory use. It is a good place to experiment with:

- modern Quarkus development
- real-time transit feed ingestion
- Kafka streaming
- Flyway database migrations
- TimescaleDB time-series modeling
- Protobuf-based transport formats
- GraalVM/Mandrel native image compilation
- off-heap state with the Java foreign memory API

## License

This project is licensed under the terms of the repository's `LICENSE` file.
