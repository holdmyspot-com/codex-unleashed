# Collapsed tool activity

- Applies to: upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.
- Prerequisites: [base-configuration/codex-unleashed-configuration.patch](../base-configuration/codex-unleashed-configuration.patch), then [issue-47390/expanded-diff-previews.patch](../issue-47390/expanded-diff-previews.patch).

## Intent

Group adjacent file reads and shell commands into a compact activity section.
During execution, show their counts, elapsed time, and a shortened preview of
the running command. Finished activity shows a short summary. Failed commands
remain identified, and the complete commands and retained output remain
available when expanded.

In the full-screen chat view, hovering over a collapsed section changes its
text from dark gray to light gray. Clicking the section expands it with a
light gray background. Clicking anywhere in that background collapses it.
Turn completion collapses the turn's sections, which can be reopened.

Visible assistant messages separate activity sections. User-entered shell
commands and other tool types retain their existing presentation. Mouse
interaction requires a terminal that supports mouse reporting and the
full-screen chat view. Terminal scrollback in inline mode does not support
these interactions; Ctrl+T provides the complete transcript.

## Dependencies and application order

Apply the [shared configuration patch](../base-configuration/README.md) and then the
[expanded diff previews patch](../issue-47390/README.md) before this patch. The
feature does not use expanded diff previews, but both patches register settings
in the same `[codex_unleashed]` table, schema definition and transcript layout,
so this patch is generated on top of them.

## Feature configuration

### Codex feature flag

The feature flag is stable and enabled by default:

```text
unleashed_collapsed_tool_activity  stable  true
```

Enable or disable the Codex feature flag with:

```text
codex features enable unleashed_collapsed_tool_activity
codex features disable unleashed_collapsed_tool_activity
```

If setting the flag in `config.toml` directly, put it under `[features]`:

```toml
[features]
unleashed_collapsed_tool_activity = true
```

### Project-specific `config.toml` property

Set the property under `[codex_unleashed]` in `~/.codex/config.toml` or the
project's `.codex/config.toml`:

```toml
[codex_unleashed]
collapsed_tool_activity = true
```

The property defaults to `false`, independently of the enabled feature flag.
Activity retains upstream's presentation until this property is `true`.
Grouping requires both the property and the feature flag. With the feature
flag disabled, the property has no effect and produces no unknown-key warning.
Undeclared fields in `[codex_unleashed]` retain the normal unknown-key warning.

Full-screen mode uses the upstream setting under `[tui]`:

```toml
[tui]
fullscreen_transcript = true
```

## Reproduction

Enable `collapsed_tool_activity` under `[codex_unleashed]`. Ask Codex to read
a file, run several short shell commands, and run a longer command that
produces output. Hover over and click its activity summary.
Click an output row or its background to collapse it. Expand the section while
the turn runs, then verify that turn completion collapses it and that clicking
the completed summary reopens its retained output.

## Verification

Run the focused checks from the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-features -p codex-config -p codex-core -p codex-tui -p codex-thread-manager-sample \
  -E 'test(/collapsed_tool_activity|codex_unleashed|config_schema_matches_fixture/)'
```

The checks cover the default off state, explicit project opt-in, disabled
feature flags, normal unknown-key handling, live shell notifications, elapsed-time
updates, narrow failure summaries, mouse hover and clicks, turn completion,
resumed history, and retained output. Each check expects all selected tests
to pass. `config_schema_matches_fixture` verifies that the published configuration
schema matches the generated schema.
Selecting `codex-thread-manager-sample` builds its direct configuration
initialization with the project's default setting.

## Formatting

Run from the patched upstream checkout root:

```sh
just fmt-check
```

The check expects all upstream formatter groups to pass. It supplies the Rust
import-formatting options required by CI; plain `cargo fmt -- --check` does
not establish the same result. Verify the emitted patch in a fresh checkout of
the declared base with its documented prerequisites applied.

## Upstream status

This is a downstream presentation feature. The patch uses upstream's
full-screen transcript and tool-disclosure controls.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `collapsed-tool-activity.patch`: RED PROVEN (compile level: the new tests do not compile without the production change). The new tests fail to compile without the production change and pass 13/13 with it (run 48495639620).
