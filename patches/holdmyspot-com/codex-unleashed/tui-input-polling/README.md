# TUI input polling under CPU load

- Applies to: upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.
- Prerequisites: the rest of the queue up to and including `flaky-tests/daybreak-exec-sse-server.patch` (patch 147). The patch changes `codex-rs/tui/src/tui/event_stream.rs` and `codex-rs/tui/src/tui.rs`, which no later patch touches, and adds `codex-rs/tui/src/tui/input_reader.rs`.

## Intent

Keep the TUI's main thread running during startup when every CPU core on the host is busy.

Crossterm's `EventStream::poll_next` begins each poll by locking its global event reader with a zero timeout. Its reader thread holds that lock while it waits for input (in `kevent` on macOS), so the attempt goes through parking_lot's `lock_slow`, which spins and calls `thread_yield` before it gives up. On a loaded Mac each `swtch_pri` lowers the calling thread's priority. A live Intel runner with a `nice -n 19 yes` process on every core had the main thread in `StartupDraftPump::run_until` -> `TuiEventStream::poll_crossterm_event` -> `EventStream::poll_next` -> `try_lock_event_reader_for` -> `SpinWait::spin` -> `swtch_pri` for 385 of 389 samples, and it ran for about 0.4 s of CPU in 48 s. The `tui-all-test` startup tests then missed their 30 second readiness wait. Unmodified upstream fails the same way.

With this patch `CrosstermEventSource` owns an `InputReader`: one thread that waits for input in 20 ms slices with `crossterm::event::poll`, takes each event with `crossterm::event::try_read`, and sends it through a bounded tokio channel. The event stream only polls that channel, so no consumer touches the event reader's lock, and tokio's receiver guarantees the wakeup. A first version gated the polls of `EventStream` on its own wake. It removed the startup stall, but the PTY trust test (`directory_trust`) then lost keystrokes on the loaded Intel runner, so the patch no longer uses `EventStream`, its hand-off of a waker to a background task, or the mio waker that it fires on drop.

Dropping the source stops the thread within one slice and drops the channel, so pausing input still hands stdin off. At most two events that the thread had already taken from the terminal are lost at a pause; callers discard or flush typeahead then. The Windows key-sequence decoder wraps the reader, and the source reasserts the console's input-record mode before it starts the thread.

## Feature configuration

### Codex feature flag

None. This behavior is always on and has no Codex feature flag.

### Project-specific `config.toml` property

None. This patch adds no `config.toml` property or section.

## Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-tui -E 'test(/tui::input_reader::tests/) | test(/tui::event_stream::tests/)'
just fmt-check
```

The unit tests expect the reader to deliver events in order, including events that arrive before the first poll, to wake a consumer whose poll was pending when the event arrived, to deliver an input error and then end the stream, and to stop its thread when it is dropped idle or with a full queue.

On the Intel macOS Bazel workflow, `baseline-macos-bazel-tests.yml` with `targets` set to `//codex-rs/tui:tui-all-test //codex-rs/tui:tui-unit-tests`, `stress_targets_together`, `stress_count` 5 and `stress_runs_per_job` 5 loads the runner as the failing runs did; the run without this patch is the control.

No native build or test has run on this version of the patch yet.
