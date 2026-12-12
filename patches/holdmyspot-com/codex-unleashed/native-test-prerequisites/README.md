# Native test prerequisites

Apply these two prerequisites after queue entry 82, in the order shown. They repair test compilation or scheduling prerequisites needed by the platform checks.

| Queue entry | Correction | Original source change | Exact predecessor |
| --- | --- | --- | --- |
| 92 | Construct byte streams explicitly in the Unix signal test while preserving its signal assertions. | `cf896648ede752dd665635839687edc83b9aad9b` | Queue 91, ending at `windows-command-capture/platform-guards.patch`. |
| 93 | Reserve all configured nextest slots for the macOS ARM64 deep-home daemon test while retaining external CPU stress and the existing four-minute outer bound. | `38d7c278a287c83506ae3c844b192674ce33fd49` | Entry 92. |

The source packaging for each entry was accepted at its listed source identity before the `fail_closed_fallbacks` patches and `windows-shell-snapshot-test-imports.patch` were removed from the queue; the queue numbers above are the ones after that removal, and entry 83 was regenerated on top of the reworked `windows-command-capture/partial-output-errors.patch`. The Windows native compile, Clippy, and behavior checks remain unrun. The final registered hosted macOS ARM64 stress gate and full revised queue acceptance also remain pending.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `compile-byte-streams.patch`: RED PROVEN (local run on our machine). Without this patch `cargo check --tests -p codex-core` fails on Linux with three `StreamOutput::default` errors in `exec_tests.rs`; with it the test target compiles.
- `macos-arm64-deep-home-scheduling.patch`: RED PROVEN. Verified on macOS ARM64 (runs 48482514355 patched, 48482537352 control with only this override withheld): without the override `bootstrap_updater_is_ready_in_deep_codex_home` failed with 'daemon updater timed out before becoming ready' (97.7 s) under CPU load; with it, 14 of 14 daemon tests passed in 4 stress iterations.
