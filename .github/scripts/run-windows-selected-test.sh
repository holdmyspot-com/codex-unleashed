#!/usr/bin/env bash
# Builds the selected Windows nextest archive or runs the selected tests from one.
#
# Usage: run-windows-selected-test.sh archive|run ARCHIVE_FILE
#
# archive builds the selected packages into ARCHIVE_FILE. run executes the selection from ARCHIVE_FILE, or runs the
# selected PowerShell script, which has no archive and needs no ARCHIVE_FILE. A run covers only the hash partition
# SHARD_INDEX of SHARD_COUNT when SHARD_COUNT is above 1.
#
# A run sets TEMP, TMP and TMPDIR to a directory on the system drive for the tests it starts.
#
# Environment: GITHUB_WORKSPACE (holds the upstream checkout), RUNNER_TEMP, SYSTEMDRIVE, TARGET, TEST_PACKAGE (packages
# or --workspace), TEST_FILTER, TEST_SCRIPT, STRESS_COUNT, SHARD_INDEX and SHARD_COUNT (both optional).
set -euo pipefail
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

mode=${1:?mode: archive or run}
archive=${2:-}

if [[ "$mode" == run ]]; then
  # The Windows sandbox tests fail with HRESULT 0x8007000F when their temporary files are on a Dev Drive that does not
  # allow the BFS filesystem filter. Some hosted images format D:, which holds RUNNER_TEMP, as such a Dev Drive, and the
  # build job's own temporary directory is on whichever Dev Drive its setup selected. The system drive is never a Dev
  # Drive.
  test_temp="$(cygpath -u "${SYSTEMDRIVE:?}\\")codex-test-temp"
  mkdir -p "$test_temp"
  TEMP=$(cygpath -w "$test_temp")
  export TEMP TMP="$TEMP" TMPDIR="$TEMP"
fi

if [[ -n "$TEST_SCRIPT" ]]; then
  [[ "$mode" == run ]] || { printf 'A script selection has no archive to build.\n' >&2; exit 1; }
  cd "$GITHUB_WORKSPACE/upstream"
  pwsh -NoProfile -NonInteractive -File "$TEST_SCRIPT"
  exit
fi

: "${archive:?archive file}"
cd "$GITHUB_WORKSPACE/upstream/codex-rs"
archive_windows=$(cygpath -w "$archive")

case "$mode" in
  archive)
    build_args=(cargo nextest archive --target "$TARGET" --cargo-profile ci-test)
    if [[ "$TEST_PACKAGE" == --workspace ]]; then
      # voice-host links GStreamer through pkg-config, which hosted Windows runners cannot provide; the
      # native voice runtime is covered by the Bazel and release builds.
      build_args+=(--workspace --exclude codex-voice-host)
    else
      read -r -a packages <<< "$TEST_PACKAGE"
      for package in "${packages[@]}"; do build_args+=(-p "$package"); done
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
    printf '%s\n' '[profile.default.junit]' 'store-success-output = true' 'store-failure-output = true' \
      > "$RUNNER_TEMP/nextest-keep-output.toml"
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
    "${run_args[@]}"
    ;;
  *)
    printf 'Unknown mode %s.\n' "$mode" >&2
    exit 1
    ;;
esac
