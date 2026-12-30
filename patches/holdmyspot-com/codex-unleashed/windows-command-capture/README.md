# Windows command capture

Patches to the Windows sandbox's command capture and its platform guards.

- Applies to: the queue in `patches/README.md`, on the upstream tag named there.
- Prerequisites: every earlier patch in the queue.
- Patches: `partial-output-errors.patch`, `platform-guards.patch`.

## Behavior on a capture failure

- `command/exec` returns an error whose `data` holds `exitCode`, `stdout` and `stderr` as recovered, in the shape of a
  successful response.
- The aggregated output of a shell command keeps stderr when stdout alone would fill the output limit.
- The sandbox log records success only for a command that exited with 0 and whose output was fully captured.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `partial-output-errors.patch`: RED VIA NEW TEST. Upstream's version has no way to inject a failing pipe read, so the four `capture_output_drain_into_*` tests call the patched reader loop directly with scripted pipe results. All 18 `capture_output*` tests pass with the patch. With the loop changed to treat every peek or read error as a closed pipe, `capture_output_drain_into_reports_peek_error` and `capture_output_drain_into_reports_read_error` fail (debug session of Windows ARM64 run [51553714075](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/51553714075)). The other tests call the patch's new API, so on upstream's version they fail to build. For the three behaviors under "Behavior on a capture failure", run [52689783006](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52689783006) on Windows x64 reverts each behavior's code in the patched queue: `capture_failure_returns_the_recovered_output`, `windows_capture_conversion_obeys_output_caps` and `only_a_fully_captured_zero_exit_is_a_success` all fail, and all pass with the patch.
- `platform-guards.patch`: RED PROVEN (local run on our machine). On Linux, `RUSTFLAGS=-Dwarnings cargo check --release -p codex-windows-sandbox` fails without this patch with six dead-code errors in `capture.rs` and passes with it.
