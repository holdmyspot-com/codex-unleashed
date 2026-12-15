# Windows Git subprocesses start running

- Applies to: the whole queue, on upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: none; the patch changes `codex-rs/utils/pty/src/win/job.rs`, its `job_tests.rs` and `codex-rs/git-utils/src/git_process.rs`, which no other patch touches.
- Source: a backport of upstream `openai/codex#66474` (`c1e167d84c`, merged 2026-12-08, after `rust-v0.174.0`). Drop this patch at the first port whose base contains that commit.

## Intent

`JobObject::spawn_background` starts a child suspended, assigns it to a job object and resumes it. If the parent exits between the spawn and the resume, the child stays suspended and keeps every inheritable handle of its parent. Upstream's own description of the change says the same: "If Codex exits unexpectedly between spawning a suspended Git process and resuming it, the process can be left suspended indefinitely."

`spawn_running_background` starts the child running (no console window), then attempts job assignment and keeps the running child when assignment fails. `git_process` uses it for its Git subprocesses.

## Cause of the failure it fixes

`codex-app-server` `suite::v2::connection_handling_websocket::websocket_disconnect_cancels_guardian_review_and_releases_thread` ends by killing the app-server while a guardian review is spawning `git config`. On a loaded Windows runner the kill sometimes lands between the suspended spawn and the resume. The `git.exe` left behind is suspended, has no live parent, and holds the app-server's inherited pipe handles. Evidence from Windows ARM64 runs of `rust-v0.174.0` (archive of run `49207610844`, every CPU loaded, `--retries 0`):

- Three probe runs (`49312666230`, `49312694501`, `49312722973`) each hung at iteration 30, 176 and 88 of 400. In each, the stuck test process had one `tokio-rt-worker` thread blocked in `WaitForSingleObjectEx`, which is tokio's blocking pool reading the child's stderr pipe. The suspended `git.exe` held two pipe handles that the test process no longer holds (the app-server's stdout and stderr write ends), plus copies of the test process's own inheritable handles.
- Without end of file on that pipe the test's Tokio runtime cannot shut down, so the test ends only when nextest terminates it at 60 seconds.
- The same hang appeared on the patch-free build (run `49170275794`), so the queue does not cause it.

## Red phase

- The `job_tests.rs` change adds a forced assignment failure to the Windows background launch test and calls `spawn_running_background_with`, which does not exist at `rust-v0.174.0`, so the test does not build without the patch's `job.rs` change.
- Stress proof on the patched queue: runs 49318745643, 49328109521 and 49328116207 (Windows arm64, 400 iterations
  each under full CPU load, `websocket_disconnect_cancels_guardian_review_and_releases_thread`) each passed 400 of
  400 iterations. The same stress runs without this patch hung in all three of three attempts, at iterations 30, 88
  and 176 (runs 49312666230, 49312694501 and 49312722973).
