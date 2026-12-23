# Baselines for upstream rust-v0.174.0

| Files | Source run | Executed / failed |
| --- | --- | --- |
| `linux.json`, `linux-remote.json` | [48702784430](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48702784430) (unpatched; reports of the 9 shards, written with `compare-test-baseline --write-baseline`) | 25992/6, 25992/125 |
| `windows-x86_64.json` | [48775279863](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48775279863) (unpatched, 4 shards) | 24523/7, 2 timed out |
| `windows-aarch64.json` | [48775284786](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/48775284786) (unpatched, 11 shards) | 24523/12, 4 timed out |
| `macos-x86_64.json`, `macos-aarch64.json` | [49094782486](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/49094782486) (the dry run of the patched queue, 9 shards each; the only failure is the codex-v8-poc typed-array test, whose cause is recorded below) | 26058/1 each |

## Causes recorded for baselined failures

- `windows-aarch64.json`: `unified_exec_mxc_powershell::mxc_exec_command_starts_powershell::unreadable_ancestor`.
  The test asserts that a denied directory cannot have its attributes read. The ProcessContainer backend of
  microsoft/mxc (sdk c66201839d63) allows that read whenever the policy also grants the volume root read-only,
  which Codex adds implicitly. Without the volume-root grant the denied directory stays denied. It is not caused
  by the writable child. Reported as microsoft/mxc#1995. On Windows x86_64 the test returns early because native
  MXC is unavailable there, so it never exercises this.
- `codex-v8-poc` `reads_typed_array_contents_with_the_compiled_binding_size` (Linux, macOS): the published
  rusty_v8 binding reports a byte length of 0.
- `windows-aarch64.json`: `codex-exec-server::capability_discovery sandboxed_discovery_batches_roots_without_combining_different_permissions`.
  Observed on a Windows arm64 runner: the test passes alone and with the whole binary when the temp directory is on
  `C:`, and fails with `failed to scan capability root ...: Access is denied. (os error 5)` when `TEMP` and `TMP` are
  on `D:\a\_temp\tmp`, which is where CI puts them (`RUNNER_TEMP=D:\a\_temp`). The sandbox denies the scan of roots
  under the `D:` temp directory. Not yet separated from the volume-root grant behavior in microsoft/mxc#1995.
- `windows-aarch64.json`: `codex-exec-server::exec_process windows_sandbox::tmpdir_uses_command_environment_over_rpc::mxc`.
  Observed: it fails with temp on `C:` and on `D:`, so it does not depend on the drive. The child reports the
  ProcessContainer's private `...\Packages\sandbox.{...}\AC\Temp` as `TEMP` instead of the temp directory the command
  supplied, and the launch reports `Access is denied` on stderr. microsoft/mxc#1844 documents the redirect of `TEMP`
  and `TMP` into that private directory; #1730 discusses the per-command TEMP and a caller-supplied directory. I have
  not shown that a caller-supplied `TEMP` is meant to win. On Windows x86_64 the test returns early.
  A temp directory on `C:` would avoid the `capability_discovery` failure, but `.github/scripts/run-windows-selected-test.sh`
  records that with the temporary files on the system drive 10 Windows ARM64 tests that start commands timed out on
  both tries (runs 46887839500 and 46887853101), so the entry stays baselined instead of moving the temp directory.
- `linux-remote.json` (causes observed on a debug runner, shard 2 of run 49149262381):
  - `bubblewrap is unavailable`: upstream's `scripts/test-remote-env.sh` runs `codex exec-server` as root in the container, and
    the sandbox helper rejects the `bwrap` on `PATH` for root. The queue's workflow runs the exec-server as uid 1001.
  - `No such file or directory` on process creation: local-environment commands change into `/tmp/codex-core-test-cwd-<id>`,
    which existed only inside the container. The queue's workflow shares `/tmp` between host and container.
  - With both applied, 17 failures of the filtered `network_approval | hooks_mcp | owner_network_policy` set drop to 2:
    `remote_guardian_network_decisions_are_scoped_to_each_request_and_environment` (the turn completes with no approval
    request, `network_approval.rs:3911`) and `owner_network_policy_follows_the_selected_remote_command` (panics in
    `ResponseMock::single_request` with "expected 1 request, got 2", reproduced by hand in 5 s). The release test archive has no
    line numbers and the tests emit no logs, so I could not tell which mock saw the second request. The cause of these two
    is not found; they stay baselined. Upstream's own remote lane (`tests_linux_x64_remote`) has `startup_failure` on every
    listed run, so no upstream result exists for them.
  - Run 49187523969 (remote lane, 185 filtered tests, 178 passed) adds two more causes:
    - The non-root exec-server user needs `/bin/bash` as its login shell, or the remote environment reports "only supports `sh`".
      The tests also create their directories with `docker exec`, which runs as root, so the workflow's docker wrapper makes
      `docker exec` run as uid 1001 during the test run (`bwrap: Can't mkdir ...: Permission denied` otherwise).
    - `apply_patch_turn_diff_tracks_local_and_remote_environment_paths` creates the executor's working directory a second time on the
      host with `tempdir_in` and expects separate `/tmp` filesystems. With `/tmp` shared it fails with `File exists (os error 17)` at
      `/tmp/codex-core-test-cwd-<id>`. It is baselined because the shared `/tmp` that fixes the other tests conflicts with it; it
      passed under the earlier private `/tmp`.
  - Whole-lane comparison (all 23,285 tests of the remote lane, runs 49207610844 and 49365481762). With the non-root exec-server:
    sharing `/tmp` leaves 31 failing tests and not sharing it leaves 49, so the queue's workflow shares `/tmp` and
    `linux-remote.json` lists those 31. The earlier 127 entries came from the unpatched root run and no longer apply. Observed
    error text of the 31, which is not a proven cause for each group:
    - 6 tests that start a stdio MCP server fail with "executor stdio server requires an explicit cwd" (the `incremental_tools`
      and `exec_tools` scenarios and `prediction_fork_keeps_inherited_tools`).
      Observed on the runner (run 50503897130, each test rerun by hand): the message is returned by
      `ExecutorStdioServerLauncher::launch_server` (`rmcp-client/src/stdio_server_launcher.rs`) when the server command carries no
      `cwd`, which is what these tests' `echo_service` configuration supplies. The local lane never reaches that launcher.
    - 2 `exec_policy` tests report "No usable execution environment is available". Proven cause (local Docker reproduction of the
      remote lane, 2026-12-19, same message and assertion lines): the tests build with `build_with_auto_env`, which in the remote lane
      selects only the remote environment, and then submit each turn with `local_requests(cwd)`. A remote-only session has no local
      environment, so `primary()` finds none and the tool call is refused. It is upstream's test setup, the same kind of cause as the
      user-shell test below.
    - 5 tests that start an HTTP MCP server or proxy (`rmcp_client`, `mcp_startup_refresh_http_proxy`, `responses_system_proxy`)
      fail the handshake with the test's mock server. The container has its own network and upstream's script gives it no
      route to the test process's `127.0.0.1`. Supported by a local run (2026-12-19): with the test process in a container that shares
      the exec-server container's network, so both see one `127.0.0.1`, `local_mcp_startup_and_refresh_use_configured_http_client`,
      `regular_responses_turn_honors_respect_system_proxy` and the three `rmcp_client` HTTP tests passed. They fail in the lane only
      where the container cannot reach the host. `skill_mcp_dependency_oauth_uses_configured_http_client` also failed locally on an assertion
      (`mcp_startup_refresh_http_proxy.rs:270` and `:424`). On the runner, each of the two `mcp_startup_refresh_http_proxy` tests and
      `regular_responses_turn_honors_respect_system_proxy` fails before reaching its assertion: the exec-server websocket to the
      container (`ws://172.17.0.2:31987`) is sent to the test's own mock proxy ("Proxy connection failed: HTTP CONNECT response missing
      status line"), although the test's `NO_PROXY` (`DEFAULT_NO_PROXY_VALUE`) lists `172.16.0.0/12`. The websocket dialer uses
      tokio-tungstenite's default proxy resolution; that it does not apply the CIDR entry is the likely reason and was not checked.
      The tests set a proxy environment in a subprocess, which a remote lane's container-IP exec-server URL does not survive.
    - `escalated_owner_network_terminal_requires_stdin_approval` (both cases) expects a `Command` and a `WriteStdin` approval and gets none
      (`left` is `[]`, reproduced locally in the Docker harness with the same message). Cause, read from the code: the test builds its
      arguments with `network_exec_args`, which adds `"shell": "/bin/sh"`, and targets the remote environment. In
      `core/src/tools/handlers/unified_exec/preparation.rs` a remote environment accepts a requested shell only if its type equals the
      shell type the exec-server reports; `/bin/sh` is `Sh` and the container's exec-server reports `bash`, so the call returns "environment
      `remote` only supports `bash`" before any approval is requested. The passing remote tests use `network_probe_args`, which sets no shell.
      Read from code, not yet shown by printing the tool output.
    - `owner_network_policy_follows_the_selected_remote_command` fails at `network_approval.rs:3109` (`guardian.single_request()`, "expected 1
      request, got 2") in its `REVIEWED` case. Shown by printing the mock's requests in the local Docker harness: the Guardian mock holds
      two requests. Request 1 is the Guardian review (`prompt_cache_key` `guardian:...`, output schema, approval text). Request 0 is the parent
      turn's own request (`agent_name` `/root`, `request_kind` `turn`, no `x-openai-subagent`). `base_mock()` in
      `core/tests/common/responses.rs` adds the recording matcher before the `is_guardian_request` predicate, so the mock records every request
      that reaches it before the predicate rejects it; the test mounts the Guardian mock before the turn mock, so the parent's request reaches
      it first. The test only runs when a remote environment exists, so it never runs in the local lane.
    - `remote_guardian_network_decisions_are_scoped_to_each_request_and_environment` fails with "expected network approval request before
      completion" from `expect_network_approval` at `network_approval.rs:2676` (call chain reproduced locally with a backtrace): the
      remote session-approval turn. That turn's tool call is built with `network_exec_args(&session_command)`, which adds `"shell": "/bin/sh"`,
      with only the remote environment selected. Same cause as `escalated_owner_network_terminal_requires_stdin_approval`: the remote
      environment reports `bash`, the requested `/bin/sh` is a different shell type, and `preparation.rs` rejects the call before any network
      approval is requested. Read from code plus the reproduced call chain; the tool output itself was not printed.
    - `apply_patch_intercepted_exec_command_routes_to_selected_remote_environment` ends with "No such file or directory" when it reads the patched
      file back from the remote. Its tool call is built with `"shell": "/bin/sh"` and `environment_id` remote (`remote_env.rs:4682`), so it has
      the same shell-type cause: the remote reports `bash`, the call is rejected, `apply_patch` never runs. Printing the turn's completion shows
      it ends with no error, as a rejected tool call does; the tool output itself was not printed.
    - `remote_exec_materializes_target_roots_before_sandbox_selection` (wiremock matched 0 of 2) sends no model request at all. Printing the
      turn's events in the local Docker harness shows the turn ending with an error from loading AGENTS.md before the first request. The
      error depends on what the test container may do: with an unprivileged test container the local environment's fs sandbox helper fails
      (`bwrap: No permissions to create new namespace`; without `bwrap` installed it aborts with SIGABRT); with a privileged test container it
      moves to the remote environment ("failed to load AGENTS.md instructions for environment `remote`: Permission denied"), where the
      test's own profile denies the project roots. Which of these happens on the runner was not observed.
    - Loopback topology (shown by running each test twice in the local Docker harness, once with the test process sharing the exec-server
      container's network namespace and once on the Docker bridge reaching the exec-server by its container IP, as on the runner):
      `compact::foreground_compaction_only_installs_and_bills_after_its_post_hook`, both
      `hooks_plugin_policy_refresh::native_stop_hook_uses_plugin_policy_refreshed_during_turn` cases,
      `scenarios::async_compaction_reuses_pending_work::test_case_1_auto_uses_pending_result`,
      `mcp_startup_refresh_http_proxy::local_mcp_startup_and_refresh_use_configured_http_client` and
      `responses_system_proxy::regular_responses_turn_honors_respect_system_proxy` pass with the shared namespace and fail on the bridge
      (the hook tests: wiremock matched 0 or 2 of the 3 expected requests). These tests start a wiremock server in the test process and give
      the MCP client (or proxy) its `127.0.0.1:<port>` URL; with the remote environment selected, the connection is made from the exec-server
      container, whose `127.0.0.1` is not the host that runs the mock (`compact.rs:1808-1810` sets `url` to the hook server and
      `environment_id` to `remote_aware_environment_id()`). This replaces the earlier NO_PROXY/CIDR guess for the two tests that were
      grouped with it.
    - `rmcp_client::streamable_http_tool_call_round_trip::test_case_1_plain`, `streamable_http_with_oauth_round_trip` and
      `streamable_http_configured_auth_precedes_chatgpt_auth` fail in both topologies with "MCP server ... failed to start: handshaking with
      MCP server failed: Send message error Transport". The full error, printed locally, ends "unexpected server response: HTTP 403:
      Forbidden: Host header is not allowed". On the remote lane `start_remote_streamable_http_test_server` starts
      `test_streamable_http_server` in the container bound to `0.0.0.0:<port>` and hands the client the URL `http://<container ip>:<port>/mcp`.
      The server's allowed-hosts list (`rmcp-client/src/bin/test_streamable_http_server.rs:178-185`) holds the loopback defaults plus
      `0.0.0.0:<port>`, the bind address, so the client's `Host: <container ip>:<port>` is rejected. Only the `plain` case runs there: the
      three `headers_helper` cases return early when `is_remote_test_environment()` (they show as passing but do not run).
    - `mcp_startup_refresh_http_proxy::skill_mcp_dependency_oauth_uses_configured_http_client` (the test re-runs itself as a subprocess;
      the subprocess fails at line 424 with no entry for the skill's server in the global MCP config). Printing from
      `maybe_prompt_and_install_mcp_dependencies` in the local Docker harness shows `mentioned_skills=0, feature=true`, so no install is
      attempted. The skill files are written in `with_workspace_setup`, which `test_codex.rs:861` hands `test_env.environment().get_filesystem()`
      (the remote file system on the remote lane), while the test builds the session with `build_with_auto_env` and selects the local
      environment for the turn (`local_selections`); skill discovery for the turn reads the local file system, where the skill does not exist.
      Same family as the user-shell and `exec_policy` failures: a test written for a session with a local environment, built remote-only.
    - `apply_patch_turn_diff_tracks_local_and_remote_environment_paths` conflicts with the shared `/tmp`, as described above.
    - `critical_path_runtime::standalone_user_shell_omits_uncaptured_path` has a proven cause (observed run 50442286606 and upstream's
      code). The remote lane builds the test with only the remote environment, and upstream's user shell (`tasks/user_shell.rs`) runs
      only in a local environment, so it emits "shell is unavailable in this session" and never `ExecCommandBegin`. The test times
      out after 10 s waiting for it. It is upstream's local-only design (its sibling test asserts the same message), so it stays baselined.
    - Observed on the GitHub runner in run 51439504099, by rerunning the tests and capturing their traffic with the mock model server
      and the exec-server:
      - `unified_exec` network denial, both tests: the command never starts. `exec_command` fails with "remote exec-server network proxy
        does not support MITM, external CAs, credential injection, or MITM hooks". The test config sets the proxy's `mode = "limited"`,
        which turns on `mitm` (`config/src/permissions_toml.rs`), and `RemoteNetworkProxyConfig::from_effective_config` refuses it.
      - `network_approval::escalated_owner_network_terminal_requires_stdin_approval` (both cases) and
        `remote_guardian_network_decisions_are_scoped_to_each_request_and_environment`: the tool call is rejected with "environment
        `remote` only supports `bash`", the same shell-type cause as above.
      - `remote_env::remote_exec_materializes_target_roots_before_sandbox_selection`: the exec-server answers the project document reads
        with "Permission denied (os error 13)", which confirms the privileged-container case above.
      - `copy_file_validates_endpoints`: the snapshot expects "is a directory" and the remote lane reports "other error", because
        `map_fs_error` (`exec-server/src/fs_helper.rs`) does not keep that error kind over RPC.
    - `scenarios::async_compaction_reuses_pending_work::test_case_1_auto_uses_pending_result` has the loopback cause above.
    - `network_approval::owner_network_policy_follows_the_selected_remote_command` has the cause recorded above: the
      reviewer mock also records the parent turn's request, so it holds two requests of which one is the review. It
      stays baselined.
    - Upstream's own remote lane never ran, so no upstream result exists for these tests.
