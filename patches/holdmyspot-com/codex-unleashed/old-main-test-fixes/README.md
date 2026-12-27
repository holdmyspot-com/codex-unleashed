# Old-main test fixes (T9)

- Applies to: the queue through `flaky-tests/rollout-trace.patch` (patch 33), which sits on upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.
- Prerequisites: every earlier patch in the queue. The patches below apply in the order listed. `legacy-powershell-environment.patch` needs `windows-capture-reader-drain.patch`; the others do not depend on each other.
- Patches: the 14 files listed under "What changed", in that order. Three more patches, `windows-test-executable-extensions.patch`, `gov-cloud-quit-closed-pty.patch` and `windows-profile-unload-polling.patch`, apply later in the queue (entries 105 to 107, after `rmcp-stdio/close-after-oversized-line.patch`) and are listed under "Owner-approved additions (2026-11-25)".

## Intent

These fixes come from the old `main`'s unmigrated test-fix candidates (T9 in [archived-worktree-refs.md](../../../../docs/reconciliation/archived-worktree-refs.md)). The owner chose to re-test each one on 2026-11-10 rather than carry them over unproven. A patch is kept only when its test fails with the fix removed and passes with it, on the platform the test targets. Most are test fixtures that select the right local or remote environment, working directory or console state; four are product fixes (`windows-capture-reader-drain`, `windows-mouse-capture-initialization`, `close-remote-client-owner`, `host-hook-cwd`).

All runs are on `holdmyspot-com/codex-unleashed`, from scratch branches `t9-windows` and `t9-linux`. A "red" phase restores the tests to their state before the fix and must fail; the "green" phase applies the patch and must pass. Remote-environment runs used the Docker remote test environment, the setup that `baseline-linux-tests.yml` now always provides.

## What changed

Windows (x64 unless noted):
- `windows-capture-reader-drain.patch`: legacy Windows capture finishes after the root process exits, even when a surviving descendant still holds the output pipe. Without it, `legacy_capture_emits_output_and_preserves_descendant_after_normal_exit` fails after about 45 s. Red/green run `42837979896`.
- `legacy-powershell-environment.patch`: the legacy PowerShell sandbox fixtures get their own temp directory and executor environment (`SystemRoot`, `TEMP`) and write markers inside writable directories. Without it, `legacy_capture_cancellation_terminates_descendants_without_timeout` fails after 31 s. Run `42840897950`.
- `windows-shell-policy-system-root.patch`: the installed Windows shell policy fixture keeps `SystemRoot`. On ARM64 only, `exec_command_uses_installed_environment_shell_policy_with_explicit_overrides` fails with PowerShell `GetSaferPolicy` Win32Exception 126. ARM64 run `42838009679`; on x64 the red phase passes (run `42838003635`).
- `windows-mouse-capture-initialization.patch`: native mouse-capture cleanup is armed only after Crossterm has saved the console mode. Without it, releasing input during the scroll write fails with "Initial console modes not set". Run `42838035115`.

Linux:
- `host-hook-cwd.patch`: host hooks run in the host turn's working directory when only a remote environment is selected. Without it, `hook_cwd_stays_on_host_when_only_a_remote_environment_is_selected` sees `core` instead of `core/host-workspace`. Run `42842159760`.
- `ui-plugin-startup-fixtures.patch`: the generic TUI test configuration disables `Feature::Plugins`, so fixtures do not start plugin marketplace sync. The new regression `generic_fixture_keeps_plugin_startup_opt_in` fails without it. Run `42838827152`.
- `local-stdio-mcp-fixtures.patch`: the MCP elicitation and verification fixtures register the local runtime capabilities their stdio servers need. Without it, `mcp_subagent_elicitation` and `mcp_user_verification` fail when a remote environment is configured (run `48501273754`, passing with the patch in `48501278299`). The `guardian_mcp_elicitation` tests pass on upstream's version on our build server in run `48501273754`, so the patch no longer touches them.
- `remote-shell-fixtures.patch`: the shell fixtures in `deprecation_notice` and `remote_env` match the local and remote capabilities. Without it, `deprecation_notice` and the `remote_env` exec_command and request_permissions tests fail. Run `42839938136`. Three other `remote_env` tests failed in both phases there, for reasons this patch does not touch.
- `trusted-plugin-executor-fixture.patch`: the trusted plugin scripts are placed on the selected executor. Without it, `command_execution_notifications_include_trusted_plugin_id` fails. Run `42839989982`.
- `interrupt-host-cwd-fixtures.patch`: the interrupt-hook fixtures keep the host working directory independent of tool execution. Without it, four `interrupt_hooks` tests fail with a remote environment. Run `42839962999`.
- `host-loopback-mcp-fixtures.patch`: host MCP fixtures stay reachable when the remote executor is primary. Without it, `hooks::local_bundled_cleanup_hook_runs_without_saved_trust` fails. Run `42839962999`. Its `hooks_executor` half is proven by runs `52095151533` and `52095179621` (see Verification).
- `feedback-thread-cwd-fixture.patch`: the feedback processor test compares the working directory with the selected thread's workspace. Without it, `doctor_uses_loaded_feedback_thread_cwd` fails. Run `42839989982`.
- `guardian-local-capability-fixtures.patch`: Guardian fixtures register local execution alongside the remote environment. Without it, the `guardian_review` session-reuse case and `guardian_review_cancellation` case 1 fail. Run `42839962999`. The other Guardian cases are proven by runs `52095151533` and `52095179621` (see Verification).

## Not kept

- Omitted because the red phase passed: Windows 0075 (run `42837985060`) and 0076 (3 of 3); Linux startup-directory (`42838845325`), TLS fallback (`42841271803`), sandbox-temp (`42838883065`) and secrets-root (Bazel `42838901026`, `42838918953`).
- Upstream-equivalent: 53897, 55693 and 0079, fixed upstream only at `rust-v0.167.0`. Obsolete: 0077.
- Windows 0092 (helper staging): covered by `flaky-tests/windows-sandbox-helper-sharing-violation.patch`, which skips copying a helper whose staged bytes already match and is proven (see the flaky-tests README).
- Linux 0090 (command-center test reads the host's managed requirements): not carried over. It fails only on a host whose system requirements set `fast_mode=false`, and no build host of ours does, so no run there can show the test failing without it. The one-line fix is in history as `issue-61/zzzz-0090-command-center-managed-fixture.patch` (commit `2a2d47f8b5`).

## Verification

- All 55 patches of the queue applied with `git am` onto `dddc3c0a79`; the rebased queue (53 patches after issue-62 was dropped) applies onto `rust-v0.167.0` (see "Rebase onto rust-v0.167.0").
- `host-loopback-mcp-fixtures.patch` and `guardian-local-capability-fixtures.patch` together, 2026-12-27 on `rust-v0.174.0`, Linux remote environment, `codex-core` `suite::hooks*` and `suite::guardian_*` (234 tests): without the two patches 38 failed (run `52095151533`); with them 2 failed (run `52095179621`), and no test failed only with them. The 36 they fix include the `hooks`, `hooks_executor`, `guardian_authorization`, `guardian_review` and `guardian_review_cancellation` cases. The 2 that fail either way are both cases of `hooks_plugin_policy_refresh::native_stop_hook_uses_plugin_policy_refreshed_during_turn`, which these patches do not touch; they also fail on upstream without our patches (release rehearsal `52066826036` lists them as unchanged baseline failures). The two patches were tested together, not one at a time.

## Rebase onto rust-v0.167.0

Eighteen of the twenty patches apply with `git am -3` unchanged. `interrupt-host-cwd-fixtures.patch` conflicted in `codex-rs/core/tests/common/test_codex.rs`: upstream added `with_apps_tools_cache` where the patch adds `with_separate_host_cwd`, and the merged file keeps both. None of the patches is upstream at `rust-v0.167.0`: each reverse-applies nowhere and applies to a non-empty change. Upstream already contains the old-main patches 53897, 55693 and 0079, which stay omitted, and 0077 is obsolete.

## Rebase onto rust-v0.171.0

- `conpty-lifecycle-input-fixture.patch` is dropped: upstream #60872 made the same fix.
- `conpty-interrupt-readiness-fixture.patch` is dropped: upstream #59369 rewrote the fixture around a Python child that resets its own Ctrl+C disposition and waits for `READY` and then the returning `PS ` prompt, so the patch's prompt detection has nothing to key on.
- `windows-capture-reader-drain.patch`: upstream replaced the PowerShell capture test with a native re-exec fixture. The patch moves its checks into that fixture's capture role: stdout and stderr longer than one read buffer, matched with `contains` because libtest also writes to them, and no timeout. The capture role keeps its pipes inheritable so that the descendant holds them.
- `legacy-powershell-environment.patch`: upstream runs the normal-capture and ConPTY lifecycle tests as native fixtures, so the patch keeps `powershell_env` only for the three remaining PowerShell fixtures and no longer adds `publish_pid_command`.
- `host-loopback-mcp-fixtures.patch`: the hook fixture uses upstream's `configure_hook_mcp` helper with `DEFAULT_MCP_SERVER_ENVIRONMENT_ID` instead of inline JSON.
- The red/green runs above are on older bases. No native build or test has run on the rebased queue.

## Owner-approved additions (2026-11-25)

The owner approved migrating three more old-main test fixes in the per-item review of 2026-11-25. Each fails in the recorded Windows or macOS Bazel baseline of upstream's version on our build server at `rust-v0.167.0` (`docs/test-baselines/086ccc833b.../*.json`; no `rust-v0.171.0` baseline exists). None has run on a native runner at `rust-v0.171.0`.

- Applies to: the queue through `rmcp-stdio/close-after-oversized-line.patch` (entry 104), on upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`. The patches apply in the order listed and do not depend on each other.
- `windows-test-executable-extensions.patch`: forwards `PATHEXT` into Bazel's Windows test environment (`.bazelrc`) and adds a diagnostic message to the `git.environment` assertion of `doctor_path_safety`. On upstream's version on our build server, `cli-doctor_path_safety-test` fails on Windows Bazel (gnullvm shard 4, msvc shard 1). Verify by re-running that target on Windows Bazel (MSVC and gnullvm).
- `gov-cloud-quit-closed-pty.patch`: `gov_cloud_startup_persists_only_acknowledgment` accepts a quit whose repeated input reaches a PTY that already closed (EIO), only after an earlier input succeeded and the child exits successfully within the original deadline. Other write errors and unsuccessful exits still fail. On upstream's version on our build server, this test fails on macOS x86 Bazel. Verify by re-running `tui` `gov_cloud_guidance_tests` on Intel macOS Bazel.
- `windows-profile-unload-polling.patch`: the profile fixture keeps polling while the profile hive is marked deleted (`ERROR_KEY_DELETED`) instead of failing; the deadline and every other error still fail. The `use` lines are re-based on upstream's imports. On upstream's version on our build server, `profile_cleanup_preserves_account_until_profile_can_be_deleted` fails on Windows Bazel. Verify by re-running that test on Windows Bazel.

## Windows Markdown fixture (2026-12-10)

- Applies to: the whole queue through `release-build-warnings/clippy-findings.patch` (entry 139), on upstream `openai/codex` `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`. It comes from the old `main` candidate `zzzz-0052`.
- `windows-markdown-fixture.patch`: `file_citation_after_local_link_soft_break_starts_a_new_line_snapshot` builds a Markdown link destination from `std::env::temp_dir()` with `display()`. On our Windows runners the temporary directory is `D:\a\_temp\tmp`, and Markdown reads the backslash before `_` as an escape, so the link renders as `D:/a_temp/tmp/first.txt` and the snapshot shows `first (D:/a_temp/tmp/first.txt)` where it expects `first (first.txt)`. The patch writes the destination with forward slashes, which cannot be escaped, and leaves the rendering assertion unchanged. The same test fails in the full-suite runs of the queue on Windows x64 (`48481584128`, shard 3) and arm64 (`48481587958`, shard 8), whose shard jobs are green because the failure appears only in each shard's nextest summary.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `windows-capture-reader-drain.patch`: RED PROVEN. Red phase: legacy_capture_emits_output_and_preserves_descendant_after_normal_exit fails on upstream's version on our build server (Windows x64, run 48500624688) and passes with the patch.
- `legacy-powershell-environment.patch`: RED PROVEN. Red phase: three legacy PowerShell capture tests fail on upstream's version on our build server (Windows arm64, run 48482724892) and pass with the patch (run 48482728624).
- `windows-shell-policy-system-root.patch`: RED PROVEN. Red phase: the shell policy test fails with Win32Exception 126 on upstream's version on our build server (Windows arm64, run 48494934912) and passes with the patch (run 48494939184).
- `windows-mouse-capture-initialization.patch`: RED PROVEN. Red phase: windows_console_tests::mouse_capture_restores_console_mode_and_encoding fails on upstream's version on our build server (Windows x64, run 48500624688) and passes with the patch.
- `host-hook-cwd.patch`: RED PROVEN. Red phase: hook_cwd_stays_on_host_when_only_a_remote_environment_is_selected fails with upstream's cwd fallback on our build server (run 48501273754) and passes with the patch (run 48501278299).
- `ui-plugin-startup-fixtures.patch`: RED PROVEN. Red phase: generic_fixture_keeps_plugin_startup_opt_in fails on upstream's version on our build server (run 48482720645) and passes with the patch.
- `local-stdio-mcp-fixtures.patch`: RED PROVEN. Red phase: mcp_subagent_elicitation and mcp_user_verification tests fail on upstream's version on our build server (run 48501273754) and pass with the patch (run 48501278299).
- `remote-shell-fixtures.patch`: RED PROVEN. Red phase: the three tests above fail on upstream's version on our build server (run 48501273754) and pass with the patch (run 48501278299).
- `trusted-plugin-executor-fixture.patch`: RED PROVEN. Red phase: command_execution_notifications_include_trusted_plugin_id fails on upstream's version on our build server (run 48501273754) and passes with the patch (run 48501278299).
- `interrupt-host-cwd-fixtures.patch`: RED PROVEN. Red phase: the interrupt_hooks tests fail on upstream's version on our build server (run 48501273754) and pass with the patch (run 48501278299).
- `host-loopback-mcp-fixtures.patch`: RED PROVEN. Red phase: the hooks and hooks_executor tests above fail on upstream's version on our build server (run 48501273754) and pass with the patch (run 48501278299).
- `feedback-thread-cwd-fixture.patch`: RED PROVEN. Red phase: doctor_uses_loaded_feedback_thread_cwd fails on upstream's version on our build server (run 48501273754) and passes with the patch (run 48501278299).
- `guardian-local-capability-fixtures.patch`: RED PROVEN. Red phase: the guardian_review tests above fail on upstream's version on our build server (run 48501273754) and pass with the patch (run 48501278299).
- `windows-test-executable-extensions.patch`: CAUSE SHOWN UNDER CARGO, `.bazelrc` LINE UNTESTED. `startup_and_doctor_do_not_execute_path_helpers`, which Codex skips on Windows, was run there with `--run-ignored all`: without `PATHEXT` it fails at the assertion this patch labels ("extensionless helper discovery uses PATHEXT"), and with `PATHEXT` it passes (debug session of Windows ARM64 run [51553714075](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/51553714075)). The `.bazelrc` line supplies `PATHEXT` to Windows Bazel, which no available workflow runs.
- `gov-cloud-quit-closed-pty.patch`: NO RED POSSIBLE. The EIO-after-quit race on macOS could not be reproduced; stress run 48482773950 never got a runner. Accepted as an exception for a flaky test (owner decision, 2026-12-23).
- `windows-profile-unload-polling.patch`: RED PROVEN. Stress red phase: profile_cleanup test fails 1 of 15 iterations on upstream's version on our build server (Windows x64, run 48500630676) and passes 15/15 with the patch (run 48500636694).
- `windows-markdown-fixture.patch`: RED PROVEN. Red phase: `file_citation_after_local_link_soft_break_starts_a_new_line_snapshot` fails on upstream's version on our build server with the test restored to its unpatched state (Windows x64, run 48585131153; Windows arm64, run 51806868210) and passes with the patch (jobs 149315310431 and 149340919436). This is not a claim about upstream's own build server: its temporary directory may contain no underscore.
- `tui-kitty-pet-payload.patch`: RED PROVEN. Cause: the Kitty local-file payload is the base64 of the frame's canonical path, and `kitty_local_file_pet_image_uses_file_reference_without_inline_payload` asserts that it does not contain `cG5n`, the base64 of the file's contents "png". The path ends in `frame.png`, so `cG5n` appears whenever "png" falls at a multiple-of-3 offset in the path, which depends on the length of the temporary directory name. That makes the assertion pass or fail by path length on any platform, not only on our runners; moving our temporary directory would only move the luck. The patch decodes the payload and compares it with the canonical frame path. Red phase: the test fails on upstream's version on our build server with the test restored to its unpatched state (`assertion failed: !output.contains("cG5n")`, Windows x64 run 48978760476; Windows arm64 run 51806868210). The patched test passes on both targets in the same runs. The decoded payload equal to the path shows that no file contents are inlined.
