#!/usr/bin/env bash
# Builds the selected Windows nextest archive, or runs or lists the selected tests from one.
#
# Usage: run-windows-selected-test.sh archive|run|list ARCHIVE_FILE
#        run-windows-selected-test.sh removal-test NEXTEST_ARGUMENT...
#
# removal-test builds and runs the tests that the arguments select from the current directory's workspace, for the
# patch removal check.
#
# archive builds the selected packages into ARCHIVE_FILE. run executes the selection from ARCHIVE_FILE, or runs the
# selected PowerShell script, which has no archive and needs no ARCHIVE_FILE. A run covers only the hash partition
# SHARD_INDEX of SHARD_COUNT when SHARD_COUNT is above 1. list prints to standard output the listing of
# cargo nextest list --message-format json for ARCHIVE_FILE and TEST_FILTER, over every partition, and nothing else.
#
# A run, listing or removal-test sets TEMP, TMP and TMPDIR for the programs it starts: to a directory under RUNNER_TEMP, or to one on
# the system drive when RUNNER_TEMP is on a Dev Drive.
#
# Environment: GITHUB_WORKSPACE (holds the upstream checkout), RUNNER_TEMP, SYSTEMDRIVE, TARGET, TEST_PACKAGE (packages
# or --workspace), TEST_FILTER, TEST_SCRIPT, STRESS_COUNT, SHARD_INDEX and SHARD_COUNT (both optional).
set -euo pipefail
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

mode=${1:?mode: archive, run, list or removal-test}
archive=${2:-}

if [[ "$mode" == run || "$mode" == list || "$mode" == removal-test ]]; then
  # The tests' temporary files go under RUNNER_TEMP, which hosted images place on a local disk (D: on windows-11-arm).
  # With them on the system drive instead, 10 Windows ARM64 tests that start commands timed out on both tries in
  # full-workspace runs 46887839500 and 46887853101, although they took 3 to 68 seconds and passed in the strict
  # rehearsal 46700667625.
  # The Windows sandbox tests fail with HRESULT 0x8007000F when their temporary files are on a Dev Drive that does not
  # allow the BFS filesystem filter, and some images format the drive that holds RUNNER_TEMP as one, so that case uses
  # the system drive, which is never a Dev Drive.
  # The system-drive directory name has no hyphen, because the Cursor session detection decodes a project directory name
  # by splitting it at every hyphen and rejoins only a few components, so a directory called codex-test-temp made five
  # of its tests fail.
  temp_drive=$(cygpath -w "$RUNNER_TEMP")
  temp_drive=${temp_drive:0:2}
  # fsutil exits with 0 whether or not the volume is a Dev Drive. It prints "This is not a developer volume." for a
  # plain volume, so any other answer, such as a failed query, selects the system drive.
  query=$(MSYS2_ARG_CONV_EXCL='*' fsutil.exe devdrv query "$temp_drive" 2>&1 || true)
  printf 'fsutil devdrv query %s printed: %s\n' "$temp_drive" "$(printf '%s' "$query" | tr '\r\n' '  ')" >&2
  if [[ "$query" == *'not a developer volume'* ]]; then
    test_temp="$RUNNER_TEMP/tmp"
  else
    test_temp="$(cygpath -u "${SYSTEMDRIVE:?}\\")codextemp"
  fi
  mkdir -p "$test_temp"
  TEMP=$(cygpath -w "$test_temp")
  export TEMP TMP="$TEMP" TMPDIR="$TEMP"
  printf 'The tests use %s for temporary files.\n' "$TEMP" >&2
fi

if [[ "$mode" == removal-test ]]; then
  # No retries: a test that fails once without its patch and passes on a retry would be reported as passing.
  # A test expression holds slashes, which MSYS would otherwise rewrite as a path.
  export MSYS2_ARG_CONV_EXCL='test('
  bash "$script_dir/run-memory-limited.sh" cargo nextest run --target "$TARGET" --cargo-profile ci-test \
    --config 'profile.ci-test.package."*".opt-level=3' --test-threads 8 --no-fail-fast --retries 0 "${@:2}"
  exit
fi

if [[ -n "$TEST_SCRIPT" ]]; then
  [[ "$mode" == run ]] || { printf 'A script selection has no archive to build or list.\n' >&2; exit 1; }
  cd "$GITHUB_WORKSPACE/upstream"
  # A memory limit turns running out of memory into a logged failure instead of a lost runner.
  bash "$script_dir/run-memory-limited.sh" pwsh -NoProfile -NonInteractive -File "$TEST_SCRIPT"
  exit
fi

: "${archive:?archive file}"
cd "$GITHUB_WORKSPACE/upstream/codex-rs"
archive_windows=$(cygpath -w "$archive")

case "$mode" in
  archive)
    build_args=(cargo nextest archive --target "$TARGET" --cargo-profile ci-test --config 'profile.ci-test.package."*".opt-level=3')
    if [[ "$TEST_PACKAGE" == --workspace ]]; then
      # voice-host links GStreamer through pkg-config, which hosted Windows runners cannot provide; the
      # native voice runtime is covered by the release builds.
      build_args+=(--workspace --exclude codex-voice-host)
    else
      read -r -a packages <<< "$TEST_PACKAGE"
      for package in "${packages[@]}"; do build_args+=(-p "$package"); done
    fi
    # Cargo unifies the v8 crate's sandbox feature through codex-code-mode-runtime, so the linked V8 is the sandbox build
    # whenever that crate is in the build, and codex-v8-poc's tests assert that its own sandbox feature matches.
    if [[ "$TEST_PACKAGE" == --workspace || " $TEST_PACKAGE " == *" codex-v8-poc "* ]]; then
      build_args+=(--features codex-v8-poc/sandbox)
    fi
    mkdir -p "$(dirname "$archive")"
    # A memory limit turns running out of memory into a logged failure instead of a lost runner.
    bash "$script_dir/run-memory-limited.sh" "${build_args[@]}" --archive-file "$archive_windows"
    # The test binaries embed this checkout's absolute path (insta snapshots and fixtures resolve from it), so the
    # run mode needs it when a shard's runner places its workspace elsewhere.
    cygpath -w "$GITHUB_WORKSPACE" > "$(dirname "$archive")/build-workspace.txt"
    ;;
  run)
    # Hosted Windows runners put the workspace on C: or D:. Make the archive builder's path resolve to this checkout:
    # map the drive letter when the builder's drive is absent, else link the builder's directory.
    build_workspace_file="$(dirname "$archive")/build-workspace.txt"
    if [[ -f "$build_workspace_file" ]]; then
      build_workspace=$(tr -d '\r\n' < "$build_workspace_file")
      current_workspace=$(cygpath -w "$GITHUB_WORKSPACE")
      if [[ "${build_workspace,,}" != "${current_workspace,,}" && ! -e "$(cygpath -u "$build_workspace")" ]]; then
        build_drive=${build_workspace:0:2}
        if [[ "${build_workspace:2}" == "${current_workspace:2}" && ! -d "$(cygpath -u "$build_drive\\")" ]]; then
          MSYS_NO_PATHCONV=1 subst "$build_drive" "${current_workspace:0:2}\\"
        else
          mkdir -p "$(dirname "$(cygpath -u "$build_workspace")")"
          MSYS_NO_PATHCONV=1 cmd /c mklink /J "$build_workspace" "$current_workspace"
        fi
        printf 'Mapped the archive build workspace %s to %s.\n' "$build_workspace" "$current_workspace"
      fi
    fi
    # Keep passing tests' output in the JUnit report, where the skip check reads it.
    # The overrides give two tests more than the 60 seconds that upstream's configuration allows. The worktree test
    # starts several app servers and Git worktrees, and passes in 42 to 71 seconds on a loaded Windows x64 runner.
    cat > "$RUNNER_TEMP/nextest-keep-output.toml" <<'TOML'
[profile.default.junit]
store-success-output = true
store-failure-output = true

[[profile.default.overrides]]
platform = 'cfg(windows)'
filter = 'package(codex-tui) & test(=app::tests::session_lifecycle_requests::managed_worktree_transitions_bind_owner_and_preserve_only_fork_history)'
slow-timeout = { period = "1m", terminate-after = 5 }

# This sign-in test reads and saves the encrypted secrets file many times, about 1 second each time as in released
# programs. It passes in 32 to 56 seconds on a Windows x64 runner, and one rehearsal timed it out at 60 seconds twice.
[[profile.default.overrides]]
platform = 'cfg(windows)'
filter = 'package(codex-cloud-config) & test(=config_server::tests::policy_fetch_uses_replacement_config_server_credentials)'
slow-timeout = { period = "1m", terminate-after = 2 }
TOML
    run_args=(cargo nextest run --archive-file "$archive_windows" --workspace-remap "$(cygpath -w "$GITHUB_WORKSPACE/upstream/codex-rs")"
      --test-threads 8 --no-fail-fast
      --tool-config-file "keep-output:$(cygpath -w "$RUNNER_TEMP/nextest-keep-output.toml")")
    if [[ -n "$TEST_FILTER" ]]; then run_args+=(-E "$TEST_FILTER"); fi
    if (( ${SHARD_COUNT:-1} > 1 )); then run_args+=(--partition "hash:${SHARD_INDEX:?shard index}/${SHARD_COUNT}"); fi
    if [[ -n "$STRESS_COUNT" ]]; then
      # nextest 0.9.103 exits with only the last stress iteration's status when fail-fast is off, so a stress
      # run keeps fail-fast: the first failing iteration ends the run with a failing status.
      filtered=()
      for argument in "${run_args[@]}"; do [[ "$argument" == --no-fail-fast ]] || filtered+=("$argument"); done
      run_args=("${filtered[@]}" --stress-count "$STRESS_COUNT" --retries 0)
      # Load every CPU only while the tests run, not while the archive builds.
      for _ in $(seq "$(nproc)"); do yes > /dev/null & done
      trap 'kill $(jobs -p) 2>/dev/null || true' EXIT
    fi
    # The same memory limit as the archive build, so running out of memory fails the run with a logged reason.
    bash "$script_dir/run-memory-limited.sh" "${run_args[@]}"
    ;;
  list)
    list_args=(cargo nextest list --archive-file "$archive_windows"
      --workspace-remap "$(cygpath -w "$GITHUB_WORKSPACE/upstream/codex-rs")" --message-format json)
    if [[ -n "$TEST_FILTER" ]]; then list_args+=(-E "$TEST_FILTER"); fi
    "${list_args[@]}"
    ;;
  *)
    printf 'Unknown mode %s.\n' "$mode" >&2
    exit 1
    ;;
esac
