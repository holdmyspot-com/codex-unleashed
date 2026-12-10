# Empty workspace roots launcher dependencies

- Applies to: the queue through `old-main-test-fixes/windows-markdown-fixture.patch`, on upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: none; the patch changes only `codex-rs/exec-server/tests/exec_process.rs`.
- Tracking: https://github.com/holdmyspot-com/codex-unleashed/issues/66

## Intent

`codex-exec-server::exec_process remote_process_preserves_empty_workspace_roots` ran its fixture with an empty
environment, so the sandbox launcher could not find its dependencies. The command never ran, and the test passed
without proving that the empty-roots policy denied it.

The patch gives the fixture `PATH`, uses a Minimal policy with project roots, and asserts `exit_code == Some(1)` and that
stderr names the file.

## Red phase

- `provide-empty-roots-launcher-dependencies.patch`: RED PROVEN. Run 48602123775 (baseline-linux-tests, red phase,
  `exec_process.rs` restored to the queue's version with the patch's assertions kept): the test failed on both tries
  (0.56 s and 0.40 s). The patched tree passed in the same run. Upstream's version on our build server (control run
  48602340888) passes the original test, because the original asserts too little.
