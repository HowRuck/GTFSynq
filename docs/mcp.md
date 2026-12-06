# MCP servers

[`.mcp.json`](../.mcp.json) at the repository root is the canonical list of the eight MCP servers
for this project. Each section below says which task to bring the server in for, the calls to
start with, and the fallback when it is unavailable. A server is an optional helper: use the
fallback and keep the change moving.

## vaadin

**Use** for any Vaadin 25.4 (alpha) fact the code depends on: an API you are not certain of, a
component's styling variants or shadow parts, a theme CSS property, or the Maven coordinate and
commercial status of a feature. This is the Java/Flow server; use `vaadin-directory` for add-ons.

- `get_vaadin_primer` for the version's assumptions; `get_new_apis` before concluding an API does
  not exist.
- `search_vaadin_docs` with `vaadin_version: "25.4"` and `ui_language: "java"`, then
  `get_full_document` for the surrounding page.
- `get_java_symbol` for a type's real members, including inherited mixins, and for an enum's
  complete constant list. Call it before writing a call you are not certain exists.
- `get_component_styling` for variants and shadow parts; `get_theme_css_properties` for Aura, Lumo
  or Base tokens.
- `get_vaadin_dependency` for exact coordinates; it is more reliable than a Maven index for
  `com.vaadin.*`.

For what Vaadin *does* rather than what it declares — how an annotation's icons are rendered, what
a build step writes and where — this server documents the parameters and usually stops there; read
the dependency's source instead, with the `gradle` server's `read_dependency_sources`. That is how
the `PwaIcon` fill behaviour and the pre-generated `pwa-icons` directory were found, neither of
which `pwa.md` mentions.

Answers are version-scoped but not version-exact: the javadoc is cut from a snapshot, which can
lag the release the build resolves (25.4 answers come from a `25.4.0-beta3` cut, while the build
here resolves `25.4.0-rc2`). When a detail has to be right for the resolved artifact — a default, a
side effect, a deprecation — read that artifact's source with the `gradle` server instead, and use
`inspect_dependencies` to see which version is actually on the classpath.

A signature can name a type without qualifying it, as `VirtualList.setRenderer(Renderer<T>)` does
for `Renderer`; do not guess which one. `get_java_symbol` on the bare name lists the candidates and
their hierarchies, which is how `ComponentRenderer` was confirmed as the implementation to pass.

The server is remote, so query text leaves the machine. Some articles are React/Hilla-only; the
tool declines and names `get_component_react_api`, which is an answer rather than a failure.

**Fallback:** the checked-in Vaadin skill references or the dependency's source.

## vaadin-directory

**Use** when a built-in component or official extension cannot do the job and an add-on may.
`directory_search` finds candidates; `directory_getAddon` returns installation instructions,
versions and compatibility. Confirm Vaadin 25.4 support before adding the dependency. The server
is remote, so query text leaves the machine.

**Fallback:** <https://vaadin.com/directory>.

## gradle

**Use** for build work in place of `./gradlew`: running a build, reading its result, inspecting the
dependency graph, and reading source the shell cannot reach (dependencies, plugins, the JDK and
Gradle itself). Requires JBang; the first run may fetch it and the tool.

- `gradle` runs the command line and returns a Build ID; `background` is for long builds.
  `query_build` reads TASKS, TESTS, FAILURES, PROBLEMS and CONSOLE; `wait_build` waits.
- Every tool takes `projectRoot`. The server has no configured default here, so pass the repository
  root — without it a call fails with `No Gradle project root configured`.
- `inspect_dependencies` shows the resolved graph and updates; `lookup_maven_versions` checks a
  release before you guess it.
- `read_dependency_sources` and `search_dependency_sources` open dependency, plugin, JDK and Gradle
  sources.
- `kotlin_repl` runs code against a source set; `gradle_docs` answers for the project's own Gradle
  version.
- After a failed build, read PROBLEMS before the console or the build files; prefer `--rerun` over
  `--rerun-tasks`.

**Source scopes.** `read_dependency_sources` and `search_dependency_sources` take exactly one
scope, and a source set is not a configuration: `projectPath: ":ui-app"` for a project's
dependencies, `configurationPath: ":ui-app:runtimeClasspath"` for one resolved configuration,
`sourceSetPath: ":ui-app:main"` for a source set (a project's plugins are `":buildscript"` or
`":ui-app:buildscript"`), `gradleOwnSource: true` for Gradle itself. A source set passed as
`configurationPath` fails with `Configuration 'main' not found`; when several scopes are given, the
last in that order wins.

**Declaration search.** `search_dependency_sources` with `searchType: "DECLARATION"` is
case-sensitive and matches declaration names, not code: `name:VirtualList` for simple names,
`fqn:com.vaadin.flow.component.virtuallist.VirtualList` for one type, `fqn:com.vaadin.*` for a
package, `/regex/` against FQNs, plus `*`/`?` wildcards. A stray word is a search term: the query
`class VirtualList` returns every `_class` field in the JDK, Jackson and Lombok. Use the field
prefix.

**Compile warnings.** `gtfsynq.java-conventions` compiles every module and its tests with
`-Xlint:unchecked,deprecation`, so javac prints `file:line` and `query_build` with
`kind: "PROBLEMS"` reports a located problem instead of the unanchored summary note
(`... uses unchecked or unsafe operations`) it reported before. Treat a new one as a defect to fix:
the build stays green while one stands, so nothing else will flag it. An unavoidable cast is
suppressed at the narrowest declaration with `@SuppressWarnings("unchecked")`, never by dropping the
flag for a module. `-Xlint:all` and `-Werror` are off; a category outside the two above still
appears only in the console, via `query_build(buildId, kind: "CONSOLE", query: "(warning|Note:)")`.

**App lifecycle.** This is the server that owns an app started through Gradle: `gradle` with
`background: true` returns a Build ID, `wait_build` with a `waitFor` regex waits for the startup
line (`Listening on|Installed features|started in`), `stopBuildId` stops it, and `query_build` reads
its console afterwards. Prefer it for `:ui-app:quarkusDev`, where the Vaadin frontend build is part
of the output you need to see. `quarkus-agent` is the alternative when the point is to drive a
backend app through its Dev MCP tools; see below.

**Behaviour, not configuration.** For questions of what a library *does* rather than what it declares,
`read_dependency_sources` is the answer — vendor docs routinely omit the side effects (see `vaadin`
above for an example).

**Fallback:** `./gradlew`.

## lathe

**Use** for **every Java edit**, not only renames: look the symbol up before touching it and
verify the result after. That means `outline` / `describe_symbol` / `get_definition` before editing,
`analyze_change` / `find_references` before a signature or shared-behaviour change, `rename_symbol`
for a rename, and `fix_imports` + `format_file` + `verify_change` afterwards. Start with
`workspace_summary` in an unfamiliar project.

The server needs the generated `.lathe/` directory. Setup, sync, the tool rules and result-note
handling are in [Lathe setup](lathe.md); the required sequence is
[Every Java edit](lathe.md#every-java-edit).

**Fallback:** only when `.lathe/` cannot be produced after a sync — `rg` plus `./gradlew
spotlessApply` and the module's compile/test tasks, reported as unverified by Lathe.

## quarkus-agent

**Use** when a Quarkus app must be started, attached to, restarted or read, or when the task needs
Quarkus docs or extension patterns. Requires JBang; the first docs search builds an index.

- `quarkus_skills` before backend code, and `quarkus_searchDocs` with `projectDir` for a Quarkus
  question.
- `quarkus_start` when the agent should own the process; `quarkus_attach` when the app already runs
  in a terminal. Ports: `api-app` 8080 (default), `ingest-app` 8081, `store-app` 8082, `ui-app`
  8083.
- `quarkus_searchTools` then `quarkus_callTool` proxies the running app's Dev MCP, available at
  `http://localhost:<port>/q/dev-mcp` in `%dev` only.
- An attached app stays owned by the caller: `quarkus_stop` only detaches, and restart/logs go
  through the `devui-logstream_*` tools.
- Keep `clean` out of a running dev mode; it deletes the test classes the runner needs.

**App lifecycle.** `quarkus_start` owns the process, so it is the right choice for `api-app`,
`ingest-app` and `store-app`, where the next step is a Dev MCP tool (config, tests, extensions) and
the app's own log is the interesting output. For `ui-app` in Gradle dev mode prefer the `gradle`
server above: its Build ID, `wait_build` and console cover a Vaadin frontend build that this
server's log does not. `quarkus_attach` covers an app someone else started, whichever you pick.

**Fallback:** the extension skill or docs, and run the app in a terminal.

## grafana

**Use** to validate provisioned dashboards and queries against the local Grafana stack. The server
runs read-only (`--disable-write`).

- `search_dashboards` → `get_dashboard_summary` → `get_dashboard_panel_queries` →
  `check_datasources_health` → `run_panel_query`.
- `query_prometheus` and `query_prometheus_histogram` for ad-hoc PromQL; `list_datasources` for
  UIDs.
- The wrapper runs `uvx mcp-grafana` and sources the credentials from `.env`; Grafana must be on
  `localhost:3000`.
- Dashboard changes go through the files under `monitoring/grafana/dashboards/`; Grafana reloads
  them.

**Fallback:** validate the JSON with `jq` and inspect the provisioning files.

## podman

**Use** for container and image state on the host: what runs, its logs and ports, networks,
volumes, and starting or stopping a single container. Needs `npx` and a running Podman socket or
CLI.

- Read: `container_list`, `container_inspect`, `container_logs`, `image_list`, `network_list`,
  `volume_list`.
- Start or stop: `container_run` (image, environment and ports only) and `container_stop`.
- `container_remove`, `image_remove`, `image_push`, `image_build` and `image_pull` mutate host
  state. Stop or remove only containers you started, and leave images shared with the host in
  place.
- Bring the stack up with `podman-compose` or `docker compose`; this server has no compose support.

**Fallback:** the `podman` CLI.

## playwright

**Use** to drive the running console in Google Chrome for visual checks and screenshots.

- Enabled in `.mcp.json`, so it loads with the other servers; set `"disabled": true` on the entry
  (or disable it in the client) if you would rather it stayed out of the tool list, then reload.
- Chrome must be installed at `/opt/google/chrome/chrome` (`npx playwright install chrome` on a
  bare machine); the system Chromium at `/usr/bin/chromium` is not used. If `browser_navigate`
  reports `Chromium distribution 'chrome' is not found`, install Chrome and retry; the server
  spawns the browser per call, so no restart is needed.
- The server runs headed by default; add `"--headless"` to its `args` to keep it off-screen.
- Artifacts: the entry passes `--output-dir .playwright-mcp`, so files the server names itself go
  to that git-ignored folder. A `filename` you pass does **not** follow it — it resolves against
  the workspace root, so write `filename: ".playwright-mcp/timeline.png"`, never
  `filename: "timeline.png"`, or the file lands in the tree.
- `browser_take_screenshot` needs `scale` (`"css"` matches the viewport). There is no `clip`
  parameter: one passed anyway is dropped without an error and you get the whole viewport. Frame a
  region with `target`/`element` (an element screenshot) or `fullPage`, then crop with `read_image`
  and a rectangle inside that image's bounds. Prefer `browser_snapshot` for anything you only need
  to read or click.
- The console must be running (`./gradlew :ui-app:quarkusDev`, `http://localhost:8083`).

**Fallback:** headless Chromium,

```bash
chromium --headless --no-sandbox --window-size=1440,900 \
  --virtual-time-budget=15000 --screenshot=shot.png http://localhost:8083/metrics
```

## Tool names

Most clients prefix a tool with the server name, in one of these forms:
`vaadin_search_vaadin_docs`, `vaadin.search_vaadin_docs` or `mcp__vaadin__search_vaadin_docs`.
Check the client's naming, then call the tool suffix named above.

## Connecting a client

Clients that read `.mcp.json` or its `mcpServers` shape load it directly. Others translate the same
entries; the only parts to translate are a local server's executable and arguments, or a remote
server's URL.

| Client | Where to configure | How to map `.mcp.json` |
|---|---|---|
| Claude Code | `.mcp.json` at the project root | Loaded directly; approve the project servers once. |
| OpenCode V2 | `opencode.json(c)`, under `mcp.servers` | A local entry becomes `type: "local"` with `command: [executable, ...args]`; a remote entry becomes `type: "remote"` with `url`. Use `environment`, `cwd` and `disabled` as needed. Server names do not go directly under `mcp`. |
| Zed | `.zed/settings.json`, under `context_servers` | Already checked in with the same servers; keep it in sync when `.mcp.json` changes. Zed disables an entry with `"enabled": false`, where the other clients use `"disabled": true`. |
| Cursor | `.cursor/mcp.json` (project) or `~/.cursor/mcp.json` (global) | Same `mcpServers` shape; copy the entries. |
| VS Code (Copilot agent mode) | `.vscode/mcp.json` | Uses `servers` instead of `mcpServers`; stdio entries take `type: "stdio"`, remote entries `type: "http"`. |
| Codex CLI | `~/.codex/config.toml` | `[mcp_servers.<name>]` with `command` and `args` for a local server, or `url` for a remote one. Keep user config uncommitted. |

If your client is not listed, consult its MCP documentation; every client also has its own enable
or approval step the first time a project's servers are used.

## Shared setup

- Relative commands (`.lathe/lathe-mcp-launcher.sh`, `scripts/run-grafana-mcp.sh`) resolve from the
  repository root, so start the agent there. The Lathe launcher also walks up from its working
  directory to find `.lathe/`.
- Local servers start when the client starts or reloads. After changing `.mcp.json` or a wrapper
  script, restart or reload the client so it picks up the new command and tool list.
- Four entries float: `@playwright/mcp@latest` and `podman-mcp-server@latest` through `npx`, and the
  JBang aliases `gradle-mcp@rnett` and `quarkus-agent-mcp@quarkusio`. Each resolves to the newest
  release when the client starts, so a tool's arguments can change between sessions with nothing in
  the repository changing. Pin a version in both files when that gets in the way, and record it
  beside the finding it explains; Renovate reads neither `.mcp.json` nor the JBang aliases, so a pin
  is manual until a custom manager covers it.
- Remote servers may ask for an OAuth sign-in the first time.
