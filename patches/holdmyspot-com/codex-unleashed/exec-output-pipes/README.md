# `codex exec` output pipes

- Applies to: upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: every earlier patch in the queue.
- Patch: `close-output-on-exit.patch`.

## Intent

A script that reads the output of `codex exec` gets the end of that output when `codex exec` exits, also while a
background program that `codex exec` started is still running.

## Failing condition

On Windows, a program that is started with redirected output still inherits every inheritable handle of its parent,
including the parent's own output pipes. With plugins on, `codex exec` starts a `git` that fetches the curated plugins
from github.com. When github.com accepts the connection and does not answer, that `git` outlives `codex exec` and holds
the pipes open, so the script that reads them keeps waiting.

## What changed

On Windows, `codex exec` marks its standard input, output and error handles as not inheritable before it starts
anything. A child that is meant to share one of those streams still receives it, because Rust duplicates the handle for
that child. Other platforms are unchanged.

## Red phase

- `suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs`, with the test added and the fix left out,
  on Windows x64: failed on both tries with "the output of codex-exec stayed open after its run"
  ([run 53094527644](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53094527644)).
- The same test on Windows Arm64, with the fix left out: failed on both tries
  ([run 53110031420](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53110031420)).

## Green phase

- `suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs`, with the patch applied, on
  Windows Arm64: passed ([run 53110031420](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53110031420)).
- The same test on Windows x64: passed ([run 53111157603](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53111157603)).
