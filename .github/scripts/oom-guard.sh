#!/usr/bin/env bash
set -euo pipefail

# Protects a hosted runner against memory exhaustion for a job's whole run, so a memory-starved job fails with a diagnosable
# error instead of losing the runner ("The hosted runner lost communication with the server", with no log).
#
#   start
#       Copies fit-build-resources.sh, add-windows-page-file.ps1, run-memory-limited.sh, run-memory-limited.ps1 and
#       stream-memory-samples.sh to $RUNNER_TEMP/oom-guard, so later steps run them from there after an upstream checkout
#       cleans the workspace. Then, by operating system:
#         Linux    lowers the OOM score of the runner's own processes to -1000, so a memory peak kills a build or test
#                  process, which fails visibly, instead of the runner, and starts stream-memory-samples.sh, which writes
#                  memory, swap and the largest process into the live log every 30 seconds.
#         macOS    prints the memory and memory-pressure level at the start of the job.
#         Windows  prints the physical memory and the commit limit at the start of the job.
#       macOS and Windows have no live-log sampler and no per-process OOM score. A step on those systems that compiles,
#       links or tests runs under run-memory-limited.sh, which limits and samples it.
#
# usage: oom-guard.sh start
# Environment: RUNNER_OS and RUNNER_TEMP, as on a GitHub Actions runner.
# Exit status: 0 on success; 2 for a usage error. A failure of the snapshot or of the OOM score never fails the job.
usage() {
  printf 'usage: %s start\n' "$0" >&2
  exit 2
}
[[ $# == 1 && "$1" == start ]] || usage
: "${RUNNER_OS:?RUNNER_OS must name the operating system}" "${RUNNER_TEMP:?RUNNER_TEMP must be set}"
scripts="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
guard="$RUNNER_TEMP/oom-guard"
mkdir -p "$guard"
for file in fit-build-resources.sh add-windows-page-file.ps1 run-memory-limited.sh run-memory-limited.ps1 \
  stream-memory-samples.sh; do
  cp "$scripts/$file" "$guard/"
done
case "$RUNNER_OS" in
  Linux)
    for runner_pid in $(pgrep -f 'Runner\.(Listener|Worker)' || true); do
      echo -1000 | sudo tee "/proc/$runner_pid/oom_score_adj" > /dev/null || true
    done
    bash "$guard/stream-memory-samples.sh" start
    ;;
  macOS)
    printf 'Memory at the start of the job: %s MiB, pressure level %s%% available\n' \
      "$(($(sysctl -n hw.memsize 2> /dev/null || echo 0) / 1048576))" "$(sysctl -n kern.memorystatus_level 2> /dev/null || echo unknown)"
    ;;
  Windows)
    # shellcheck disable=SC2016 # PowerShell, not Bash, expands the command's variables.
    powershell.exe -NoProfile -Command \
      '$os = Get-CimInstance Win32_OperatingSystem; "Memory at the start of the job: $([int]($os.TotalVisibleMemorySize / 1024)) MiB, commit limit $([int]($os.TotalVirtualMemorySize / 1024)) MiB"' \
      2> /dev/null | tr -d '\r' || true
    ;;
  *)
    printf 'unsupported operating system: %s\n' "$RUNNER_OS" >&2
    exit 2
    ;;
esac
