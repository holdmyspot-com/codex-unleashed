# Changelog

Changes to the Codex Unleashed patch queue, by the upstream `openai/codex` stable release the queue is based on. The
release notes of every fork release built on an upstream release include that release's section as "Changes".
Section headings are exactly `## Upstream rust-vX.Y.Z`, newest upstream release first; add a new release's section above the
existing ones.

## Upstream rust-v0.180.0

### Patches changed

- The patch queue applies on upstream `rust-v0.180.0`.
- `exec-output-pipes/close-output-on-exit.patch` (new): on Windows, a script that reads the output of `codex exec` no longer keeps waiting for background programs that `codex exec` started, such as the plugin sync's `git`.
- `dependency-upgrades/zbus-deadlock-advisory.patch` (new): moves `zbus` from 6.11.1 to 6.12.0, which fixes RUSTSEC-2026-0752.
- `linux-sign-in-storage/secret-service-6.patch` (new): on Linux, sign-ins are stored in the Secret Service through `secret-service` 6, which uses a `zbus` without RUSTSEC-2026-0740 and RUSTSEC-2026-0741. Items keep the attributes that earlier releases wrote.
- `issue-34776/avoid-slow-agent-switching-and-resume.patch` (removed): upstream `rust-v0.180.0` keeps each agent's screen when you switch away, and a switch that does have to redraw took under 0.05 s after 50 summaries without this patch. Switching back no longer leaves out history before the latest summary. The `unleashed_agent_fast_switching` feature no longer exists: a configuration that still sets it logs an unknown-feature warning, and `--strict-config` rejects it.

## Upstream rust-v0.174.0

### Patches changed

- `release-reproduction/windows-link-temporary-paths.patch` (new): the Windows debug files no longer record the compiler's randomly named temporary folder, which gave each build of the same source a different debug ID.
- `dependency-upgrades/package-tool-versions.patch` (new): release packaging uses Python 3.15, uv 0.14.0 and Zig 0.17.1, so the Linux programs are compiled with Zig 0.17.1 instead of 0.14.0.
- `release-reproduction/zig-header-paths.patch` (new): the Linux debug files no longer record the randomly named folder Zig was installed in, which differed between builds of the same source.
- `release-reproduction/windows-link-stamps.patch` (new): the Windows programs and libraries no longer record the time they were linked, which differed between builds of the same source.
- `release-reproduction/embedded-file-times.patch` (new): the programs no longer record the file times of the translation files that the `age` library embeds, which differed between builds of the same source.
- `release-voice-runtime/native-build-directory.patch` (new): the voice build uses the same working folder on every machine, so that the random folder name no longer makes the Linux and Windows voice libraries differ between builds of the same source.
- `release-voice-runtime/mirror-fallback.patch` (new): the Linux voice build downloads the musl source archive from a MacPorts mirror when `musl.libc.org` cannot be reached.
- `mxc-kill-with-codex/kill-launcher-with-codex.patch` (new): with the Windows MXC sandbox, killing the Codex process now ends the sandboxed command instead of leaving it running (openai/codex issue 70733).
- `windows-sandbox-helper-copy/helper-copy-off-runtime.patch` (new): on Windows, copies the Codex executable for the sandbox on a blocking thread, so other work does not stall behind the copy, and lets concurrent first uses share one copy.
- `dependency-upgrades/etherparse-advisory.patch` (new): moves `etherparse` from 0.21.1 to 0.21.2, which fixes RUSTSEC-2026-0720 and RUSTSEC-2026-0721.
- `dependency-upgrades/eventsource-stream-bom.patch` (new): a response stream that starts with a byte order mark no longer crashes the reader, which fixes RUSTSEC-2026-0733.
- `dependency-upgrades/tiny-http-advisory.patch` (new): moves `tiny_http` from 0.12.0 to 0.12.2, which fixes RUSTSEC-2026-0729 and RUSTSEC-2026-0730.
- `flaky-tests/code-mode-mcp-identity-matrix.patch` (new): runs the 64 combinations of `code_mode_excludes_mcp_servers_using_their_configured_identity` as a `test_matrix`, so each starts its own session under nextest's default limit instead of the whole test being terminated at 60 seconds on Windows. No timeout is raised.
- `release-voice-runtime/native-voice-cmake-initial-cache.patch` (new, owner decision): `build_native.py` passes the generic native settings to CMake through an initial cache file, which removes the "Manually-specified variables were not used by the project" configure warnings in the ninja, opus, pcre2 and zlib builds.
- `issue-66/provide-empty-roots-launcher-dependencies.patch` (new): gives the empty-workspace-roots exec-server fixture `PATH` and a Minimal policy with project roots, and asserts that the command ran with `exit_code == Some(1)` and was denied; the original passed without running the command.
- `issue-48/wsl-explicit-pid-procfs.patch` (new): keeps the inherited procfs when WSL masks apply and the caller inherits the PID namespace explicitly. The `managed_proxy` end-to-end part needs a real WSL host.
- `issue-50/composer-platform-fixture.patch` (new): the composer shortcut-overlay tests use a fixture `is_wsl` instead of the host's, so their paste hint and snapshots no longer depend on the host. The snapshot behaviour on a real WSL host needs a WSL host.
- `old-main-test-fixes/windows-markdown-fixture.patch` (new): writes the link destination of `file_citation_after_local_link_soft_break_starts_a_new_line_snapshot` with forward slashes, because the Windows runner's temporary directory `D:\a\_temp\tmp` renders as `D:/a_temp/tmp` when Markdown reads `\_` as an escape. The test fails on Windows x64 and arm64 on upstream's version on our build server (runs `48585131153`, `51806868210`) and passes with the patch.
- `dependency-upgrades/compatible-updates.patch`: locks `serde_json 1.0.157` instead of `1.0.154`, the release that fixes RUSTSEC-2026-0649, RUSTSEC-2026-0650 and RUSTSEC-2026-0659 (`cargo-deny` fails on `1.0.154` in run `48584826379`); `regenerated-outputs/regenerate-module-bazel-lock-3.patch` carries the matching `serde_json_1.0.157` entry.
- `flaky-tests/shell-snapshot-cleanup-state-db.patch` and `issue-70/readable-commands.patch`: formatted as `cargo fmt` writes them (the `mark_backfill_complete` call split over three lines, and the six-argument `cell_content_layout` call on two lines), which `just fmt-check` requires.
- `release-build-warnings/clippy-findings.patch` (new): returns the result of `enforce_posted_limit` directly in `codex-core`'s `rollout_budget.rs`, which Rust 1.99.1's `clippy::let_and_return` rejects under `-D warnings`. Platform lint run `48585954884` fails without it and `48596625077` passes with it.
- `flaky-tests/rollout-trace.patch`: the helper `check_accepted_output` reports missing values through `anyhow::Context` instead of `unwrap()`, which Clippy's `unwrap_used` rejects outside a test function (runs `48592524904`, `48596625077`).
- `dependency-upgrades/compatible-updates.patch`: replaces upstream's git override of `sqlx-core` and `sqlx-sqlite` (transact-rs/sqlx rev `10462fa441`, which let `libsqlite3-sys 0.39.1` resolve) with the sqlx 0.9.1 release from crates.io, which allows that `libsqlite3-sys`. The `deny.toml` `allow-git` entry for the fork goes with it, and `latest-releases-1.patch` and the Bazel lock patches follow.

### Patches removed by owner decision

- `release-test-fixtures/windows-stdio-exit-event.patch`: dropped. The test it changed passed without it in all 40 repetitions on Windows, so no test showed that the patch changes anything.
- `flaky-tests/loaded-runner-event-waits.patch`: dropped. The test `code_mode_excludes_mcp_servers_using_their_configured_identity` keeps nextest's default limit; if it times out, fix the cause instead of raising the timeout.

### Patches removed because upstream provides them

- `flaky-tests/tui-startup-input-readable-wait.patch`: the startup input pty test waits for the paste terminator to reach the
  child. Upstream `rust-v0.174.0` waits for the whole terminator and the unread action with `wait_for_unread_input`, and 300
  loaded stress iterations without the patch had no failure.
- `dependency-upgrades/advisory-fixes.patch`: upstream `rust-v0.174.0` already contains the url, cookie, etherparse and
  curve25519 upgrades and the advisory ignores.

### Patches removed because they broke the flaky-test rules

- `flaky-tests/synthetic-websocket-and-rmcp-integration.patch`, `flaky-tests/tui-mode-picker-readiness-timeout.patch`,
  `flaky-tests/tui-external-editor-shared-daemon.patch` and `flaky-tests/daemon-startup-timeout-diagnostics.patch`: each
  added tests with no fix, raised a timeout without a measurement, or changed only a message.
- `flaky-tests/child-idle-eviction-completion-timeout.patch`: it only raised a 10 second wait to 30 seconds, with no recorded
  failure or measurement.
- `flaky-tests/windows-prompt-prefix-home-normalization.patch`: the test passes on Windows x64 and ARM64 without it, and the
  short-name temp path condition it targeted was never reproduced.
- `flaky-tests/otel-policy-export.patch`: upstream changed the test to log in with an API key before starting the server, and
  1000 of 1000 loaded iterations pass on plain `rust-v0.174.0`.
- `flaky-tests/focus-palette.patch`: with `mcp-startup-ctrl-c.patch` and `startup-probe-da1-last.patch` the focus palette exit
  test passes 1000 of 1000 with and without it.
- `flaky-tests/windows-arm64-cli-stream-timeout.patch` and `flaky-tests/windows-arm64-installer-fixtures.patch`: neither fixed
  a cause and neither had a failing-then-passing test; the tests they targeted take 1 to 5 seconds against 45 to 60 second
  limits.
- `flaky-tests/guardian-mcp-required-startup.patch`: upstream's `required` setting only disables stdio startup deferral,
  `startup_readiness = "connection"` is already the default, and a fresh session has no earlier state to defer from, so no
  race exists for it to fix. It has no test, and two probe runs (48464309200, 48464312531) failed at iteration 1 with
  `unsupported custom tool call: exec` on upstream's version on our build server, so the race was never exercised.
- `flaky-tests/windows-slow-e2e-timeouts.patch`: the owner dropped it because it raises timeouts without a reproducing
  test; its only evidence was run 43356668136 without the patch and run 43371313170 with it.

### Patches removed because their tests pass without them

Each ran its test on upstream's version on our build server (a build of the upstream tag with none of our patches); the
runs are not upstream's own build server logs.

- `old-main-test-fixes/close-remote-client-owner.patch`: its production change was doc comments only, and
  `dropping_remote_client_closes_peer_with_retained_request_handle` passes on upstream's version (run 48482663402).
- `issue-63/protect-root-metadata-fixture-launcher.patch`: the `root_metadata` test passes without it, with the caller
  identity pass running (run 48483119495), and with it (run 48483122943).
- `release-test-fixtures/windows-native-capture.patch`: `process_exec_tool_call_preserves_full_buffer_capture_policy`
  passed 120 of 120 loaded iterations on Windows x64 and ARM64 without it (runs 48481950344, 48489136181); it only made the
  test faster.
- `flaky-tests/websocket-probe-and-rmcp-http-boundary-fixtures.patch`,
  `flaky-tests/rmcp-oauth-issuer-and-origin-fixtures.patch`,
  `flaky-tests/rmcp-limit-and-doctor-websocket-report-fixtures.patch`,
  `flaky-tests/rmcp-configured-response-cap-fixture.patch`,
  `flaky-tests/rmcp-oauth-authorization-origin-fixture.patch`, `flaky-tests/rmcp-sse-event-limit-fixture.patch`,
  `flaky-tests/rmcp-oversize-discovery-and-error-body-fixture.patch` and
  `flaky-tests/rmcp-header-bearing-redirect-refusal-fixture.patch`: each adds coverage tests with no fix, and the tests
  pass on upstream's version (run 48481777412, 445 of 445 passed). `flaky-tests/rmcp-stdio-line-limit-fixtures.patch`
  stays because `rmcp-stdio/close-after-oversized-line.patch` edits the test module it creates.

## Upstream rust-v0.167.0

### Patches removed because upstream provides them

- `issue-62/classify-wrapped-tls-errors.patch` ([#62](https://github.com/holdmyspot-com/codex-unleashed/issues/62)):
  TLS failures wrapped in nested I/O errors are classified as TLS errors. Upstream `rust-v0.167.0` follows
  `io::Error::get_ref` when classifying request failures, so the fix and its regression tests were removed.
