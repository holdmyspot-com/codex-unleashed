#!/usr/bin/env bash
set -euo pipefail

# Samples a Linux runner's memory, load, disk and I/O pressure every MEMORY_SAMPLE_SECONDS into the live log of whichever step is running, and into
# $RUNNER_TEMP/memory-live-samples.log. A runner lost to memory exhaustion leaves no log, so the live log is the only record
# that survives (see run-memory-limited.sh), but a step that runs an upstream action cannot be wrapped by that script.
# This sampler instead runs beside the job: it writes each sample to the standard output of the newest process that the
# runner's worker started with a pipe for output, which is the shell of the running step, so the runner streams the line
# into that step's log. A step that ends between the lookup and the write loses one sample.
#
# usage: stream-memory-samples.sh start    start the sampler detached, once, and return
#        stream-memory-samples.sh stop     stop it
#        stream-memory-samples.sh sample   print one sample (the sampler's own command)
# Environment: RUNNER_TEMP; MEMORY_SAMPLE_SECONDS (default 30); MEMORY_SAMPLE_WORKER, the worker's process name
# (default Runner.Worker; a test sets another).
# Exit status: 0 on success; 2 for a usage error or a platform other than Linux.
usage() {
  printf 'usage: %s <start|stop|sample> (on a Linux runner)\n' "$0" >&2
  exit 2
}
[[ $# == 1 && "${RUNNER_OS:-Linux}" == Linux ]] || usage

# Prints one line: the time, memory and swap in use, the memory available, the largest process, and the load, the free disk
# space of the root and of the workspace, and the io and memory pressure of the last 10 s (the kernel's PSI averages, when it
# has them). A runner lost mid-step leaves nothing else, so these fields show whether it was starved of disk or I/O.
sample() {
  local used available swap load root_free work_free io_pressure memory_pressure
  read -r used available < <(free -m | awk '/^Mem:/ { print $3, $7 }')
  swap="$(free -m | awk '/^Swap:/ { print $3 }')"
  load="$(cut -d ' ' -f 1 /proc/loadavg 2> /dev/null || true)"
  root_free="$(df -Pm / 2> /dev/null | awk 'NR == 2 { print $4 }')"
  work_free="$(df -Pm "${GITHUB_WORKSPACE:-$RUNNER_TEMP}" 2> /dev/null | awk 'NR == 2 { print $4 }')"
  io_pressure="$(awk '$1 == "some" { sub("avg10=", "", $2); print $2 }' /proc/pressure/io 2> /dev/null || true)"
  memory_pressure="$(awk '$1 == "some" { sub("avg10=", "", $2); print $2 }' /proc/pressure/memory 2> /dev/null || true)"
  printf 'memory-sample %s used=%sMiB available=%sMiB swap=%sMiB top=%s load=%s root_free=%sMiB work_free=%sMiB io_pressure=%s memory_pressure=%s\n' \
    "$(date -u +%H:%M:%S)" "$used" "$available" "${swap:-0}" \
    "$(ps -eo rss=,comm= --sort=-rss | head -n 1 | awk '{ printf "%dMiB %s", $1 / 1024, $2 }')" \
    "${load:-?}" "${root_free:-?}" "${work_free:-?}" "${io_pressure:-?}" "${memory_pressure:-?}"
}

# Writes a line to the live log: to the newest child of the runner's worker whose output is a pipe.
write_live() {
  local worker="$1" line="$2" child
  for child in $(pgrep -P "$worker" 2> /dev/null | sort -rn); do
    if [[ -p "/proc/$child/fd/1" ]]; then
      printf '%s\n' "$line" >> "/proc/$child/fd/1" 2> /dev/null && return 0
    fi
  done
  return 0
}

run_sampler() {
  local seconds="${MEMORY_SAMPLE_SECONDS:-30}" worker line
  while true; do
    line="$(sample)"
    printf '%s\n' "$line" >> "$RUNNER_TEMP/memory-live-samples.log"
    worker="$(pgrep -x "${MEMORY_SAMPLE_WORKER:-Runner.Worker}" | head -n 1 || true)"
    if [[ -n "$worker" ]]; then
      write_live "$worker" "$line" || true
    fi
    sleep "$seconds"
  done
}

pid_file="${RUNNER_TEMP:?}/memory-sampler.pid"
case "$1" in
  start)
    if [[ -f "$pid_file" ]] && kill -0 "$(cat "$pid_file")" 2> /dev/null; then
      exit 0
    fi
    nohup setsid bash "${BASH_SOURCE[0]}" run > /dev/null 2>&1 < /dev/null &
    printf '%s\n' "$!" > "$pid_file"
    printf 'Memory sampler started; samples go to the live log every %s s.\n' "${MEMORY_SAMPLE_SECONDS:-30}"
    ;;
  run) run_sampler ;;
  stop)
    if [[ -f "$pid_file" ]]; then
      kill "$(cat "$pid_file")" 2> /dev/null || true
      rm -f -- "$pid_file"
    fi
    ;;
  sample) sample ;;
  *) usage ;;
esac
