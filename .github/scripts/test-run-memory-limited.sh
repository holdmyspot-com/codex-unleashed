#!/usr/bin/env bash
# The commands that the stand-ins run expand their variables when they run, not when the test writes them.
# shellcheck disable=SC2016
set -euo pipefail

# Checks run-memory-limited.sh on Linux against stand-ins for sudo, systemd-run, setpriv and journalctl: the command
# runs as the caller's user with every group the caller has (the Docker socket is reachable only through the docker
# group, and systemd-run's --uid drops it), keeps the caller's environment including multi-line values, returns its
# exit status, and reports a kernel out-of-memory kill as exit 137 with an ::error:: line.
#
# usage: test-run-memory-limited.sh
# Exit status: 0 when every case passes, 1 otherwise. The cases are skipped, with exit 0, off Linux.
if [[ "$(uname -s)" != Linux ]]; then
  printf 'SKIP: run-memory-limited.sh is tested on Linux\n'
  exit 0
fi
script="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/run-memory-limited.sh"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
failures=0

pass() { printf 'ok %s\n' "$1"; }
fail() {
  printf 'FAIL %s\n' "$1"
  failures=$((failures + 1))
}

bin="$work/bin"
mkdir -p "$bin" "$work/temp"
printf '#!/usr/bin/env bash\nexec "$@"\n' > "$bin/sudo"
printf '#!/usr/bin/env bash\necho ""\n' > "$bin/pgrep"
# systemd-run: records the unit, then runs what follows "--"; STUB_SCOPE_STATUS replaces the command's status.
cat > "$bin/systemd-run" <<'S'
#!/usr/bin/env bash
for argument in "$@"; do
  case "$argument" in --unit=*) printf '%s\n' "${argument#--unit=}" > "$STUB_DIR/unit" ;; esac
  printf '%s\n' "$argument" >> "$STUB_DIR/systemd-run-arguments"
done
while [[ "$1" != -- ]]; do shift; done
shift
"$@"
status=$?
exit "${STUB_SCOPE_STATUS:-$status}"
S
# setpriv: records its options, then runs the command (the stand-in does not change the user).
cat > "$bin/setpriv" <<'S'
#!/usr/bin/env bash
while [[ "$1" == --* ]]; do
  printf '%s\n' "$1" >> "$STUB_DIR/setpriv-options"
  shift
done
exec "$@"
S
cat > "$bin/journalctl" <<'S'
#!/usr/bin/env bash
if [[ -n "${STUB_OOM:-}" ]]; then
  printf 'oom-kill:constraint=CONSTRAINT_MEMCG,task_memcg=/system.slice/%s.scope\n' "$(cat "$STUB_DIR/unit")"
fi
S
chmod +x "$bin"/*

run_limited() {
  : > "$work/out"
  rm -f "$work/unit" "$work/setpriv-options" "$work/systemd-run-arguments"
  status=0
  RUNNER_OS=Linux RUNNER_TEMP="$work/temp" STUB_DIR="$work" PATH="$bin:$PATH" MEMORY_SAMPLE_SECONDS=1 \
    bash "$script" "$@" > "$work/out" 2>&1 || status=$?
}

run_limited true
expected_groups="$(id -G | tr ' ' ',')"
if [[ "$status" == 0 ]] \
  && grep -qx -- "--reuid=$(id -u)" "$work/setpriv-options" \
  && grep -qx -- "--regid=$(id -g)" "$work/setpriv-options" \
  && grep -qx -- "--groups=$expected_groups" "$work/setpriv-options"; then
  pass 'the command runs as the caller with all of the caller'\''s groups'
else
  fail "setpriv options: status $status"
  cat "$work/setpriv-options" "$work/out" 2>&1 || true
fi

if ! grep -q -e '^--uid' -e '^--gid' "$work/systemd-run-arguments"; then
  pass 'systemd-run is not given --uid or --gid, which drop the supplementary groups'
else
  fail 'systemd-run received --uid or --gid'
fi

status=0
env 'KEPT_VALUE=two words
and a second line' RUNNER_OS=Linux RUNNER_TEMP="$work/temp" STUB_DIR="$work" PATH="$bin:$PATH" \
  bash "$script" bash -c 'printf "%s" "$KEPT_VALUE" > "$STUB_DIR/seen"' > "$work/out" 2>&1 || status=$?
if [[ "$status" == 0 && "$(cat "$work/seen" 2>/dev/null)" == $'two words\nand a second line' ]]; then
  pass 'a multi-line environment value reaches the command unchanged'
else
  fail "environment replay: status $status, saw '$(cat "$work/seen" 2>/dev/null)'"
  cat "$work/out"
fi

run_limited sh -c 'exit 7'
if [[ "$status" == 7 ]]; then
  pass "the command's exit status is returned"
else
  fail "exit status $status, expected 7"
fi

status=0
STUB_OOM=1 STUB_SCOPE_STATUS=137 RUNNER_OS=Linux RUNNER_TEMP="$work/temp" STUB_DIR="$work" PATH="$bin:$PATH" \
  bash "$script" true > "$work/out" 2>&1 || status=$?
if [[ "$status" == 137 ]] && grep -q '^::error::The command ran out of memory (true)' "$work/out"; then
  pass 'a kernel out-of-memory kill exits 137 with an ::error:: line'
else
  fail "out of memory: status $status"
  cat "$work/out"
fi

# The macOS path runs here against a stand-in for sysctl. An interval that is not a multiple of the watchdog's tick
# must still produce a sample every interval, so a 3-second interval over a 5-second command gives samples at 0 and 3.
printf '#!/usr/bin/env bash\necho 80\n' > "$bin/sysctl"
chmod +x "$bin/sysctl"
status=0
RUNNER_OS=macOS RUNNER_TEMP="$work/temp" PATH="$bin:$PATH" MEMORY_SAMPLE_SECONDS=3 \
  bash "$script" sleep 5 > "$work/out" 2>&1 || status=$?
samples="$(grep -c '^memory-sample ' "$work/out" || true)"
if [[ "$status" == 0 && "$samples" == 2 ]]; then
  pass 'the macOS watchdog samples at the requested interval'
else
  fail "macOS sampling: status $status, $samples samples"
  cat "$work/out"
fi

status=0
RUNNER_OS=Linux RUNNER_TEMP="$work/temp" bash "$script" > "$work/out" 2>&1 || status=$?
if [[ "$status" == 2 ]] && grep -q '^usage:' "$work/out"; then
  pass 'no command exits 2 with the usage'
else
  fail "no command: status $status"
fi

if ((failures > 0)); then
  printf '%d case(s) failed\n' "$failures"
  exit 1
fi
printf 'PASS: run-memory-limited.sh\n'
