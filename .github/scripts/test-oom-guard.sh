#!/usr/bin/env bash
# The stand-in tools expand their variables when they run, not when the test writes them.
# shellcheck disable=SC2016
set -euo pipefail

# Checks that oom-guard.sh copies the memory-protection scripts to $RUNNER_TEMP/oom-guard, protects the runner on each
# operating system through the tools the runner provides, and fails on a usage error. The tools it calls are stubs.
#
# usage: test-oom-guard.sh
# Exit status: 0 when every case passes, 1 otherwise.
script_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
failures=0

pass() { printf 'ok %s\n' "$1"; }
fail() {
  printf 'FAIL %s\n' "$1"
  failures=$((failures + 1))
}

# A scripts directory holding the real oom-guard.sh beside stand-ins for the five scripts it copies, and a bin directory
# of stand-in tools that record how they were called.
scripts="$work/scripts"
bin="$work/bin"
mkdir -p "$scripts" "$bin"
cp "$script_root/oom-guard.sh" "$scripts/"
for file in fit-build-resources.sh add-windows-page-file.ps1 run-memory-limited.sh run-memory-limited.ps1; do
  printf '# stand-in %s\n' "$file" > "$scripts/$file"
done
printf '#!/usr/bin/env bash\necho "sampler $*" >> "$TOOL_LOG"\n' > "$scripts/stream-memory-samples.sh"
printf '#!/usr/bin/env bash\necho 111 222\n' > "$bin/pgrep"
printf '#!/usr/bin/env bash\ncat > /dev/null\necho "sudo $*" >> "$TOOL_LOG"\n' > "$bin/sudo"
printf '#!/usr/bin/env bash\ncase "$*" in *hw.memsize) echo 17179869184 ;; *) echo 80 ;; esac\n' > "$bin/sysctl"
printf '#!/usr/bin/env bash\necho "powershell $*" >> "$TOOL_LOG"\necho "Memory at the start of the job: 16384 MiB, commit limit 20480 MiB"\n' \
  > "$bin/powershell.exe"
chmod +x "$bin"/* "$scripts"/*.sh

# Runs oom-guard.sh start as the given operating system with the stand-in tools first on PATH; the output is in
# $work/out, the tool calls in $work/tools.log and the exit status in $status.
run_guard() {
  local os="$1"
  : > "$work/tools.log"
  rm -rf -- "$work/temp"
  mkdir -p "$work/temp"
  status=0
  RUNNER_OS="$os" RUNNER_TEMP="$work/temp" TOOL_LOG="$work/tools.log" PATH="$bin:$PATH" \
    bash "$scripts/oom-guard.sh" start > "$work/out" 2>&1 || status=$?
}

for os in Linux macOS Windows; do
  run_guard "$os"
  missing=""
  for file in fit-build-resources.sh add-windows-page-file.ps1 run-memory-limited.sh run-memory-limited.ps1 \
    stream-memory-samples.sh; do
    [[ -f "$work/temp/oom-guard/$file" ]] || missing+=" $file"
  done
  if [[ "$status" == 0 && -z "$missing" ]]; then
    pass "$os start exits 0 and copies the scripts"
  else
    fail "$os start: status $status, missing:$missing"
    cat "$work/out"
  fi
done

run_guard Linux
if [[ "$(grep -c '^sudo tee /proc/[0-9]*/oom_score_adj$' "$work/tools.log")" == 2 ]] \
  && grep -qx 'sampler start' "$work/tools.log"; then
  pass 'Linux lowers each runner process OOM score and starts the memory sampler'
else
  fail 'Linux OOM score or sampler'
  cat "$work/tools.log"
fi

run_guard macOS
if grep -q 'Memory at the start of the job: 16384 MiB, pressure level 80% available' "$work/out" \
  && [[ ! -s "$work/tools.log" ]]; then
  pass 'macOS prints the memory and pressure level and starts no sampler'
else
  fail 'macOS snapshot'
  cat "$work/out"
fi

run_guard Windows
if grep -q 'Memory at the start of the job: 16384 MiB, commit limit 20480 MiB' "$work/out" \
  && grep -q '^powershell ' "$work/tools.log"; then
  pass 'Windows prints the memory and commit limit'
else
  fail 'Windows snapshot'
  cat "$work/out"
fi

# A failing snapshot never fails the job.
printf '#!/usr/bin/env bash\nexit 1\n' > "$bin/powershell.exe"
run_guard Windows
if [[ "$status" == 0 ]]; then
  pass 'a failing Windows snapshot does not fail the job'
else
  fail "a failing Windows snapshot exited $status"
fi

run_guard Plan9
if [[ "$status" == 2 ]] && grep -q 'unsupported operating system: Plan9' "$work/out"; then
  pass 'an unsupported operating system exits 2'
else
  fail "unsupported operating system: status $status"
  cat "$work/out"
fi

status=0
RUNNER_OS=Linux RUNNER_TEMP="$work/temp" bash "$scripts/oom-guard.sh" > "$work/out" 2>&1 || status=$?
if [[ "$status" == 2 ]] && grep -q '^usage:' "$work/out"; then
  pass 'a missing argument exits 2 with the usage'
else
  fail "missing argument: status $status"
fi

status=0
env -u RUNNER_OS RUNNER_TEMP="$work/temp" bash "$scripts/oom-guard.sh" start > "$work/out" 2>&1 || status=$?
if [[ "$status" != 0 ]] && grep -q 'RUNNER_OS must name' "$work/out"; then
  pass 'a missing RUNNER_OS fails with its name'
else
  fail "missing RUNNER_OS: status $status"
fi

if ((failures > 0)); then
  printf '%d case(s) failed\n' "$failures"
  exit 1
fi
printf 'PASS: oom-guard.sh\n'
