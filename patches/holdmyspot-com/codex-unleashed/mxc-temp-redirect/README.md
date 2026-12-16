# MXC replaces the temp variables

- Applies to: the whole queue, on upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: `flaky-tests/windows-sandbox-helper-sharing-violation.patch` (patch 55), which also edits `codex-rs/exec-server/tests/exec_process/windows_sandbox.rs`.
- Depends on: https://github.com/microsoft/mxc/issues/2014 (our observation: https://github.com/microsoft/mxc/issues/2014#issuecomment-7781028822). Drop this patch when that issue is resolved in a way that keeps a caller-supplied `TEMP` and `TMP`, and the case passes on a Windows arm64 runner without it.

## Intent

`windows_sandbox::tmpdir_uses_command_environment_over_rpc::mxc` in `codex-exec-server` starts a command in the MXC sandbox with an explicit environment whose `TEMP` and `TMP` name a command temp directory, and asserts that `%TEMP%` inside the command is that directory.

On Windows the `mxc` case carries `=> ignore["..."]`, which marks it ignored with the issue link as the reason. The `elevated` cases of the same test keep running.

The function already has `#[cfg_attr(not(windows), ignore = "requires a native Windows sandbox")]`. A second `#[ignore]` on the same function fails the build under `-D warnings` (`unused_attributes`), so the `mxc` case is declared twice: with the ignore under `cfg_attr(windows, ...)` and without it under `cfg_attr(not(windows), ...)`.

## Cause of the failure

Inside the MXC container Windows replaces `TEMP` and `TMP` (and `LOCALAPPDATA`) with the container's own package directory, `...\AppData\Local\Packages\sandbox.{GUID}\AC\Temp`, whatever the caller passes.

- Observed on a Windows arm64 runner (Windows 11 build 26200.9974) with a debug build: the launcher's environment block held the command temp directory for both variables and no `USERNAME`, and the command's `%TEMP%` was the container path.
- The MXC SDK at the pinned revision hands the environment block to `CreateProcessW` unchanged, and nothing in it sets `TEMP`. Windows does the replacement when it creates the process security environment.
- The failure is the same for an administrator and a standard user.
- Windows x64 runners skip the case (`skip_if_mxc_unavailable!`), so only arm64 runs it.
- Whether upstream's own runners show the same failure is unknown: their Windows arm64 runners are their own, and no upstream run that executes this test was found.

## Red phase

The unpatched case fails on our Windows arm64 runner (reproduced by hand on a held runner, run `48984967577`) and in the dry runs. A failure that comes from Windows cannot be fixed by a source change, so the patch's own effect is the ignore:

- `test-case` 3.4.1 (the version the queue's `Cargo.lock` pins) turns `=> ignore["reason"]` into `#[ignore = "reason"]` on that case alone. A scratch crate with two cases shows `test_case_1_mxc ... ignored, <reason>` and `test_case_2_elevated ... ok`.
- A first version with the ignore on the case unconditionally failed `cargo check -p codex-exec-server --tests` on Linux with `unused attribute` (duplicate `#[ignore]`). The `cfg_attr` form passes that check on Linux, and a scratch crate with `#![deny(warnings)]` shows both configurations: on a simulated Windows build `mxc` is ignored with the reason and `elevated` runs; elsewhere both are ignored with the existing reason.
- Not run: a Windows build of the test, which only a Windows runner can do.

## Removal check

At each port, drop the patch if the issue is resolved and the unpatched case passes on Windows arm64, or if upstream changed the test so that it no longer asserts on `%TEMP%` inside MXC.
