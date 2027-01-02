# GTFSynq Development Guide

This is the working guide for changing GTFSynq. It connects the task in front of you to the
right skill under `.agents/skills/`, then lists the project rules that the skill's output must
respect.

Skills are task playbooks, not documentation to skim once. Load the matching skill before you
start, follow its workflow and output rules, and use this guide for the project-specific
constraints that the skill cannot know.

**Contents**

1. [How to use the skills](#1-how-to-use-the-skills)
2. [Task routing](#2-task-routing)
3. [Project facts the skills must respect](#3-project-facts-the-skills-must-respect)
4. [Workflows](#4-workflows)
5. [Skill-specific guardrails](#5-skill-specific-guardrails)
6. [Verification and definition of done](#6-verification-and-definition-of-done)
7. [Do not](#7-do-not)
8. [Quick reference](#8-quick-reference)

---

## 1. How to use the skills

1. **Pick the matching skill** from the routing table in section 2. Load at most one or two at a
   time.
2. **Read the whole `SKILL.md`**, plus any reference file it points at. When it asks for a
   Vaadin API or design token, the answer must come from the skill reference or the Vaadin MCP,
   not from memory.
3. **Apply the skill's output rules.** Where a skill's default conflicts with a rule in this
   guide, this guide wins for this repository.
4. **Verify with the checklist in section 6.** A skill's workflow ends with verification; do not
   stop at "it compiles".

The skills are checked in under `.agents/skills/<name>/SKILL.md`; the
[`skills-lock.json`](../skills-lock.json) at the repository root pins every skill to its source
repository and commit. Run `npx skills check` ([skills CLI](https://github.com/vercel-labs/skills))
to verify the checked-in files against the recorded hashes, and `npx skills update` to move the
pins forward upstream. In OpenCode, invoke the skill tool with the directory name (for example
`aura-theme`); other editors can read the same `SKILL.md` and its reference files directly - the
`.claude/skills/<name>` symlinks point into `.agents/skills/`.

Upstream sources (each pinned by commit in `skills-lock.json`):

- [vaadin/agent-skills](https://github.com/vaadin/agent-skills) - `aura-theme`, `vaadin-form-layout`, `vaadin-frontend-design`
- [timescale/pg-aiguide](https://github.com/timescale/pg-aiguide) - the PostgreSQL/TimescaleDB skills (`postgres`, `schema-exploration`, `design-postgres-tables`, and friends)
- [grafana/skills](https://github.com/grafana/skills) - `dashboarding`, `datasources-provisioning`, `grafana-oss`, `opentelemetry`, `prometheus`, `promql`
- [quarkusio/skills](https://github.com/quarkusio/skills) - `quarkus-update`, `scaffold-quarkus-mcp-server`, `migrate-spring-to-quarkus`
- [gradle/gradle-skills](https://github.com/gradle/gradle-skills) - `gradle-best-practices`, `gradle-wrapper-upgrade`
- [rnett/gradle-mcp](https://github.com/rnett/gradle-mcp) - `using-gradle`, `authoring-gradle-builds`, `advanced-gradle-dependencies` (their sources live under `src/main/skills/`, so the CLI needs `--full-depth` to find them)
- [microsoft/skills](https://github.com/microsoft/skills) - `microsoft-docs`
- [AdamBien/airails](https://github.com/AdamBien/airails) - `java-conventions`
- [cressie176/cressie176-claude-marketplace](https://github.com/cressie176/cressie176-claude-marketplace) - `typescript-clean-code-cookbook`, `typescript-pragmatic-programmer`

That list is what is installed, not everything the sources offer. `rnett/gradle-mcp` also ships
`interacting-with-project-runtime` (a Kotlin REPL against a project's own classes) and
`verifying-compose-ui` (renders Compose UI); neither applies to a Java/Vaadin application, so
both stay uninstalled on purpose.

To add or review a skill from a source repository:

```bash
npx skills add <owner>/<repo> --list --full-depth        # what does the repo offer?
npx skills add <owner>/<repo> --full-depth -s <skill> \
  -a claude-code -a opencode -y                          # install it
npx skills check                                         # verify the pins afterwards
```

`--full-depth` is required when a repository keeps its skills outside `skills/` - without it the
CLI silently reports only the conventional locations (`rnett/gradle-mcp` keeps its under
`src/main/skills/`, so the flag is the difference between one skill and six). Repeating `-a` once
per agent is required; commas are not split. Naming a universal agent (`opencode`, `zed`,
`codex`, whose directory *is* `.agents/skills`) together with a non-universal one
(`claude-code`) is what makes the CLI write one canonical copy under `.agents/skills` and link
`.claude/skills/<name>` to it, instead of leaving a second real copy - keep that pattern so the
layout matches every existing skill.

### Configured MCP servers

[`.mcp.json`](../.mcp.json) is the canonical, vendor-neutral server list. [MCP servers](mcp.md)
describes what each of the eight servers is for, its first calls, prerequisites and fallback, the
tool-name forms, and how to map the entries into another client. The servers are optional helpers:
when one is unavailable, use the fallback and do not block a change on it.

---

## 2. Task routing

| Task | Load | Notes |
|---|---|---|
| Theme, palette, typography, density, dark mode | `aura-theme` | Read `references/property-values.md`; use curated presets unless a brand colour is explicit. |
| New or polished view, layout, spacing, motion, responsive design | `vaadin-frontend-design` | Pair with `aura-theme` when the work touches theme tokens. |
| Form, entity editor or data-entry view | `vaadin-form-layout` | Then `vaadin-frontend-design` for the surrounding view. |
| TypeScript in `ui-app/src/main/frontend` (MapLibre, charts) | `typescript-clean-code-cookbook` + `typescript-pragmatic-programmer` | Both are review lenses; keep the map/DOM code framework-free. |
| Grafana dashboard JSON, panels, layout, variables, transformations | `dashboarding` | This repo provisions dashboards from files; use the skill's JSON schema and panel guidance, not its HTTP-API push workflow. |
| PromQL / MetricsQL queries for dashboard panels | `promql` + `prometheus` | VictoriaMetrics is PromQL/MetricsQL-compatible; validate queries against VictoriaMetrics rather than assuming Prometheus parity. |
| Grafana OSS provisioning, data sources, roles, annotations | `grafana-oss` | Matches the self-hosted Grafana 13 stack under `monitoring/grafana/`. |
| Data source provisioning for a new plugin | `datasources-provisioning` | Only when adding a datasource; the existing VictoriaMetrics/VictoriaLogs/VictoriaTraces datasources are already configured. |
| OTLP instrumentation, collector or signal routing | `opentelemetry` | The apps export OTLP; the collector config is `monitoring/otel-collector/config.yaml`. |
| Running a build, task or test; build/test failures, slow or flaky builds, build scans, configuration cache, daemon or JDK problems | `using-gradle` | Drives the `gradle` MCP server (`gradle`, `query_build`, `inspect_dependencies`, `gradle_docs`); fall back to `./gradlew` when the server is unavailable. It runs and diagnoses only - it does not change build files. |
| Writing or changing build logic: build scripts, `build-logic/` convention plugins, version catalog, toolchains, custom tasks, test configuration, publishing, CI | `authoring-gradle-builds` | The conventions in `build-logic/` and `gradle/libs.versions.toml` win over the skill's standalone examples; module scripts stay thin. |
| Hard dependency resolution: no matching variant, attribute/capability conflicts, verification and `verification-metadata.xml`, locking, substitutions, composite builds, "why this version?" | `advanced-gradle-dependencies` | Confirm with `inspect_dependencies`/`dependencyInsight` before editing; record why any substitution or resolution rule exists. |
| Gradle build audit or best-practice compliance check | `gradle-best-practices` | Audit and fix findings; do not invent a parallel build convention. |
| Gradle wrapper / Gradle version bump | `gradle-wrapper-upgrade` | Use the skill's copy-paste commands rather than hand-editing `gradle-wrapper.properties`. |
| Quarkus version or project-structure check | `quarkus-update` | Current platform is Quarkus 4.0.0.Beta3; check before upgrading. |
| PostgreSQL schema or table design | `postgres` + `design-postgres-tables` | `postgres` is the umbrella; load the focused skill next. |
| PostGIS / geometry / spatial index design | `design-postgis-tables` | Only when a table actually stores geometry or geography. |
| Understanding an existing database before querying it | `schema-exploration` | Read-only catalog queries first; ask before inspecting row data. |
| Safe schema migration on existing data | `postgres-database-migration` | Plan lock level, test on a copy, plan rollback. |
| New TimescaleDB hypertable, compression or retention | `setup-timescaledb-hypertables` | Use for any new insert-heavy time-series table. |
| Deciding whether an existing table should be a hypertable | `find-hypertable-candidates` | Score candidates before changing anything. |
| Converting an identified table to a hypertable | `migrate-postgres-tables-to-hypertables` | Do not skip the candidate audit. |
| Analytical time-series SQL (percentiles, rates, time-weighted averages, OHLC) | `timescaledb-hyperfunctions` | Check whether `timescaledb_toolkit` is installed first. |
| Vector embeddings / semantic search | `pgvector-semantic-search` | Only for an actual similarity-search feature. |
| Combined keyword + semantic search | `postgres-hybrid-text-search` | Requires pgvector and the BM25 extension. |
| New Quarkus MCP server | `scaffold-quarkus-mcp-server` | Rare here; GTFSynq is an application, not an MCP server. |
| Migrating a Spring Boot app | `migrate-spring-to-quarkus` | Not applicable to the current modules; no Spring app exists. |

If two skills apply, load the narrower one first (for example `design-postgres-tables` before
the umbrella `postgres` reference), then the broader one for context.

---

## 3. Project facts the skills must respect

### Modules

| Module | Role | Rule |
|---|---|---|
| `modules/shared` | Framework-agnostic domain, protobuf, codecs, utilities | No Quarkus/Vaadin/persistence dependencies; compile-only Jakarta APIs. |
| `modules/ingest-app` | GTFS-RT polling, static download, Kafka publishing, S3 | Runs on virtual threads; keep blocking I/O off the event loop. |
| `modules/store-app` | Kafka consumer, validation, persistence, Flyway | Owns `src/main/resources/db/migration`; the only module that writes the database. |
| `modules/api-app` | Read API: REST + `GtfsQueryService` gRPC | The console's only data source; gRPC shares the HTTP port (8080). |
| `modules/ui-app` | Vaadin Flow console | Pure gRPC client: no datasource, no REST calls, no direct database access. |

### Build and toolchain

- Java 25, Gradle wrapper, `build-logic/` convention plugins.
- Quarkus 4.0.0.Beta3, Vaadin 25.4.0-alpha4, TimescaleDB, Kafka, Protobuf 4.
- Versions live in `gradle/libs.versions.toml`; do not hardcode versions already managed by a
  BOM. Vaadin's BOM wins where Vaadin and Quarkus overlap.
- Formatting: Spotless with Open Java Format (`dev.openjavaformat.java-format`). Run
  `./gradlew spotlessApply` before handing work back.
- `ingest-app` and `store-app` map the relocated `io.floci:testcontainers-floci` coordinate to
  `testcontainers-floci-aws`. This is a workaround for the Amazon Services extension's 2.17.0
  relocation, not a build preference; keep it until the extension declares the new coordinates.
- CI workflow names, job ids, step ids and matrix keys are kebab-case. See `AGENTS.md`.

### UI rules

- Aura is loaded explicitly in `AppShell` with `@StyleSheet(Aura.STYLESHEET)` **before**
  `styles.css`; `@ColorScheme(SYSTEM)` enables light and dark.
- Theme tokens belong in `src/main/resources/META-INF/resources/aura-theme.css`. Application
  CSS belongs in `styles.css`. Do not put app CSS back into the theme file.
- Use Aura tokens (`--aura-*`, `--vaadin-*`). Do **not** use `LumoUtility` or `lumo-*` tokens
  with Aura. Do not hardcode colours when a token exists.
- A chart series names an Aura token instead of a colour (`var(--aura-blue-text)`); Chart.js
  paints a canvas and cannot read custom properties, so `metrics/metrics-chart-theme.ts` resolves the
  token to sRGB before every draw and again when the colour scheme changes. Add a series colour
  to the palette in `aura-theme.css`, never a hex value to the chart payload.
- Prefer component theme variants (`ButtonVariant`, `BadgeVariant`, `GridVariant`) and shadow
  parts before writing custom CSS.
- Server push is enabled; long backend calls run on worker/virtual threads and update the UI via
  `ui.access`. Never call `getTranslation` or touch components from a background thread.
- Navigation uses real `RouterLink`s inside the top tabs; keep open-in-new-tab and history
  behaviour working.
- Every user-facing string goes through `getTranslation` and must be added to all three bundles:
  `translations.properties`, `translations_de.properties`, `translations_fr.properties`.
- Reuse the existing building blocks: `PageHeader`, `Columns`, `Filters`, `GtfsLazyGrid`,
  `UiComponents`, `MainLayout`. `LazyGrid` itself is the domain-neutral lazy-loading module;
  `GtfsLazyGrid` is its adapter for the GTFS `PageQuery` shape, and a new backend shape gets its
  own subclass rather than new filter fields on `LazyGrid`.
- The UI is layered, and `ArchitectureTest` checks the layers on the compiled classes during
  `:ui-app:test`. Dependencies point one way: a `ui.view` class may use `ui.component`,
  `ui.viewmodel`, `ui.format`, `ui.data` and `ui.client`; a `ui.component` class uses `ui.data`
  only; a `ui.viewmodel` class uses signals, `ui.format` and `ui.data`, and no component.
  Nothing outside `ui.client` may import `io.grpc..` or `io.quarkus.grpc..`, and `ui.data`
  itself holds only values and ports — no Vaadin, no transport.
- A component that needs data takes the port, not the client: `PageLoader<T, K>`, `LiveTripSource`,
  `MetricSource`. That is what lets a grid or chart test run without a backend; adding a
  dependency from `..ui.component..` to `..ui.client..` fails the architecture test.
- A view whose load has rules worth keeping — skipping a load that is already running, keeping a
  failure to the panel or row it belongs to, deciding what a reply means — puts them in a
  `ui.viewmodel` class that loads through a `ui.data` port and exposes one signal per thing
  rendered; the view binds the component and translates the state. `MetricsViewModel` is that
  model for the metrics screen, and its test fakes the port and runs the load's executor on the
  calling thread, so the rules are asserted with no UI and no race.
- A model need not be signal-shaped when nothing is derived from it: `DetailViewModel` holds the
  live view's selection, the two request tokens that keep a late popup lookup and a late stop-time
  reply out of a newer selection, and the report-a-failure-once rule, while the pane itself is
  rendered imperatively because it is a virtual list. The test is `DetailViewModelTest`, and the
  naming stays `XView` + `XViewModel` even where a view owns more than one model.
- A component may own the model of the state it renders, when that state is not the view's: the
  live map and the lock that covers it are one `ui.component.live.LiveMapPanel` that owns its
  `LiveViewModel` and fetches through the `MarkerSource` port, so a view adds the panel and calls
  `refresh` instead of holding the map, the overlay and their load. Such a panel never polls — the
  view owns the cadence, because the same tick usually refreshes more than the map — and its
  package-private constructor takes the `Executor`, so `LiveMapPanelTest` runs the load on the
  calling thread and asserts what reached the map element.
- A row the UI renders is a plain record in `ui.data`, never the generated message: `TripRow`, a
  stop of its timeline is `StopRow` (with a `StopEvent` for each arrival and departure), and a trip
  on the map is `TripPosition` inside a `MarkerSnapshot`. The client maps messages to them in
  `TripRows`, `StopRows` and `MarkerSnapshots`, which are the only places that read protobuf
  presence flags, so a schema change stops there and no test needs a protobuf builder. `ui.data`
  must stay plain: no Vaadin, no gRPC, no `..shared.protocol..`.
- `ui.viewmodel`, `ui.data`, `ui.client`, `ui.format`, `ui.support`, and the shared `model.dto`
  and `util` packages are annotated `@NullMarked` (jspecify, `compileOnly` via the Java
  conventions, so nothing is packaged): a nullable return, parameter or field there is annotated
  `@Nullable`, and
  reading a signal's value is then a use of a present value. That is what lets
  `mapLock.map(MapLock::locked)` and `states.get(index)` be written without a null guard —
  Vaadin's `Signal<T extends @Nullable Object>` leaves the nullness of `get()` to the caller, so
  in an unannotated package the analyser has to assume the value may be absent.
- A view that refreshes on a timer says so with `ui.support.Polling.whileAttached`: it sets the
  UI's poll interval on attach, runs the view's task on attach and at every poll, and clears the
  interval and the listener on detach. A poll interval belongs to the UI, so a view that sets one
  by hand and detaches without clearing it keeps the browser waking the server — the helper exists
  so no detach path can forget. `PollingTest` drives it through `TestUi`.
- A component binding (`bindText`, `bindVisible`, `Signal.effect`) lives only while its component
  is attached to a UI that is current on the thread and holds its session lock. Bind in a
  constructor, and drive a test through `ui.support.TestUi`, which gives exactly that; a card
  attached to a bare `new UI()` silently stops reacting. `TestUi` also runs a submitted
  `ui.access` task at once instead of queueing it until the lock is released, so a test can assert
  what an off-thread reply pushed.
- The console must stay native-image friendly: avoid reflection in JSON/serialization paths,
  and check the native build when adding a library or an API that may reflect.

### Dev-mode live reload

All four apps deliberately use Quarkus's own `quarkus.live-reload.instrumentation=true` (in their
`%dev` profiles) rather than HotswapAgent + JetBrains Runtime. HotswapAgent was evaluated and
rejected: Quarkus dev mode already restarts on class change, and the Vaadin docs require disabling
other reloading solutions, so the two conflict. Revisit only if in-place redefinition of structural
changes (new methods, fields) becomes a frequent pain point.

### Dev MCP endpoint

All four apps set `quarkus.dev-mcp.enabled: true` in their `%dev` profiles, which exposes the
`/q/dev-mcp` endpoint on each app's HTTP port. The `quarkus-agent` MCP server proxies to it via
`quarkus_searchTools` and `quarkus_callTool` for config queries, log streaming and extension
inspection. Dev mode only; production builds have no endpoint. See [mcp.md](mcp.md#quarkus-agent)
for when to reach for it.

### Java edits

- **Every Java edit and Java code-intelligence question goes through `lathe`**, a one-line change
  in one file included: lookup, scope, edit, verify, per
  [Every Java edit](lathe.md#every-java-edit). Use `outline`, `search_symbols`, `get_definition`,
  `describe_symbol`, `find_references`, `find_implementations`, `call_hierarchy` and
  `analyze_change` for symbols and impact, `rename_symbol` for renames, and `fix_imports`,
  `format_file`, `verify_change`, `get_diagnostics`, `run_test` to close the loop — not `grep` or a
  full Gradle build for those questions.
- `format_file` runs the project's own `spotlessApply` on the edited file, so it is what makes the
  change pass `spotlessCheck`; the module's tests still run separately.
- Compilation runs with `-Xlint:unchecked,deprecation` for every module and its tests, so javac
  names the file and line of a warning. A new one is a defect to fix in the same change: the build
  stays green while it stands, so nothing else flags it. Suppress an unavoidable cast at the
  narrowest declaration with `@SuppressWarnings`, and keep the flags on for every module.
- Language level is Java 25 with every feature GA: `var` for locals whose type the right-hand side
  makes evident, arrow `switch` with pattern matching, records for value types, text blocks for
  multi-line strings, `String.formatted()` over `String.format()` when no `Locale` is pinned.
  Keep an explicit type where `var` would change it: `long x = -1` is an `int` under `var`, a
  `null` initialiser has no type to infer, and `List<X> x = new ArrayList<>()` needs the target
  type for the diamond.
- JavaDoc is Markdown JavaDoc (`///`, JEP 467), never HTML-tagged `/** */`. Paragraphs are blank
  `///` lines, lists are `-`/`1.` items, and code samples are fenced blocks.

### Database rules

- The only schema owner is `store-app`; migrations live in
  `modules/store-app/src/main/resources/db/migration`.
- Never edit an applied Flyway migration. Add the next `VYYYYMMDD_NN__description.sql`.
- Time-series tables are TimescaleDB hypertables; check existing compression, retention and
  chunk settings before adding a new one.
- Test migrations against a copy of the dev database, with a rollback or forward-fix plan.
- A migration that builds an index carries **one** `CREATE INDEX` per file, and uses
  `CONCURRENTLY` with a sibling `<script>.conf` above a few million rows. Flyway runs a script
  in a single transaction, so several plain builds become one long lock and one all-or-nothing
  failure — see [long index builds](#long-index-builds).
- `schema-exploration` is read-only; do not inspect or export row data without approval.

---

## 4. Workflows

### 4.1 UI / Vaadin change

1. Load `vaadin-frontend-design`; add `aura-theme` for tokens, `vaadin-form-layout` for forms.
2. Inspect the current view, its component, `MainLayout`, `aura-theme.css` and `styles.css`
   before choosing a pattern.
3. State the direction in one line, for example: "dense operations console, Kanso pearl and ink
   surfaces with the Kanso blue accent, Inter, compact tables". Every choice should reinforce it.
4. Change in this order: theme token → component variant → shadow part/custom CSS.
5. Bracket every Java edit with `lathe` — lookup, edit, verify — per
   [Every Java edit](lathe.md#every-java-edit).
6. Add or change strings in all three translation bundles.
7. Keep data loading off the session lock; use `CompletableFuture`/worker threads plus
   `ui.access`, and capture translations on the UI thread.
8. Run:
   ```bash
   ./gradlew :ui-app:compileJava :ui-app:test :ui-app:spotlessCheck
   ```
9. Start the console and check it visually:
   ```bash
   ./gradlew :api-app:quarkusDev     # terminal 1
   ./gradlew :ui-app:quarkusDev      # terminal 2, http://localhost:8083
   ```
   If the Compose services are already running, add `-x :devInfra`.
10. Use the `playwright` MCP server (or the headless Chromium fallback) to check:
   - all routes: `/`, `/feeds`, `/routes`, `/stops`, `/trips`, `/live`, `/metrics`;
   - light and dark (`colorScheme: 'light'` and `'dark'`);
   - 1600 px, 820 px and 480 px widths;
   - zero unexpected console errors and failed requests (map tiles may be unavailable offline);
   - no page-level horizontal overflow (grids may scroll internally);
   - navigation links are real anchors and route correctly;
   - filters and icon-only buttons have accessible names;
   - `prefers-reduced-motion` disables non-essential animation.

   The MCP launches the installed Google Chrome. If it reports that the `chrome` distribution is
   missing, follow [Playwright MCP](mcp.md#playwright). Save screenshots under `.playwright-mcp/`
   and remove them afterwards so the working tree stays clean.

   If `api-app` or VictoriaMetrics is not running, the data views show their expected error or
   empty states; verify the layout and states, not the data.
11. Update `README.md` only when behaviour or setup changed.

### 4.2 Backend / Quarkus change

1. Load `quarkus-update` only for a version or project-structure change; it is not a general
   coding guide.
2. Keep the module boundary intact: `shared` stays framework-agnostic, `ui-app` stays a pure
   gRPC client, `store-app` owns writes.
3. Bracket every Java edit with `lathe` — lookup, edit, verify — per
   [Every Java edit](lathe.md#every-java-edit).
4. Respect the Quarkus BOM; use `application.yaml` with the module's existing `%dev` profile.
5. For native-impacting changes (reflection, serialization, new client), build the native image:
   ```bash
   ./gradlew :<app>:build -Dnative
   ```
6. Run:
   ```bash
   ./gradlew :<app>:test :<app>:spotlessCheck
   ./gradlew :<app>:build
   ```
7. Check `/q/health` and the app log for the affected app.

### 4.3 Database / TimescaleDB change

1. Start with `schema-exploration` for any existing schema; use read-only catalog queries.
2. Load the design skill that matches the change:
   - ordinary table: `postgres` + `design-postgres-tables`;
   - spatial table: `design-postgis-tables`;
   - new time-series table: `setup-timescaledb-hypertables`;
   - hypertable audit: `find-hypertable-candidates`, then
     `migrate-postgres-tables-to-hypertables`;
   - migration on existing data: `postgres-database-migration`;
   - analytics: `timescaledb-hyperfunctions`.
3. Add the next Flyway migration under `store-app`; never edit an applied one.
4. Test on a copy:
   ```bash
   docker compose -f docker-compose.dev.yaml up -d timescaledb
   # apply against a test database, then run the affected queries and EXPLAIN
   ```
5. Document the lock level, expected duration, rollback/forward-fix, and any backfill.
6. Run `store-app` tests and verify the migration applies cleanly on a fresh database:
   ```bash
   docker compose -f docker-compose.dev.yaml up -d timescaledb
   podman exec gtfsynq_timescaledb_1 psql -U postgres -c 'CREATE DATABASE gtfsynq_fresh'
   QUARKUS_DATASOURCE_JDBC_URL=jdbc:postgresql://localhost:5432/gtfsynq_fresh ./gradlew :store-app:quarkusDev
   # the whole chain must apply, concurrent index builds included, and the app must come up
   podman exec gtfsynq_timescaledb_1 psql -U postgres -c 'DROP DATABASE gtfsynq_fresh WITH (FORCE)'
   ```

#### Long index builds

Flyway keeps one transaction open for a whole script, so a plain `CREATE INDEX` on tens of
millions of rows runs for tens of minutes **inside** that transaction and holds a `SHARE` lock
that blocks every write for the duration. Two things follow, both observed on the production
database:

- The server's `idle_in_transaction_session_timeout` kills the session at its limit
  (`FATAL: terminating connection due to idle-in-transaction timeout`); the script rolls back and
  Quarkus fails to start (`FlywaySqlException: Unable to restore connection to its original
  state`). With `restart: unless-stopped` the container then retries from zero, so the migration
  never completes and the app never comes up.
- Nothing is left behind: DDL is transactional, so there is neither an orphan index nor a
  `flyway_schema_history` row. Confirm with `pg_index` (`indisvalid`, not `pg_indexes.indexname`)
  before concluding otherwise.

Therefore:

1. One heavy statement per migration. Four `CREATE INDEX` statements in one file are one lock,
   one transaction, one all-or-nothing outcome — the last statement's failure discards the first
   three, including twenty minutes of work.
2. Above a few million rows, use `CREATE INDEX CONCURRENTLY` with a sibling
   `VYYYYMMDD_NN__description.sql.conf` containing
   ```
   executeInTransaction=false
   ```
   Flyway reads it through `SqlScriptMetadata.getMetadataResource()`. Writes keep flowing and no
   long transaction is held. The price: a failed concurrent build leaves an `INVALID` index that
   must be dropped and rebuilt, and `flyway repair` does not help — it fixes checksums only, and
   never marks a migration applied. Concurrent scripts are safe anywhere in the chain, including
   mid-run on a fresh database: `FlywayTransactionalLockCustomizer` sets
   `postgresql.transactional.lock=false` through the extension's configuration-customizer SPI,
   without which Flyway 13's transaction-held schema lock self-deadlocks with any concurrent
   script that is not the first migration of the run (this hung fresh-database provisioning at
   `V20261214_03`).
3. Give the build memory. The default 64 MB `maintenance_work_mem` spilled gigabytes of GIN
   tuples to temp files on the production table; `store-app` now passes
   `-c idle_in_transaction_session_timeout=0 -c maintenance_work_mem=1GB` through
   `additional-jdbc-properties`, and `docker-compose.yaml` repeats it in the JDBC URL for images
   built before that. It only affects the sort/merge phases, not the heap scan.
4. Never read an ETA from `blocks_done / blocks_total` without checking the phase. In
   `sorting live tuples` and both `merging tuples` phases PostgreSQL reports no counter at all
   (both 0/0, which renders as instantly done); only `scanning table` and `loading tuples in
   tree` carry numbers. `index_relid` is invisible to other sessions before the commit, so
   `pg_relation_size(index_relid)` is NULL for the whole build.

### 4.4 Build, dependency or CI change

1. Load `using-gradle` to run or diagnose the build, `authoring-gradle-builds` when changing
   build logic, `advanced-gradle-dependencies` for a resolution conflict, `gradle-best-practices`
   to audit, and `gradle-wrapper-upgrade` for a wrapper/Gradle version bump.
2. Change the version catalog and keep BOM-managed dependencies versionless.
3. Keep the build logic in `build-logic/`; do not duplicate conventions in app modules.
4. Follow the `AGENTS.md` kebab-case rule for every CI workflow, job, step and matrix key.
5. Format and build:
   ```bash
   ./gradlew spotlessApply
   ./gradlew build
   ```
   Run the build through the `gradle` MCP server when it is available, so the result can be
   queried afterwards. When something fails, read `query_build` with `kind: PROBLEMS` before the
   console output or the build files; use `inspect_dependencies` for the resolved dependency
   graph instead of guessing at a version.
6. If the dependency affects `ui-app` frontend or native image, run the UI build and the native
   build as well.
7. Renovate opens the dependency PRs. Routine Gradle patch/minor updates auto-merge only after
   `resolve-dependencies` passes; Quarkus/Vaadin prereleases, majors, the Gradle wrapper, Docker
   images and GitHub Actions stay manual. Do not merge a Renovate PR while its check is failing.

### 4.5 Grafana dashboards and observability change

1. Load `dashboarding` for the dashboard JSON; add `promql`/`prometheus` for panel queries,
   `grafana-oss` for provisioning, `datasources-provisioning` for a new datasource plugin, and
   `opentelemetry` when changing instrumentation or the collector.
2. The dashboards are **file-provisioned**, not pushed through the Grafana API. Edit the JSON under
   `monitoring/grafana/dashboards/`; Grafana reloads the folder every 10 seconds.
3. Keep the existing UIDs and titles unless the change requires a new dashboard:
   `gtfsynq-apps`, `gtfsynq-domain`, `gtfsynq-kafka`, `gtfsynq-logs`, `gtfsynq-postgres`.
4. Existing datasource UIDs are fixed: `VictoriaMetrics` (default), `VictoriaLogs`,
   `VictoriaTraces`. Do not hardcode container-only hostnames in panels; use the provisioned
   datasource UID.
5. VictoriaMetrics speaks PromQL/MetricsQL, not Prometheus exactly. The `promql` and `prometheus`
   skill examples are Prometheus-flavored; validate the final query in Grafana Explore or VMUI.
   The repo has no Loki/Tempo/Mimir, so the Loki/Tempo/Mimir parts of those skills do not apply.
6. Validate and reload:
   ```bash
   jq empty monitoring/grafana/dashboards/*.json
   docker compose up -d grafana   # or the full stack with `docker compose up -d`
   curl -s http://localhost:3000/api/health
   ```
   Then validate through the read-only `grafana` MCP server:
   - `search_dashboards` with `query: "GTFSynq"` — all five dashboards should be present.
   - `get_dashboard_summary` for each changed UID — check panel count, panel types and variables.
   - `get_dashboard_panel_queries` — confirm each changed panel uses the expected
     `VictoriaMetrics`/`VictoriaLogs`/`VictoriaTraces` datasource and query.
   - `check_datasources_health` — confirms the datasources are reachable before trusting query
     results.
   - `run_panel_query` only understands the core Prometheus/Loki/SQL datasource types. Every panel
     here uses the `victoriametrics-metrics-datasource` or `victoriametrics-logs-datasource` plugin,
     so this tool answers `datasource type ... is not supported by run_panel_query`. Always pass
     explicit variables too: it refuses panels whose variable is on `All`.
   - Prove the panels return data instead by querying the store directly:
     ```bash
     # PromQL/MetricsQL, one expression at a time (substitute $__rate_interval and $vars first)
     curl -sG --data-urlencode 'query=sum by (application) (rate(http.server.requests_count[5m]))' \
       http://localhost:8428/api/v1/query | jq '.status, (.data.result | length)'
     # LogsQL
     curl -sG --data-urlencode 'query=* | stats by ("service.name") count()' --data-urlencode 'start=-1h' \
       http://localhost:9428/select/logsql/query
     ```
     A `success` status proves the expression parses; a non-empty `result` proves the metric or
     field exists. Open the dashboard itself to confirm units, legends and thresholds.
   - Use `get_dashboard_by_uid` only when the full JSON is really needed; it is large.
   The MCP server runs with `--disable-write`, so it cannot change the dashboards. Keep editing
   the files under `monitoring/grafana/dashboards/` and let file provisioning apply them.
7. Metric and log-field naming comes from the OTLP pipeline, not from a Prometheus scrape:
   - Micrometer names keep their dots (`gtfs.sink.db.write`, `http.server.requests`), histograms
     add `_sum`/`_count`, and the decaying max gauge is `.max` — not `_max`.
   - The common `application` tag is added by `ApplicationTagConfiguration`, so it is a label on
     every app meter.
   - VictoriaLogs stores the OTel resource attribute as `service.name`; `service_name` groups every
     line into one unnamed bucket. `severity_text` and `_msg` are also present.
   - Confirm a name against the source before adding a panel:
     `grep -rn 'Counter.builder\|Timer.builder\|Gauge.builder' modules/*/src/main/java`.

### 4.6 Frontend TypeScript change

1. Load `typescript-clean-code-cookbook` and `typescript-pragmatic-programmer`.
2. Keep types explicit at the DOM/MapLibre boundary; avoid `any`.
3. The custom elements in `src/main/frontend/*.ts` talk to Java through element properties and
   DOM events; do not add a client-side data layer.
4. Keep the committed `pnpm-lock.yaml` in sync; use the Vaadin pnpm toolchain rather than a
   separate package manager.
5. Verify in the browser in both schemes and at narrow widths; map controls must remain usable.

---

## 5. Skill-specific guardrails

### `aura-theme`

- Read `references/property-values.md`; use the curated presets for accent/background pairs
  unless a brand colour is explicitly required.
- Only write customizable properties. Never set a read-only property such as
  `--aura-accent-color`, `--aura-surface-color`, or `--aura-font-size-*`.
- Set `color-scheme` when the app supports both schemes; GTFSynq does this through
  `@ColorScheme(SYSTEM)` and the theme file.
- Put side-nav/button component patterns in `styles.css`, not in the token block, and only when
  the app actually uses those components.
- GTFSynq uses a top `Tabs` navigation, not `SideNav`; do not copy side-nav rules into it.

### `vaadin-frontend-design`

- Pick one direction and keep it. GTFSynq is a dense operations console: compact type, one warm
  accent, flat surfaces, elevated cards, restrained motion.
- Prefer theme tokens and variants over custom CSS; never use `LumoUtility` with Aura.
- Keep animations short and purposeful; respect `prefers-reduced-motion`.
- Verify light/dark and narrow widths. A design change that only looks right at 1600 px is not
  finished.

### `vaadin-form-layout`

- Use `FormLayout` sections and responsive columns rather than hand-rolled grid CSS.
- Keep field labels and helper text translated; wire validation through Binder only when the
  view actually edits a bean.

### `postgres*` / `timescaledb*`

- `schema-exploration` is read-only; ask before inspecting rows or exporting statistics.
- `design-postgres-tables` and `postgres-database-migration` assume real production data:
  plan locks, backfills and rollback before writing SQL.
- `setup-timescaledb-hypertables` is for new time-series tables; do not convert an existing
  table without `find-hypertable-candidates` and a migration plan.
- `timescaledb-hyperfunctions` requires `timescaledb_toolkit`; confirm it is installed.

### `using-gradle` / `authoring-gradle-builds` / `advanced-gradle-dependencies`

- All three come from `rnett/gradle-mcp` and are written around that project's `gradle` MCP
  server, so the tool names in them (`gradle`, `query_build`, `wait_build`,
  `inspect_dependencies`, `gradle_docs`, `read_dependency_sources`,
  `search_dependency_sources`) are the ones in `.mcp.json`. When the server is unavailable, the
  `./gradlew` fallback from [MCP servers](mcp.md) applies and the workflow still holds.
- `using-gradle` runs and diagnoses only; it does not rewrite build files. Load
  `authoring-gradle-builds` for the edit and `gradle-best-practices` for the audit, instead of
  asking the run skill to fix what it found.
- `authoring-gradle-builds` is written for a standalone single-module build. Here the shared
  conventions live in `build-logic/` (`gtfsynq.quarkus-app-conventions.gradle.kts` and
  friends) and each module script stays thin, so translate its `build.gradle.kts` examples into
  a convention plugin instead of pasting them into a module.
- Its Kotlin, Compose, Android and Kotlin-REPL passages do not apply: GTFSynq is Java 25 and
  uses the Kotlin DSL only as build-script syntax.
- `advanced-gradle-dependencies` is the skill for the Floci relocation already handled in
  `build-logic/.../gtfsynq.quarkus-app-conventions.gradle.kts` (`io.floci:testcontainers-floci`
  → `io.floci:testcontainers-floci-aws`). That substitution is a documented workaround to remove
  once the extension publishes the new coordinates, so do not turn it into a permanent forcing
  rule or spread the pattern to other dependencies.
- Do not enable dependency verification, dependency locking or repository content filtering on
  the strength of the skill alone. The shared build has none today; each is a repository-wide
  change that needs its own PR and a plan for Renovate.

### `gradle-best-practices` / `gradle-wrapper-upgrade`

- Run the audit before proposing a rewrite; the project already has convention plugins, a
  version catalog and Isolated Projects-compatible build logic.
- Prefer the smallest fix that keeps the existing structure. Do not introduce a second way to
  declare dependencies or tasks.

### TypeScript skills

- They are review lenses, not a reason to restructure the map code. Keep the existing element
  lifecycle and property/event boundary.

### Grafana dashboard skills

- `dashboarding` is written around `POST /api/dashboards/db`; this repository uses file
  provisioning. Reuse its panel/variable/transformation JSON guidance, but edit the files and
  verify the reload instead of pushing through the API. Keep the existing `schemaVersion: 39`
  unless you deliberately migrate all dashboards.
- `promql` and `prometheus` are Prometheus-flavored. VictoriaMetrics is PromQL/MetricsQL
  compatible, not identical; validate the query in Grafana Explore or VMUI.
- `grafana-oss` matches the self-hosted Grafana OSS stack. Use it for provisioning YAML, data
  sources, roles, annotations and health checks.
- `datasources-provisioning` is for adding a new datasource plugin; the existing VictoriaMetrics,
  VictoriaLogs and VictoriaTraces datasources are already provisioned.
- `opentelemetry` is for the OTLP pipeline; the apps push metrics, logs and traces through
  `monitoring/otel-collector/config.yaml`. Do not switch them back to a Prometheus scrape job.
- There is no Loki/Tempo/Mimir here: logs and traces are VictoriaLogs and VictoriaTraces.
- Validate with the read-only `grafana` MCP server, not by pushing through the API. It runs
  `scripts/run-grafana-mcp.sh`, sources the Grafana admin credentials from `.env`, and needs
  `uvx` plus Grafana on `localhost:3000`. Start Grafana before a validation run; call
  `check_datasources_health` before `run_panel_query` so a missing VictoriaMetrics/VictoriaLogs/
  VictoriaTraces instance is reported as a datasource problem rather than a panel failure.

---

## 6. Verification and definition of done

### Verification matrix

| Change | Commands | Manual checks |
|---|---|---|
| Any Java edit | `lathe` `format_file` + `verify_change`; then the module's compile/test tasks | No errors or warnings in the changed files, callers compile in every module |
| UI | `./gradlew :ui-app:compileJava :ui-app:test :ui-app:spotlessCheck` | All routes, light/dark, 1600/820/480, console clean, no page overflow, keyboard/focus, reduced motion |
| Backend | `./gradlew :<app>:test :<app>:spotlessCheck :<app>:build` | `/q/health`, app log, gRPC/REST behaviour |
| Native | `./gradlew :<app>:build -Dnative` | Startup, health, representative query |
| Database | `./gradlew :store-app:test` plus a test database | Migration applies on a copy, query plan, rollback/forward-fix |
| Build/CI | `./gradlew build`, or the `gradle` MCP server with `query_build` for failures | Workflow names and ids are kebab-case |
| Build warnings | `./gradlew assemble check --warning-mode all` | No `Deprecated Gradle features were used` summary; `quarkusDev` is the known exception ([Gradle 10 readiness](#gradle-10-readiness)) |
| Dashboards | `jq empty monitoring/grafana/dashboards/*.json`; then `grafana` MCP: `search_dashboards` → `get_dashboard_summary` → `get_dashboard_panel_queries` → `check_datasources_health` → `run_panel_query` | All five UIDs present, expected datasource/queries, changed panels return data |
| Frontend TS | `./gradlew :ui-app:build` | Map/chart behaviour in both schemes and narrow widths |

### Gradle 10 readiness

Gradle 9 names the caller of any API that Gradle 10 removes, so the check is `--warning-mode all`
over a build that exercises every task path:

```bash
./gradlew assemble check --warning-mode all          # no "Deprecated Gradle features" summary
./gradlew -p build-logic compileKotlin --warning-mode all
```

`quarkusDev` is the one exception: it prints `The Project.getProperties method has been deprecated`
from `io.quarkus.gradle.tasks.QuarkusDev.newLauncher`, which forwards every project property to the
dev process as a system property. That call is still on Quarkus `main` after 4.0.1, so it is
upstream and no bump here removes it; Gradle's replacement is
`providers.gradlePropertiesPrefixedBy(...)`. Re-run `./gradlew :ui-app:quarkusDev --warning-mode
all` after a Quarkus bump, and delete this paragraph once the warning is gone.

### Definition of done

- [ ] The matching skill was loaded and its output rules were followed.
- [ ] Every Java edit and symbol/impact question used `lathe` (`outline`, `search_symbols`,
  `get_definition`, `describe_symbol`, `find_references`, `find_implementations`,
  `call_hierarchy`, `analyze_change`, `rename_symbol`) and closed the loop (`fix_imports`,
  `format_file`, `verify_change`, `get_diagnostics`, `run_test`).
- [ ] The change is the smallest one that solves the problem; no unrelated refactors.
- [ ] User-facing text exists in English, German and French.
- [ ] Aura tokens and theme variants are used; no Lumo utilities, no hardcoded colours.
- [ ] The UI was checked in light and dark, at desktop and narrow widths.
- [ ] No new console errors or failed requests.
- [ ] `spotlessCheck` and the affected tests pass.
- [ ] Native-image impact was considered, and tested when relevant.
- [ ] Database migrations are new files, tested on a copy, with a rollback/forward-fix.
- [ ] Dashboard JSON parses, Grafana provisions it without errors, and the changed panels return data.
- [ ] CI names follow the kebab-case rule in `AGENTS.md`.
- [ ] `README.md` or this guide was updated when behaviour or setup changed.

---

## 7. Do not

- Do not add a datasource or direct SQL access to `ui-app`; it is a gRPC client.
- Do not add `com.vaadin:copilot` to the production classpath; Copilot ships through the Vaadin
  Quarkus extension's dev-mode classpath and is disabled in production.
- Do not call `getTranslation` or `VaadinService`-dependent APIs from background threads.
- Do not edit applied Flyway migrations or run destructive SQL without a tested rollback.
- Do not use `LumoUtility` or Lumo tokens in this Aura application.
- Do not add hardcoded versions for dependencies managed by the Quarkus/Vaadin BOMs.
- Do not commit `build/`, `src/main/frontend/generated/`, dev bundles, or local IDE files.
- Do not add a second theme, a second build convention, or a second frontend package manager.

---

## 8. Quick reference

```bash
# Skills
npx skills check                        # verify .agents/skills against skills-lock.json
npx skills add <owner>/<repo> --list --full-depth
npx skills update -p                    # move the pins forward upstream

# Lathe — every Java edit
./gradlew latheSync -Plathe.capture.only=true --continue   # fresh clone or worktree only
.lathe/lathe-sync.sh --tests                               # record test launches for run_test

# Format and verify
./gradlew spotlessApply
./gradlew spotlessCheck
./gradlew build

# UI
./gradlew :ui-app:compileJava :ui-app:test
./gradlew :ui-app:quarkusDev            # http://localhost:8083
./gradlew :ui-app:quarkusDev -x :devInfra   # reuse an already running Compose stack

# Backend
./gradlew :api-app:quarkusDev           # http://localhost:8080
./gradlew :ingest-app:quarkusDev        # http://localhost:8081
./gradlew :store-app:quarkusDev         # http://localhost:8082
./gradlew :<app>:build -Dnative

# Dev infrastructure
docker compose -f docker-compose.dev.yaml up -d
docker compose -f docker-compose.dev.yaml down

# Migrations — what is a build doing, and did it land? (see 4.3, long index builds)
#   SQL: SELECT p.pid, p.phase, p.blocks_done, p.blocks_total, p.tuples_done,
#               p.tuples_total, now() - a.query_start AS elapsed
#        FROM pg_stat_progress_create_index p JOIN pg_stat_activity a USING (pid);
#   SQL: SELECT version, description, success FROM flyway_schema_history
#        ORDER BY installed_rank DESC LIMIT 3;

# Monitoring stack
jq empty monitoring/grafana/dashboards/*.json
docker compose -f docker-compose.monitoring.yaml up -d
docker compose -f docker-compose.monitoring.yaml logs -f grafana
curl -s http://localhost:3000/api/health   # Grafana credentials: GF_SECURITY_ADMIN_*
```

Health endpoints are at `/q/health` on each app's HTTP port. Grafana is at
`http://localhost:3000`; dashboards are in the **GTFSynq** folder.
