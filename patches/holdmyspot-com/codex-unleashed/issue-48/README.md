# WSL masks keep an inherited procfs

- Applies to: the queue through `issue-66/provide-empty-roots-launcher-dependencies.patch`, on upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: none; the patch changes `codex-rs/linux-sandbox/src/bwrap.rs`, its `bwrap_wslg_tests.rs` and the
  `managed_proxy` probe tests.
- Tracking: https://github.com/holdmyspot-com/codex-unleashed/issues/48

## Intent

In `create_filesystem_args`, the WSL mask logic replaced `/proc` even when the caller inherits the PID namespace
explicitly and the inherited procfs must stay. The mask branch is now taken only when `!options.mount_proc &&
!options.inherit_pid_namespace`.

The `managed_proxy` probe changes (`CODEX_TEST_CALLER_PID`; readlink of root, cwd and fd/0 must fail; the legacy probe
is guarded by `test -e /proc/self/stat`) are carried from the old queue.

## Needs a real WSL host

The unit test `bwrap::wslg_tests::wsl_masks_preserve_proc_only_with_explicit_pid_inheritance` runs on any Linux host.
The `managed_proxy` end-to-end part exercises the fix only on a WSL host with the interop mask active. No CI runner
is a WSL host, so that part is unverified in CI.

## Red phase

- `wsl-explicit-pid-procfs.patch`: RED PROVEN for the unit test. Run 48602123775 (red phase, `bwrap.rs` restored to the
  queue's version): the new test failed on both tries; the patched tree passed. The `managed_proxy` end-to-end red
  NEEDS WSL and was not run.
