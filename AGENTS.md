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
regardless of vendor. Use those entries instead of inventing your own set: clients that speak the
`mcpServers` format can load the file directly, and the per-client mapping (Claude Code, OpenCode,
Zed, Cursor, VS Code, Codex CLI) is in
[docs/development.md](docs/development.md#configured-mcp-servers). The servers are optional
helpers; if one is unavailable, fall back to `./gradlew`, the scripts under `scripts/` or the
source, and do not block a change on MCP availability.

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
