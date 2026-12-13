# Baselines for upstream rust-v0.174.0

| Files | Source run | Executed / failed |
| --- | --- | --- |
| `linux.json`, `linux-remote.json` | [48702784430](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48702784430) (unpatched; reports of the 9 shards, written with `compare-test-baseline --write-baseline`) | 25992/6, 25992/125 |
| `windows-x86_64.json` | [48775279863](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48775279863) (unpatched, 4 shards) | 24523/7, 2 timed out |
| `windows-aarch64.json` | [48775284786](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48775284786) (unpatched, 11 shards) | 24523/12, 4 timed out |
| `macos-x86_64.json`, `macos-aarch64.json` | not yet recorded: unpatched run 48775275283 is queued | |

## Causes recorded for baselined failures

- `windows-aarch64.json`: `unified_exec_mxc_powershell::mxc_exec_command_starts_powershell::unreadable_ancestor`.
  The test asserts that a denied directory cannot have its attributes read. The ProcessContainer backend of
  microsoft/mxc (sdk c66201839d63) allows that read whenever the policy also grants the volume root read-only,
  which Codex adds implicitly. Without the volume-root grant the denied directory stays denied. It is not caused
  by the writable child. Reported as microsoft/mxc#1995. On Windows x86_64 the test returns early because native
  MXC is unavailable there, so it never exercises this.
- `codex-v8-poc` `reads_typed_array_contents_with_the_compiled_binding_size` (Linux, macOS): the published
  rusty_v8 binding reports a byte length of 0.
