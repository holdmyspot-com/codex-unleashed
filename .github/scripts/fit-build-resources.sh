#!/usr/bin/env bash
set -euo pipefail

# Sizes a Cargo build to the hosted runner it runs on, from measured resources, on Linux, macOS and Windows.
#
#   plan <os> <class> <cpus> <memory-mib> <swap-mib>
#       Prints jobs=<count>, budget_mib=<n> and job_mib=<n> for the given measurements, or prints an ::error:: with the
#       numbers and exits 1 when not even one job fits. It reads nothing from the runner, so tests drive it directly.
#   disk <os> <class>
#       Prints the free disk, in GiB, that a cold build of the class needs on the operating system. It reads nothing
#       from the runner, so tests drive it directly.
#   apply <class> <target-directory>
#       Measures the runner, frees disk on Linux when the target directory's file system lacks room for a cold build,
#       adds swap (Linux) or paging capacity (Windows) for the classes that need it, then writes the planned
#       CARGO_BUILD_JOBS to GITHUB_ENV. It exits 1 with an ::error:: and the numbers when the disk or memory cannot fit
#       a cold build, before Cargo starts. On Linux it also keeps the runner's own processes out of the OOM killer's
#       choice and samples memory every 20 seconds to $RUNNER_TEMP/memory-samples.log.
#
# <os> is linux, macos or windows; <class> is release (optimized, link-time-optimized binaries), test (the ci-test
# profile that `cargo nextest archive` builds) or check (`cargo clippy` and rustdoc on the dev profile).
#
# The budget is the memory left for rustc after a reserve for the runner and the build's other processes:
#   Linux: RAM - 2048 MiB + swap / 2. run-memory-limited.sh caps the build at RAM - 2048 MiB and lets it swap; swap is
#     counted at half because rustc pages swapped out at a link-time peak still have to come back in.
#   Windows: commit limit (RAM + page files) - 2048 MiB, the cap run-memory-limited.ps1 sets. Windows charges committed,
#     not touched, memory, so the whole page file counts.
#   macOS: RAM - 1024 MiB. macOS adds swap on demand and compresses memory, and run-memory-limited.sh watches the
#     kernel's memory pressure level instead of a byte limit.
# jobs = min(cpus, floor(budget / job_mib)). Each job_mib below is the per-job peak that the hosted runners' measured
# outcomes require, so the plan reproduces each measured-good job count and never cuts parallelism further:
#   release: Linux 6144 (3 jobs with 12 GiB swap finish; 4 exhausted memory and swap), Windows 4608 (4 jobs finish with
#     8 GiB more paging; four jobs of the primary bundle committed 17371 MiB and run-memory-limited.sh stopped them at the
#     17275 MiB cap that the image's 2944 MiB page file leaves in run 47325300678, though the same builds had finished
#     without the cap; with no added paging the plan gives 3 jobs),
#     macOS 2816 (Apple Silicon: 2 jobs in 2842 s, 3 jobs swapped for 6007 s; Intel: 4 jobs finish).
#   test: Linux 5120 (4 jobs with 3 GiB swap were OOM-killed in run 46186000214; 3 jobs with 8 GiB more finish),
#     Windows 10240 (2 jobs exhausted a 19323 MiB commit limit in run 46199293172; 2 jobs finish with 8 GiB more
#     paging), macOS 1792 (3 jobs on Apple Silicon finish with 27% of memory still available).
#   check: Linux 3584, Windows 4096, macOS 1792 (every runner finishes clippy at its CPU count). Windows clippy of the
#     test targets peaked at 15164 and 15608 MiB in run 49207610844, but four jobs committed 17277 MiB in run
#     49379526217 and run-memory-limited.sh stopped them at the 17275 MiB cap, so Windows adds 8 GiB of paging for
#     this class too and keeps four jobs.
# The disk each class needs free before a cold build, in GiB, includes the cache transfer and archive:
#   release 30 (one bundle's target grew to 9 GiB, and a job builds two bundles), test 90 on Linux, 60 on macOS and 70
#   on Windows (its target held 54 GiB when it ran out of memory), check 20 (clippy and rustdoc grew the disk by 8 to
#   11 GiB). The Linux figure is the 74 GiB by which the disk grew from the compiled-dependency restore to the end of
#   the nextest archive in run 46950277721 (a 56 GiB target and the archive), where the disk reached 100% and the
#   save and the packaging of the shard inputs then had no room, plus the 7 GiB that the compiled-state save stages
#   for its largest blob and the 1 GiB of shard inputs that the packaging writes, plus headroom. A hosted image's
#   unused toolchains free 27 GiB, so the figure is reachable. The 60 that preceded it came from a cold archive that grew
#   the disk by 41 GiB before the build's output grew.
#
# usage: fit-build-resources.sh plan <os> <class> <cpus> <memory-mib> <swap-mib>
#        fit-build-resources.sh disk <os> <class>
#        fit-build-resources.sh apply <class> <target-directory>
# Environment for apply: RUNNER_OS, RUNNER_TEMP and GITHUB_ENV, as on a GitHub Actions runner.
# Exit status: 0 on success; 1 when the runner cannot fit a cold build; 2 for invalid arguments; otherwise the failing
# tool's.

usage() {
  printf 'usage: %s plan <linux|macos|windows> <release|test|check> <cpus> <memory-mib> <swap-mib>\n' "$0" >&2
  printf '       %s disk <linux|macos|windows> <release|test|check>\n' "$0" >&2
  printf '       %s apply <release|test|check> <target-directory>\n' "$0" >&2
  exit 2
}

# Prints the per-job peak, in MiB, for an operating system and build class.
job_mib() {
  case "$1:$2" in
    linux:release) echo 6144 ;;
    windows:release) echo 4608 ;;
    macos:release) echo 2816 ;;
    linux:test) echo 5120 ;;
    windows:test) echo 10240 ;;
    macos:test) echo 1792 ;;
    linux:check) echo 3584 ;;
    windows:check) echo 4096 ;;
    macos:check) echo 1792 ;;
    *) return 1 ;;
  esac
}

# Prints the swap or paging capacity, in MiB, that apply adds for an operating system and build class.
added_swap_mib() {
  case "$1:$2" in
    linux:release) echo 12288 ;;
    linux:test|windows:release|windows:test|windows:check) echo 8192 ;;
    *) echo 0 ;;
  esac
}

# Prints the free disk, in GiB, that a cold build of a class needs on an operating system.
needed_disk_gib() {
  case "$1:$2" in
    *:release) echo 30 ;;
    windows:test) echo 70 ;;
    linux:test) echo 90 ;;
    *:test) echo 60 ;;
    *:check) echo 20 ;;
    *) return 1 ;;
  esac
}

# Prints jobs=, budget_mib= and job_mib= lines, or an ::error:: when no job fits.
plan() {
  local os="$1" class="$2" cpus="$3" memory="$4" swap="$5"
  local per_job budget jobs
  per_job="$(job_mib "$os" "$class")" || usage
  local number
  for number in "$cpus" "$memory" "$swap"; do
    [[ "$number" =~ ^[0-9]+$ ]] || usage
  done
  case "$os" in
    linux) budget=$((memory - 2048 + swap / 2)) ;;
    windows) budget=$((memory + swap - 2048)) ;;
    macos) budget=$((memory - 1024)) ;;
  esac
  jobs=$((budget / per_job))
  if ((jobs > cpus)); then
    jobs=$cpus
  fi
  if ((jobs < 1)); then
    printf '::error::A %s build needs %s MiB per job, but this %s runner leaves %s MiB (%s MiB memory, %s MiB swap).\n' \
      "$class" "$per_job" "$os" "$budget" "$memory" "$swap"
    return 1
  fi
  printf 'jobs=%s\nbudget_mib=%s\njob_mib=%s\n' "$jobs" "$budget" "$per_job"
}

# Prints the free space, in GiB, of the file system holding a directory.
free_gib() {
  df -Pk "$1" | awk 'NR == 2 { print int($4 / 1048576) }'
}

# Prints "<cpus> <memory-mib> <swap-mib>" for the running machine; on Windows the swap is the commit limit beyond RAM.
measure() {
  case "$1" in
    linux)
      printf '%s %s %s\n' "$(nproc)" \
        "$(awk '/^MemTotal:/ { print int($2 / 1024) }' /proc/meminfo)" \
        "$(awk '/^SwapTotal:/ { print int($2 / 1024) }' /proc/meminfo)"
      ;;
    macos)
      printf '%s %s 0\n' "$(sysctl -n hw.logicalcpu)" "$(($(sysctl -n hw.memsize) / 1048576))"
      ;;
    windows)
      local memory
      # shellcheck disable=SC2016 # PowerShell, not Bash, expands the command's variables.
      memory="$(powershell.exe -NoProfile -Command \
        '$os = Get-CimInstance Win32_OperatingSystem; "$($os.TotalVisibleMemorySize) $($os.TotalVirtualMemorySize)"' |
        tr -d '\r')"
      read -r visible virtual <<< "$memory"
      printf '%s %s %s\n' "$NUMBER_OF_PROCESSORS" "$((visible / 1024))" "$(((virtual - visible) / 1024))"
      ;;
  esac
}

# Deletes preinstalled toolchains that no Cargo build here uses, largest first, until the file system holding the
# target directory has the needed free space. Deleting only what the build needs keeps the step fast on a warm runner.
free_linux_disk() {
  local directory="$1" needed="$2" toolchain
  for toolchain in /usr/local/lib/android /usr/share/dotnet /opt/hostedtoolcache/CodeQL /usr/local/.ghcup \
    /usr/share/swift /opt/ghc; do
    (($(free_gib "$directory") >= needed)) && return 0
    if [[ -d "$toolchain" ]]; then
      printf 'Removing %s to free disk for the build.\n' "$toolchain"
      sudo rm -rf -- "$toolchain"
    fi
  done
}

# Adds a swap file of the given size where the disk has room for it beyond the build's needs.
add_linux_swap() {
  local directory="$1" needed="$2" swap_mib="$3"
  local swap_gib=$((swap_mib / 1024)) swapfile=/codex-build-swap
  # /mnt is a separate disk on some images; put the swap there when it has room so the build keeps the root disk.
  if [[ -d /mnt ]] && (($(free_gib /mnt) >= swap_gib + 4)) && [[ "$(df -P /mnt | awk 'NR == 2 { print $1 }')" != \
    "$(df -P "$directory" | awk 'NR == 2 { print $1 }')" ]]; then
    swapfile=/mnt/codex-build-swap
  elif (($(free_gib "$directory") < needed + swap_gib)); then
    free_linux_disk "$directory" $((needed + swap_gib))
    if (($(free_gib "$directory") < needed + swap_gib)); then
      printf 'Only %s GiB is free beside the build'\''s %s GiB, so no swap is added.\n' \
        "$(free_gib "$directory")" "$needed"
      return 0
    fi
  fi
  sudo fallocate -l "${swap_gib}G" "$swapfile"
  sudo chmod 600 "$swapfile"
  sudo mkswap "$swapfile" > /dev/null
  sudo swapon "$swapfile"
}

# Adds a page file on C: or, failing that, D:, whichever first keeps 12 GiB free beside it.
add_windows_page_file() {
  local swap_mib="$1" script drive
  script="$(dirname -- "${BASH_SOURCE[0]}")/add-windows-page-file.ps1"
  for drive in c d; do
    if [[ -d "/$drive" ]] && (($(free_gib "/$drive") >= swap_mib / 1024 + 12)); then
      pwsh -NoProfile -File "$(cygpath -w "$script")" -Path "$(cygpath -w "/$drive")pagefile-cargo.sys" \
        -MinimumMiB "$swap_mib" -MaximumMiB "$swap_mib"
      return 0
    fi
  done
  printf 'No drive has %s GiB free for paging capacity; the build runs with the existing page file.\n' \
    $((swap_mib / 1024 + 12))
}

apply() {
  local class="$1" directory="$2" os
  case "${RUNNER_OS:-}" in
    Linux) os=linux ;;
    macOS) os=macos ;;
    Windows) os=windows ;;
    *) usage ;;
  esac
  job_mib "$os" "$class" > /dev/null || usage
  : "${GITHUB_ENV:?GITHUB_ENV must name the job environment file}" "${RUNNER_TEMP:?RUNNER_TEMP must be set}"
  if command -v cygpath > /dev/null 2>&1; then
    directory="$(cygpath -u -- "$directory")"
  fi
  mkdir -p "$directory"
  local needed swap
  needed="$(needed_disk_gib "$os" "$class")"
  swap="$(added_swap_mib "$os" "$class")"
  local cpus memory measured_swap result
  read -r cpus memory measured_swap <<< "$(measure "$os")"
  printf 'Before sizing: %s CPUs, %s MiB memory, %s MiB swap, %s GiB free for %s\n' \
    "$cpus" "$memory" "$measured_swap" "$(free_gib "$directory")" "$directory"
  if [[ "$os" == linux ]]; then
    free_linux_disk "$directory" "$needed"
  fi
  local free
  free="$(free_gib "$directory")"
  if ((free < needed)); then
    printf '::error::A cold %s build needs %s GiB free for %s, but only %s GiB is free.\n' \
      "$class" "$needed" "$directory" "$free"
    df -Pk "$directory"
    return 1
  fi
  if ((swap > 0)); then
    case "$os" in
      linux) add_linux_swap "$directory" "$needed" "$swap" ;;
      windows)
        # Without the paging the plan above counts only the existing page file and sizes the jobs to it, so a failure to
        # add it costs parallelism, not the build.
        add_windows_page_file "$swap" || printf '::warning::Adding paging capacity failed; the build is sized to the existing page file.\n'
        ;;
    esac
  fi
  read -r cpus memory measured_swap <<< "$(measure "$os")"
  result="$(plan "$os" "$class" "$cpus" "$memory" "$measured_swap")" || {
    printf '%s\n' "$result"
    return 1
  }
  printf 'After sizing: %s CPUs, %s MiB memory, %s MiB swap, %s GiB free for %s\n%s\n' \
    "$cpus" "$memory" "$measured_swap" "$(free_gib "$directory")" "$directory" "$result"
  printf 'CARGO_BUILD_JOBS=%s\n' "$(sed -n 's/^jobs=//p' <<< "$result")" >> "$GITHUB_ENV"
  if [[ "$os" == linux ]]; then
    # A lost runner leaves no log, so keep the runner's own processes out of the kernel's OOM choice: a memory peak then
    # kills a build process, which fails visibly, instead of the runner (runs 45363974415 and 45364179895).
    local runner_pid
    for runner_pid in $(pgrep -f 'Runner\.(Listener|Worker)' || true); do
      echo -1000 | sudo tee "/proc/$runner_pid/oom_score_adj" > /dev/null || true
    done
    nohup setsid bash -c 'while true; do date -u +%H:%M:%S; free -m | sed -n "1,3p"; ps -eo rss,comm --sort=-rss | sed -n "1,4p"; sleep 20; done' \
      > "$RUNNER_TEMP/memory-samples.log" 2>&1 < /dev/null &
  fi
}

case "${1:-}" in
  plan)
    [[ $# == 6 ]] || usage
    plan "${@:2}"
    ;;
  disk)
    [[ $# == 3 ]] || usage
    [[ "$2" == linux || "$2" == macos || "$2" == windows ]] || usage
    needed_disk_gib "$2" "$3" || usage
    ;;
  apply)
    [[ $# == 3 ]] || usage
    apply "${@:2}"
    ;;
  *) usage ;;
esac
