# Baselines for upstream rust-v0.174.0

| Files | Source run | Executed / failed |
| --- | --- | --- |
| `linux.json`, `linux-remote.json` | [48702784430](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48702784430) (unpatched; reports of the 9 shards, written with `compare-test-baseline --write-baseline`) | 25992/6, 25992/125 |
| `windows-x86_64.json` | [48775279863](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48775279863) (unpatched, 4 shards) | 24523/7, 2 timed out |
| `windows-aarch64.json` | [48775284786](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48775284786) (unpatched, 11 shards) | 24523/12, 4 timed out |
| `macos-x86_64.json`, `macos-aarch64.json` | [49094782486](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/49094782486) (the dry run of the patched queue, 9 shards each; the only failure is the codex-v8-poc typed-array test, whose cause is recorded below) | 26058/1 each |

## Causes recorded for baselined failures

- `windows-aarch64.json`: `unified_exec_mxc_powershell::mxc_exec_command_starts_powershell::unreadable_ancestor`.
  The test asserts that a denied directory cannot have its attributes read. The ProcessContainer backend of
  microsoft/mxc (sdk c66201839d63) allows that read whenever the policy also grants the volume root read-only,
  which Codex adds implicitly. Without the volume-root grant the denied directory stays denied. It is not caused
  by the writable child. Reported as microsoft/mxc#1995. On Windows x86_64 the test returns early because native
  MXC is unavailable there, so it never exercises this.
- `codex-v8-poc` `reads_typed_array_contents_with_the_compiled_binding_size` (Linux, macOS): the published
  rusty_v8 binding reports a byte length of 0.
- `windows-aarch64.json`: `codex-exec-server::capability_discovery sandboxed_discovery_batches_roots_without_combining_different_permissions`.
  Observed on a Windows arm64 runner: the test passes alone and with the whole binary when the temp directory is on
  `C:`, and fails with `failed to scan capability root ...: Access is denied. (os error 5)` when `TEMP` and `TMP` are
  on `D:\a\_temp\tmp`, which is where CI puts them (`RUNNER_TEMP=D:\a\_temp`). The sandbox denies the scan of roots
  under the `D:` temp directory. Not yet separated from the volume-root grant behavior in microsoft/mxc#1995.
- `windows-aarch64.json`: `codex-exec-server::exec_process windows_sandbox::tmpdir_uses_command_environment_over_rpc::mxc`.
  Observed: it fails with temp on `C:` and on `D:`, so it does not depend on the drive. The child reports the
  ProcessContainer's private `...\Packages\sandbox.{...}\AC\Temp` as `TEMP` instead of the temp directory the command
  supplied, and the launch reports `Access is denied` on stderr. microsoft/mxc#1844 documents the redirect of `TEMP`
  and `TMP` into that private directory; #1730 discusses the per-command TEMP and a caller-supplied directory. I have
  not shown that a caller-supplied `TEMP` is meant to win. On Windows x86_64 the test returns early.
  A temp directory on `C:` would avoid the `capability_discovery` failure, but `.github/scripts/run-windows-selected-test.sh`
  records that with the temporary files on the system drive 10 Windows ARM64 tests that start commands timed out on
  both tries (runs 46887839500 and 46887853101), so the entry stays baselined instead of moving the temp directory.
