#!/usr/bin/env bash
# Runs the Linux x86_64 tests that upstream defines only as Bazel targets, with Cargo and nextest.
#
# usage: run-linux-extra-tests.sh <codex-rs-directory> <evidence-directory>
#
# Reads these environment variables, all absolute paths:
#   CARGO_TARGET_DIR     the Cargo target directory that holds the builds of the tests and their helpers
#   WINE_ENV_FILE        file of NAME=VALUE lines for the Wine runtime (wine, wineserver, runtime markers, pwsh)
#   CURRENT_CODEX        the codex executable built from the tested source
#   LATEST_CODEX         the executable of the latest stable release
#   HISTORICAL_CODEX     the executable of the historical stable release
#   RUN_WINE_EXEC_NEXTEST  the script run-wine-exec-nextest.sh
# Runs five groups, each with its own nextest log and JUnit report under the evidence directory:
#   wine-support    the unit tests of wine_test_support, against a Windows smoke program
#   wine-smoke      the Windows exec-server smoke test
#   compat-current, compat-latest, compat-historical
#                   the exec-server compatibility tests of the current build against itself, the latest stable
#                   release and the historical stable release
#   wine-exec       the integration tests of codex-core and codex-app-server, with a Windows exec-server under Wine
# The tests of every group run to completion; the script exits 1 when any group failed.
set -euo pipefail

codex_rs="${1:?codex-rs directory}"
evidence="${2:?evidence directory}"
: "${CARGO_TARGET_DIR:?}" "${WINE_ENV_FILE:?}" "${CURRENT_CODEX:?}" "${LATEST_CODEX:?}" "${HISTORICAL_CODEX:?}"
: "${RUN_WINE_EXEC_NEXTEST:?}"

linux="$CARGO_TARGET_DIR/x86_64-unknown-linux-gnu/ci-test"
windows="$CARGO_TARGET_DIR/x86_64-pc-windows-gnu/ci-test"
helper="$linux/codex-linux-sandbox"
mapfile -t wine_env < "$WINE_ENV_FILE"
mkdir -p "$evidence/reports"
# Keep passing tests' output in the JUnit report, where the skip check reads it.
keep_output="$evidence/nextest-keep-output.toml"
printf '%s\n' '[profile.default.junit]' 'store-success-output = true' 'store-failure-output = true' > "$keep_output"

failed=()
cd "$codex_rs"

# keep_reports <name> <marker file>: copies the JUnit reports that nextest wrote since the marker into the evidence
# directory. nextest stores them under the target directory of the workspace it resolves, so both candidates are searched,
# and the directories found are recorded so that an empty result shows where to look.
keep_reports() {
  local name="$1" marker="$2" report
  find "$CARGO_TARGET_DIR" "$codex_rs/target" -type d -name nextest 2>/dev/null > "$evidence/nextest-locations-$name.txt" || true
  while IFS= read -r report; do
    mkdir -p "$evidence/reports/$name"
    cp --parents "$report" "$evidence/reports/$name"
  done < <(find "$CARGO_TARGET_DIR" "$codex_rs/target" -name junit.xml -newer "$marker" 2>/dev/null)
}

# run_group <name> <extra environment NAME=VALUE>... -- <nextest arguments>
run_group() {
  local name="$1"
  shift
  local group_env=()
  while [[ "$1" != -- ]]; do group_env+=("$1"); shift; done
  shift
  local marker="$evidence/marker-$name"
  touch "$marker"
  printf '::group::%s\n' "$name"
  set +e
  env "${wine_env[@]}" "${group_env[@]}" \
    "CARGO_BIN_EXE_codex-linux-sandbox=$helper" "CARGO_BIN_EXE_codex_linux_sandbox=$helper" \
    cargo-nextest nextest run --target x86_64-unknown-linux-gnu --cargo-profile ci-test --config 'profile.ci-test.package."*".opt-level=3' --no-fail-fast \
    --tool-config-file "keep-output:$keep_output" "$@" 2>&1 | tee "$evidence/nextest-$name.log"
  local status=${PIPESTATUS[0]}
  set -e
  printf '::endgroup::\n'
  keep_reports "$name" "$marker"
  printf '%s=%s\n' "$name" "$status" | tee -a "$evidence/group-status.txt"
  if [[ "$status" != 0 ]]; then failed+=("$name"); fi
}

run_group wine-support "CARGO_BIN_EXE_wine-smoke=$windows/wine-smoke.exe" -- -p wine-test-support

run_group wine-smoke "CARGO_BIN_EXE_wine-windows-exec-server=$windows/exec-server.exe" -- \
  -p extra-integration-tests -E 'binary(remote_env_windows_test)'

for release in current latest historical; do
  case "$release" in
    current) released="$CURRENT_CODEX" ;;
    latest) released="$LATEST_CODEX" ;;
    historical) released="$HISTORICAL_CODEX" ;;
  esac
  # Upstream runs these tests single-threaded: the tests install process-global dispatch state.
  run_group "compat-$release" "CARGO_BIN_EXE_bwrap=$linux/bwrap" "CODEX_TEST_CURRENT_CODEX=$CURRENT_CODEX" \
    "CODEX_TEST_RELEASED_CODEX=$released" -- -p extra-integration-tests -E 'binary(exec_server_compat_test)' --test-threads 1
done

# wine-exec-test-runner starts the Windows exec-server and runs the nextest command that the arguments file holds.
printf '%s\n' --target x86_64-unknown-linux-gnu --cargo-profile ci-test --config 'profile.ci-test.package."*".opt-level=3' --no-fail-fast \
  --tool-config-file "keep-output:$keep_output" \
  -E 'kind(test) & (package(codex-core) | package(codex-app-server))' > "$evidence/wine-exec-nextest-arguments.txt"
touch "$evidence/marker-wine-exec"
printf '::group::wine-exec\n'
set +e
env "${wine_env[@]}" "CARGO_BIN_EXE_wine-windows-exec-server=$windows/exec-server.exe" \
  "CARGO_BIN_EXE_codex-linux-sandbox=$helper" "CARGO_BIN_EXE_codex_linux_sandbox=$helper" \
  "CODEX_WINE_EXEC_TEST_BINARY=$RUN_WINE_EXEC_NEXTEST" "WINE_EXEC_NEXTEST_ARGS_FILE=$evidence/wine-exec-nextest-arguments.txt" \
  "$linux/wine-exec-test-runner" 2>&1 | tee "$evidence/nextest-wine-exec.log"
status=${PIPESTATUS[0]}
set -e
printf '::endgroup::\n'
keep_reports wine-exec "$evidence/marker-wine-exec"
printf 'wine-exec=%s\n' "$status" | tee -a "$evidence/group-status.txt"
if [[ "$status" != 0 ]]; then failed+=(wine-exec); fi

if (( ${#failed[@]} > 0 )); then
  printf 'Failed groups: %s\n' "${failed[*]}" >&2
  exit 1
fi
