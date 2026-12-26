#!/usr/bin/env bash
# Tests build-voice-with-remote-cache.sh with a stand-in for the voice build.
set -euo pipefail

script="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/build-voice-with-remote-cache.sh"
work="$(mktemp -d)"
trap 'rm -rf -- "${work:?}"' EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

# The stand-in build records what each attempt saw, and fails when FAIL_WITH_CACHE or FAIL_ALWAYS applies.
cat > "$work/build" <<'BUILD'
#!/usr/bin/env bash
set -euo pipefail
source_root="$1" result_dir="$2" log="$3"
[[ ! -e "$result_dir" ]] || exit 9
mkdir "$result_dir"
cache=without
if [[ -f "$source_root/user.bazelrc" ]]; then
  cache=with
  cp "$source_root/user.bazelrc" "$log.bazelrc"
fi
echo "$cache ${BUILDBUDDY_API_KEY-unset}" >> "$log"
[[ -z "${FAIL_ALWAYS:-}" ]] || exit 7
[[ -z "${FAIL_WITH_CACHE:-}" || "$cache" == without ]] || exit 7
BUILD
chmod +x "$work/build"

# Runs one case in its own directory with the given key, and sets status to the script's exit status.
run_case() {
  case_dir="$work/$1"
  mkdir -p "$case_dir/source"
  status=0
  BUILDBUDDY_API_KEY="$2" bash "$script" "$case_dir/source" voice-test "$case_dir/result" \
    "$work/build" "$case_dir/source" "$case_dir/result" "$case_dir/log" > "$case_dir/output" || status=$?
  [[ ! -e "$case_dir/source/user.bazelrc" ]] || fail "$1: left the bazelrc behind"
}

expect_attempts() {
  [[ "$(cat "$case_dir/log")" == "$1" ]] || fail "$case_dir: attempts were '$(cat "$case_dir/log")', expected '$1'"
}

run_case no-key ''
(( status == 0 )) || fail "no-key: exit status $status"
expect_attempts 'without unset'

run_case cached test-key
(( status == 0 )) || fail "cached: exit status $status"
expect_attempts 'with unset'
grep -qx 'common --remote_instance_name=voice-test' "$case_dir/log.bazelrc" || fail 'cached: wrong instance name'
grep -qx 'common --remote_header=x-buildbuddy-api-key=test-key' "$case_dir/log.bazelrc" || fail 'cached: wrong key'

FAIL_WITH_CACHE=1 run_case cache-failure test-key
(( status == 0 )) || fail "cache-failure: exit status $status"
expect_attempts $'with unset\nwithout unset'
[[ -d "$case_dir/result-with-remote-cache" ]] || fail 'cache-failure: the failed result directory was not kept'
grep -q '::warning::' "$case_dir/output" || fail 'cache-failure: no warning'

FAIL_ALWAYS=1 run_case build-failure test-key
(( status == 7 )) || fail "build-failure: exit status $status, expected 7"
expect_attempts $'with unset\nwithout unset'

echo 'build-voice-with-remote-cache.sh: all cases passed'
