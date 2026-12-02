# TUI input polling under CPU load

- Applies to: upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.
- Prerequisites: the rest of the queue up to and including `flaky-tests/daybreak-exec-sse-server.patch` (patch 147). The patch changes `codex-rs/tui/src/tui/event_stream.rs` and `codex-rs/tui/src/tui.rs`, which no later patch touches, and adds `codex-rs/tui/src/tui/wake_gate.rs`.

## Intent

Keep the TUI's main thread running during startup when every CPU core on the host is busy.

Crossterm's `EventStream::poll_next` begins each poll by locking its global event reader with a zero timeout. Its reader thread holds that lock while it waits for input (in `kevent` on macOS), so the attempt goes through parking_lot's `lock_slow`, which spins and calls `thread_yield` before it gives up. On a loaded Mac each `swtch_pri` lowers the calling thread's priority. A live Intel runner with a `nice -n 19 yes` process on every core had the main thread in `StartupDraftPump::run_until` -> `TuiEventStream::poll_crossterm_event` -> `EventStream::poll_next` -> `try_lock_event_reader_for` -> `SpinWait::spin` -> `swtch_pri` for 385 of 389 samples, and it ran for about 0.4 s of CPU in 48 s. The `tui-all-test` startup tests then missed their 30 second readiness wait. Unmodified upstream fails the same way.

`EventStream` wakes its consumer when input arrives, so a poll that no wake preceded cannot find an event. With this patch `CrosstermEventSource` wraps the `EventStream` in `WakeGatedStream`, which polls it only for the first poll, after it has woken its consumer, and after it has returned an item. Every other poll returns `Pending` without taking the lock. Dropping the source still drops the `EventStream`, so pausing the stream still hands stdin off as before, and the Windows key-sequence decoder wraps the gated stream.

## Feature configuration

### Codex feature flag

None. This behavior is always on and has no Codex feature flag.

### Project-specific `config.toml` property

None. This patch adds no `config.toml` property or section.

## Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-tui -E 'test(/tui::wake_gate::tests/) | test(/tui::event_stream::tests/)'
just fmt-check
```

The unit tests expect a gated stream to poll its inner stream once without a wake, to poll it again after the inner stream wakes it and to wake its consumer, to poll it again after each item until it returns `Pending`, and to lose no wake that arrives between polls.

On the Intel macOS Bazel workflow, `baseline-macos-bazel-tests.yml` with `targets` set to `//codex-rs/tui:tui-all-test //codex-rs/tui:tui-unit-tests`, `stress_targets_together`, `stress_count` 5 and `stress_runs_per_job` 5 loads the runner as the failing runs did; the run without this patch is the control.

No native build or test has run on this patch yet.
