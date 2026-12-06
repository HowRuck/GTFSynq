# Agent Guidance

## Development workflow

Follow [`docs/development.md`](docs/development.md). It maps UI, database, Gradle, Quarkus and
frontend work to the matching skill under `.agents/skills/`, lists the repository conventions
that apply on top of that skill, and defines the verification checklist. Load the matching skill
before editing; where a skill's default conflicts with the development guide, the guide wins.
The skills are checked in under `.agents/skills/`, pinned by commit in `skills-lock.json`
(see [docs/development.md](docs/development.md)).

## MCP servers

`.mcp.json` at the repository root is the canonical MCP server list for every agent and editor,
regardless of vendor. [MCP servers](docs/mcp.md) says when to reach for each of the eight servers,
its first calls, prerequisites, fallback, tool-name forms and per-client mapping. Pick by task:

- Vaadin 25.4 API, component styling, theme tokens or dependency coordinates → `vaadin`; an add-on
  → `vaadin-directory`.
- A build, task, dependency, or JDK/Gradle source question → the `gradle` server plus the
  `using-gradle` skill for the workflow; `authoring-gradle-builds` when build files change and
  `advanced-gradle-dependencies` when resolution is the problem.
- **Every Java edit → `lathe`**, before and after the edit, not only renames: `outline` /
  `describe_symbol` the symbol before touching it, `analyze_change` / `find_references` before
  changing a signature or shared behaviour, `rename_symbol` for a rename, then `fix_imports`,
  `format_file` and `verify_change`. On a fresh clone or worktree, run
  `./gradlew latheSync -Plathe.capture.only=true --continue` first.
- A Quarkus app's lifecycle, Dev MCP tools, docs or extension patterns → `quarkus-agent`.
- A dashboard, panel query, datasource or PromQL check against local Grafana → `grafana`.
- Container, image, network or volume state → `podman`.
- The running console in Chrome → `playwright`; enable it in `.mcp.json` first.

Each server is optional: when it is unavailable, use its fallback in [MCP servers](docs/mcp.md) and
keep the change moving. Every Java edit goes through `lathe`: look the symbol up before touching
it and verify the result after, and use `grep` only for non-Java files, resource strings and
finding a file. The workflow, tool rules and result notes are in
[Every Java edit](docs/lathe.md#every-java-edit).

## Git

Never commit or push on your own. Leave changes in the working tree and only run `git commit`
or `git push` when the user explicitly asks for it in that turn. A request to fix or change
something is not a request to commit it.

## CI workflow naming

Every CI workflow must use **kebab-case** for names and identifiers —
lowercase words joined by single hyphens (`[a-z0-9]+(-[a-z0-9]+)*`).

This applies to all of the following in `.github/workflows/*.yml`:

- workflow file names, e.g. `images.yml`
- the workflow `name`, e.g. `name: images`
- job ids, e.g. `build-push:`
- job and step display names, e.g. `name: set-up-java`
- step ids, e.g. `id: build-native`
- matrix keys, e.g. `app: [api-app, ingest-app, ...]`

Reserved matrix entries `include` and `exclude` are exempt.

Do not use Title Case, snake_case or camelCase for these fields. When adding a
job or step, write its display name as a hyphenated imperative phrase, for
example `build-and-push-native-image` rather than `Build and push native image`.
