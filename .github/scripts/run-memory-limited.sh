#!/usr/bin/env bash
set -euo pipefail

# Runs a build command under a memory limit, so that running out of memory fails the command with a logged reason
# instead of losing the runner. A lost runner ends the job with only "The runner has received a shutdown signal"
# (exit 143) and skips every later step, including evidence uploads (Linux archive job 141040061181).
#
#   Linux    The command runs in its own systemd scope whose MemoryMax leaves MEMORY_RESERVE_MIB of RAM to the runner,
#            as the caller's user with all the caller's groups. Swap still absorbs peaks; when the scope cannot reclaim
#            more, the kernel kills a process inside the scope only. The runner's own processes are also excluded from
#            the kernel's OOM choice.
#   Windows  The command runs in a job object whose JobMemoryLimit is the commit limit (RAM plus page file) less
#            MEMORY_RESERVE_MIB. An allocation past the limit fails inside the command; the runner keeps its memory.
#   macOS    There is no per-process-group limit, so a watchdog stops the command's process group when the kernel's
#            available-memory level falls below MACOS_MIN_FREE_PERCENT.
#
# On every platform, memory use is sampled to the live log every MEMORY_SAMPLE_SECONDS, because the live log is the
# only record that survives a lost runner. When the limit is reached the script prints an ::error:: annotation that
# names out-of-memory as the cause, with the limit and the peak, and exits 137.
#
# usage: run-memory-limited.sh COMMAND [ARGUMENT...]
# Environment: MEMORY_RESERVE_MIB (default 2048), MEMORY_SAMPLE_SECONDS (default 30), MACOS_MIN_FREE_PERCENT
# (default 5).
# Exit status: the command's, 137 when it ran out of memory, 2 on a usage error.
if [[ $# == 0 ]]; then
  printf 'usage: %s COMMAND [ARGUMENT...]\n' "$0" >&2
  exit 2
fi
reserve_mib="${MEMORY_RESERVE_MIB:-2048}"
sample_seconds="${MEMORY_SAMPLE_SECONDS:-30}"
min_free_percent="${MACOS_MIN_FREE_PERCENT:-5}"
for value in "$reserve_mib" "$sample_seconds" "$min_free_percent"; do
  if [[ ! "$value" =~ ^[0-9]+$ ]]; then
    printf 'MEMORY_RESERVE_MIB, MEMORY_SAMPLE_SECONDS and MACOS_MIN_FREE_PERCENT must be whole numbers\n' >&2
    exit 2
  fi
done
label="$*"; label="${label:0:160}"
work="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/memory-limited.XXXXXX")"

out_of_memory() {
  printf '::error::The command ran out of memory (%s): %s\n' "$1" "$2"
  exit 137
}

run_linux() {
  local total_mib limit_mib unit cgroup status=0 since
  total_mib=$(($(awk '/^MemTotal:/ {print $2}' /proc/meminfo) / 1024))
  limit_mib=$((total_mib - reserve_mib))
  unit="memory-limited-${GITHUB_RUN_ID:-local}-${GITHUB_RUN_ATTEMPT:-0}-$$"
  cgroup="/sys/fs/cgroup/system.slice/$unit.scope"
  for runner_pid in $(pgrep -f 'Runner\.(Listener|Worker)' || true); do
    echo -1000 | sudo tee "/proc/$runner_pid/oom_score_adj" > /dev/null || true
  done
  printf 'Memory limit: %d MiB of %d MiB RAM, swap allowed\n' "$limit_mib" "$total_mib"
  # The sampler ends its sleep when stopped: an orphaned sleep would hold the caller's stdout open, so a command that
  # finishes at once would still wait out the sample period.
  (trap 'kill "$pause" 2>/dev/null; exit 0' TERM
  while sleep "$sample_seconds" & pause=$!; wait "$pause"; do
    peak="$(cat "$cgroup/memory.peak" 2>/dev/null || echo 0)"
    printf '%s\n' "$peak" > "$work/peak"
    printf 'memory-sample %s scope=%dMiB peak=%dMiB %s\n' "$(date -u +%H:%M:%S)" \
      $(($(cat "$cgroup/memory.current" 2>/dev/null || echo 0) / 1048576)) $((peak / 1048576)) \
      "$(awk '/^(MemAvailable|SwapFree):/ {printf "%s=%dMiB ", $1, $2 / 1024}' /proc/meminfo)"
  done) &
  local sampler=$!
  # sudo drops variables such as PATH and names that are not identifiers (CARGO_BIN_EXE_codex-linux-sandbox), so the
  # environment and the command pass through a NUL-separated file that the scope's shell replays with env -i.
  env -0 > "$work/command"
  printf '%s\0' "$@" >> "$work/command"
  chmod 644 "$work/command"
  since="$(date '+%Y-%m-%d %H:%M:%S')"
  # systemd-run's --uid drops the caller's supplementary groups, which loses the docker group and so access to the Docker
  # socket (the remote test lane failed with "permission denied while trying to connect to the Docker daemon socket" in
  # run 47325300678). The scope therefore starts as root and setpriv switches to the caller's user, primary group and
  # every supplementary group.
  local groups
  groups="$(id -G | tr ' ' ',')"
  # A build at its limit swaps heavily; low CPU and I/O weights keep the runner's own processes responsive meanwhile,
  # since hosted runners that stopped answering were lost mid-build with no logs.
  sudo systemd-run --scope --quiet --collect --unit="$unit" -p MemoryMax="${limit_mib}M" -p CPUWeight=20 -p IOWeight=20 \
    --working-directory="$PWD" \
    -- setpriv --reuid="$(id -u)" --regid="$(id -g)" --groups="$groups" \
    bash -c 'mapfile -d "" -t items < "$1"; exec env -i "${items[@]}"' memory-limited "$work/command" || status=$?
  kill "$sampler" 2>/dev/null || true
  local kernel_log=""
  if ((status != 0)); then
    kernel_log="$(sudo journalctl -k -o cat --since "$since" 2>/dev/null || true)"
  fi
  if [[ "$kernel_log" == *"$unit.scope"* && "$kernel_log" == *oom* ]]; then
    printf '%s\n' "$kernel_log" | grep -F -e 'Out of memory' -e 'oom-kill' | tail -5 || true
    out_of_memory "$label" "the kernel killed a process at the ${limit_mib} MiB limit (peak $(($(cat "$work/peak" 2>/dev/null || echo 0) / 1048576)) MiB of the last sample)"
  fi
  return "$status"
}

run_windows() {
  local status=0 shell_path output
  printf '%q ' "$@" > "$work/command.sh"
  shell_path="$(cygpath -w "$(command -v bash)")"
  output="$work/result.txt"
  # PowerShell 7 changes PSModulePath for its child processes; the script gets the caller's value back.
  local module_path=()
  if [[ -n "${PSModulePath:-}" ]]; then
    module_path=(-OriginalPSModulePath "$PSModulePath")
  fi
  pwsh -NoProfile -NonInteractive -File "$(cygpath -w "$(dirname "$0")/run-memory-limited.ps1")" \
    -Shell "$shell_path" -Script "$(cygpath -w "$work/command.sh")" -ReserveMiB "$reserve_mib" \
    -SampleSeconds "$sample_seconds" -Result "$(cygpath -w "$output")" "${module_path[@]}" || status=$?
  if [[ "$(cat "$output" 2>/dev/null)" == out-of-memory* ]]; then
    out_of_memory "$label" "$(sed 's/^out-of-memory //' "$output")"
  fi
  return "$status"
}

run_macos() {
  local status=0 level lowest=100
  set -m
  "$@" &
  local pid=$!
  set +m
  local elapsed=0
  while kill -0 "$pid" 2>/dev/null; do
    level="$(sysctl -n kern.memorystatus_level 2>/dev/null || echo 100)"
    ((level < lowest)) && lowest=$level
    if ((level < min_free_percent)); then
      printf 'Available memory fell to %s%%; largest processes:\n' "$level"
      ps -axo rss=,comm= | sort -rn | head -8 | awk '{printf "  %d MiB %s\n", $1 / 1024, $2}'
      kill -TERM -- "-$pid" 2>/dev/null || true
      sleep 10
      kill -KILL -- "-$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
      out_of_memory "$label" "available memory fell to ${level}% (limit ${min_free_percent}%)"
    fi
    if ((elapsed % sample_seconds == 0)); then
      printf 'memory-sample %s available=%s%% lowest=%s%%\n' "$(date -u +%H:%M:%S)" "$level" "$lowest"
    fi
    sleep 1
    elapsed=$((elapsed + 1))
  done
  wait "$pid" || status=$?
  return "$status"
}

case "${RUNNER_OS:-$(uname -s)}" in
  Linux) run_linux "$@" ;;
  Windows | MINGW* | MSYS*) run_windows "$@" ;;
  macOS | Darwin) run_macos "$@" ;;
  *)
    printf 'unsupported operating system: %s\n' "${RUNNER_OS:-$(uname -s)}" >&2
    exit 2
    ;;
esac
