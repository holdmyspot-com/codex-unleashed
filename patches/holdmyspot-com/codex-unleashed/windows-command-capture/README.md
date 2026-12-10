# Windows command capture

Patches to the Windows sandbox's command capture and its platform guards.

- Applies to: the queue in `patches/README.md`, on the upstream tag named there.
- Prerequisites: every earlier patch in the queue.
- Patches: `partial-output-errors.patch`, `platform-guards.patch`.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `partial-output-errors.patch`: NO RED POSSIBLE. Every new test (14 `capture_output_*` in `capture_tests.rs`, 12 `windows_capture_*` in `exec_tests.rs`) calls the patch's new API, so on upstream's version they fail to build, which is a missing API, not a behavior failure. Upstream's own `capture_pipe_writer_close_is_eof_after_captured_bytes` passes with and without the patch, and no deterministic way exists to make a pipe read fail after a prefix without a production hook. No run was made.
- `platform-guards.patch`: RED PROVEN (local run on our machine). On Linux, `RUSTFLAGS=-Dwarnings cargo check --release -p codex-windows-sandbox` fails without this patch with six dead-code errors in `capture.rs` and passes with it.
