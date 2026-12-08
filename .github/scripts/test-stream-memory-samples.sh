#!/usr/bin/env bash
# Checks stream-memory-samples.sh on Linux: a fake runner worker (a copy of Bash with its own process name) runs a step whose
# standard output is a pipe, and the sampler must put its samples into that pipe and into the sample file.
# Test storage is created under TMPDIR when set, else the system temporary directory; it is removed on exit. Other platforms skip.
set -euo pipefail

if [[ "$(uname -s)" != Linux ]]; then
  printf 'SKIP: the live-log sampler is Linux-only\n'
  exit 0
fi
script_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
fixture="$(mktemp -d -t memory-samples-test.XXXXXX)"
trap 'bash "$script_root/stream-memory-samples.sh" stop 2> /dev/null || true; rm -rf -- "$fixture"' EXIT
export RUNNER_TEMP="$fixture" RUNNER_OS=Linux MEMORY_SAMPLE_SECONDS=1 MEMORY_SAMPLE_WORKER=FakeRunWorker
cp "$(command -v bash)" "$fixture/FakeRunWorker"
cat > "$fixture/step.sh" <<STEP
# The step: its output goes through a pipe, as the runner reads it.
sleep 6 | cat > "$fixture/live.log"
STEP
"$fixture/FakeRunWorker" "$fixture/step.sh" &
worker=$!
sleep 1
bash "$script_root/stream-memory-samples.sh" start
wait "$worker"
sleep 1
grep -Eq '^memory-sample [0-9:]+ used=[0-9]+MiB available=[0-9]+MiB swap=[0-9]+MiB top=.* load=[0-9.?]+ root_free=[0-9?]+MiB work_free=[0-9?]+MiB io_pressure=[0-9.?]+ memory_pressure=[0-9.?]+$' "$fixture/live.log" ||
  { printf 'FAIL: no sample reached the step output:\n' >&2; cat "$fixture/live.log" >&2; exit 1; }
test "$(grep -c '^memory-sample' "$fixture/live.log")" -ge 2
grep -q '^memory-sample' "$fixture/memory-live-samples.log"
bash "$script_root/stream-memory-samples.sh" stop
test ! -e "$fixture/memory-sampler.pid"
printf 'PASS: memory samples reach the running step'"'"'s output and the sample file\n'
