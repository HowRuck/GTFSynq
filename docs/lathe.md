# Lathe setup

Lathe is the repository's Java code intelligence server: definitions, references, rename, call
hierarchy, diagnostics and formatting, answered by `javac` on the build's own classpath. It is
registered as `lathe` in [`.mcp.json`](../.mcp.json) and [`.zed/settings.json`](../.zed/settings.json),
but the server cannot start until the generated `.lathe/` directory exists.

Upstream: <https://github.com/ag-libs/lathe>. The [Gradle guide](https://github.com/ag-libs/lathe/blob/main/docs/guide/gradle.md)
applies here; the [agent guide](https://github.com/ag-libs/lathe/blob/main/docs/guide/ai-agents.md)
covers MCP registration.

## Requirements

- The settings plugin is declared in `settings.gradle.kts` (`io.github.ag-libs.lathe` 0.4.0). The
  server version comes from the build, not from the editor client.
- Gradle 8.8 or newer with the daemon on JDK 17 or newer; the wrapper and `gradle.properties`
  already satisfy this.
- `.lathe/` is generated build output: it is git-ignored, never committed and never reviewed.
- CI runs with the `CI` variable set, which turns Lathe off for that build. A machine where
  `.lathe/` exists keeps Lathe on.

## When to run the sync

`.lathe/` does not exist in a fresh checkout. Run the sync whenever the capture is missing or out
of date:

| Situation | Run the sync? |
|---|---|
| Fresh clone, fresh worktree or CI checkout | **Yes** — `.lathe/` and `.lathe/lathe-mcp-launcher.sh` are absent, so the `lathe` server fails to start. |
| The `lathe` server reports that its command or launcher is missing | **Yes** |
| `settings.gradle.kts`, `build.gradle.kts`, the module layout or the Java toolchain changed after `.lathe/workspace.json` was written | **Yes** |
| Dependencies or compiler settings changed | **Yes** — a later sync also picks up new dependencies. |
| The Lathe plugin version changed | **Yes** |
| `lathe-style.json` changed | **Yes** — a formatter change applies when the sync finishes. |
| An ordinary source edit while the server is running | No — the server recompiles the changed files itself |

When in doubt, check whether build wiring changed after the capture was written:

```bash
test -f .lathe/workspace.json && find settings.gradle.kts build.gradle.kts build-logic modules \
  -name '*.gradle.kts' -newer .lathe/workspace.json -print
```

## Command

```bash
./gradlew latheSync -Plathe.capture.only=true --continue
```

- `latheSync` captures the workspace and writes `.lathe/`, including the MCP launcher
  `.lathe/lathe-mcp-launcher.sh` and the language-server launcher `.lathe/lathe-launcher.sh`.
- `-Plathe.capture.only=true` is the capture-only mode this repository uses, so a full build is
  not required just to enable the server.
- `--continue` lets Gradle capture the other projects when a test task rejects skipped tests, so
  `.lathe/` can be complete even when such test tasks end failed. It does not excuse compile
  errors: fix those first, because one can stop the build before Lathe finishes setting up, or
  before a later sync picks up a new dependency.

After the first build, `.lathe/lathe-sync.sh` repeats the sync with the same Gradle distribution,
JDK and init scripts that produced the capture:

```bash
.lathe/lathe-sync.sh            # refresh the workspace
.lathe/lathe-sync.sh --tests    # also record test launches
```

The script does not replay arbitrary `-P` or `-D` arguments; put properties every build needs in
`gradle.properties`.

To update Lathe, change the plugin version in `settings.gradle.kts` and run the sync. With Gradle
the new plugin version makes the build compile again, so every source set is recorded with the new
version.

## MCP registration

- Server name `lathe`, **stdio** transport, command `.lathe/lathe-mcp-launcher.sh` on Linux or
  macOS (`cmd.exe /d /s /c .lathe\lathe-mcp-launcher.cmd` on Windows).
- The working directory must be the repository root, so the relative launcher path resolves. The
  launcher itself walks up from its working directory, so clients that start it from a module
  subdirectory still find `.lathe/`.
- [`.mcp.json`](../.mcp.json) already registers it; other clients map that entry as described in
  [Connecting a client](mcp.md#connecting-a-client).
- After a sync, reload or reconnect the client so it starts the regenerated launcher, then call
  `workspace_summary` to confirm the project loaded.

## Every Java edit

Lathe has no write tool: the edit itself is still made with the editor, and Lathe is the layer that
decides where the edit belongs and proves it landed. **Every Java edit is bracketed by Lathe**,
including a one-line change in a single file — not only renames. Use Lathe for all of its
functionality, not only the post-edit check: every Java symbol/structure question and scoping
decision goes to `outline`, `search_symbols`, `get_definition`, `describe_symbol`,
`find_references`, `find_implementations`, `call_hierarchy` and `analyze_change` instead of text
search or guessing.

1. **Locate before editing.** `outline` the file, or `search_symbols` then `get_definition`, so the
   edit lands on the real declaration rather than a same-named one.
2. **Scope the change.** Before a signature, field, override or shared-behaviour change, run
   `analyze_change`; use `find_references`, `call_hierarchy` and `find_implementations` where an
   overloaded or polymorphic name would fool a text search.
3. **Edit.** A rename goes through `rename_symbol`, which rewrites the declaration, every override
   and every call site across modules.
4. **Close the loop.** `fix_imports` when the edit uses new types, `format_file` on every file
   touched, `verify_change` with no arguments (it compiles the changed files and their callers in
   every module, and leads with errors), and `get_diagnostics` on a file for compiler
   warnings/errors.
5. **Test what the edit touches.** `run_test` replays a test class or method without a reactor
   build. Capture test launches with `.lathe/lathe-sync.sh --tests` when `run_test` reports none.

`grep` answers non-Java questions — a resource string, a file to open. A Java symbol question goes
to Lathe, which resolves overloads and same-named methods across modules, where text search cannot.

If the server cannot start, run the sync first (see [When to run the
sync](#when-to-run-the-sync)). If `.lathe/` still cannot be produced, say so in the hand-back, fall
back to `./gradlew spotlessApply` plus the module's compile and test tasks, and treat the change as
unverified by Lathe instead of quietly changing the rule.

How to call the tools:

- Positions are 1-based and must point at a name, not a keyword or whitespace; give the name as
  `symbol` with the `line` instead of counting the column (`outline` gives `line:column`).
- Start with `workspace_summary` if you do not know the module layout.
- Read the note at the end of a result: `Not compiled:` means fix the code; `Sync required:` and
  `Not checked:` give the command to run when a sync helps.

## Formatting

The repository formats with Spotless and open-java-format. On Gradle, Lathe cannot read Spotless's
settings, so [`lathe-style.json`](../lathe-style.json) declares the formatter: a `command-file`
engine that runs the project's own `spotlessApply` on just the edited file
(`-PspotlessIdeHook=%FILE%`). That keeps `format_file` byte-identical to `./gradlew spotlessApply`
at the cost of a Gradle run per format. If the formatter or its configuration changes, update
`lathe-style.json` and rerun the sync.

## Troubleshooting

- **The client cannot find the launcher.** Start the agent from the directory containing `.lathe/`,
  or run the sync first. The sync command is in [Command](#command).
- **A result says `Sync required`.** Run the suggested command from the build root to refresh the
  workspace. A build that did not reach the capture tasks can leave `.lathe/workspace.json`
  missing; until a full sync records the module graph, Lathe only checks the file's own module and
  refuses project-wide renames.
- **A result says `Not compiled`.** Fix the compiler error it reports and ask again. Until then,
  callers may still see the last version that compiled.
- **Another build or Lathe server is updating `.lathe/`.** Wait for it to finish, then ask again.
- **The server JDK is wrong.** The launcher uses `LATHE_JAVA_HOME` first, then the JDK recorded in
  `.lathe/java-home`, then `java` on `PATH`. Rerun the sync after changing the toolchain.

## Verify

```bash
test -x .lathe/lathe-mcp-launcher.sh && echo "lathe launcher ready"
```

Then call `workspace_summary` and let the first Java edit's lookup go through Lathe rather than
text search, as [Every Java edit](#every-java-edit) requires. Do not commit `.lathe/`; it is
generated locally and ignored by Git.
