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
- **All Java code intelligence and every Java edit → `lathe`**, a rename included. Do not use
  `grep` or guess at overloads for Java symbol questions:
  - orient with `workspace_summary`; inspect structure or locate a symbol with `outline`,
    `search_symbols`, `get_definition` and `describe_symbol` before editing;
  - scope a signature, field, override or shared-behaviour change with `analyze_change`,
    `find_references`, `find_implementations` and `call_hierarchy`;
  - rename only with `rename_symbol`, which rewrites declarations, overrides and call sites;
  - after every edit, even a one-line change, run `format_file` on each touched file,
    `verify_change` with no arguments, and `run_test` on the tests that cover it; use
    `fix_imports` for newly referenced types and `get_diagnostics` for compiler warnings/errors.
  [Every Java edit](docs/lathe.md#every-java-edit) is the sequence; a fresh clone needs
  `./gradlew latheSync -Plathe.capture.only=true --continue` first. If the server cannot start,
  run the sync; only when `.lathe/` cannot be produced fall back to text search and Gradle, and
  report the change as unverified by Lathe.
- A Quarkus app's lifecycle, Dev MCP tools, docs or extension patterns → `quarkus-agent`.
- A dashboard, panel query, datasource or PromQL check against local Grafana → `grafana`.
- Container, image, network or volume state → `podman`.
- The running console in Chrome → `playwright`.

Each server is optional: when it is unavailable, use its fallback in [MCP servers](docs/mcp.md) and
keep the change moving. `grep` answers non-Java questions — a resource string, a file to open; a
Java symbol question goes to `lathe`.

## Editor tools (ACP)

Apart from the MCP servers above, use the tools the editor hands you over ACP — reading, editing
and searching files, running commands in the terminal, and the client's other tools — instead of
any internal or built-in equivalents. When an editor tool and an internal one can do the same
job, the editor's wins: it works on the same open buffers and workspace the user sees. The MCP
servers in [`.mcp.json`](.mcp.json) are the only exception — they are configured for this project,
so keep reaching for them as [MCP servers](docs/mcp.md) describes.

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
