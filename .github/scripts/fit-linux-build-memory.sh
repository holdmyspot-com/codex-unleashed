#!/usr/bin/env bash
set -euo pipefail

# Fits a release build into a hosted Linux runner's memory: adds a 12 GB swap file, limits Cargo to two (x86-64) or three (ARM) concurrent
# jobs through GITHUB_ENV, and starts a background sampler that writes memory use every 20 seconds to
# $RUNNER_TEMP/memory-samples.log, so an out-of-memory run leaves evidence for a later step to print.
#
# Upstream builds its packages on a larger repository-owned runner (`<repo>-linux-arm64`) with Cargo's default job
# count and no swap. The hosted ubuntu-24.04-arm runner has 4 CPUs and 16 GB; four concurrent rustc and thin-LTO
# processes exhausted its memory and the runner was lost mid-build ("shutdown signal", exit 143) in package dry run
# 42860267858 and smoke run 42940948378, both while compiling codex-exec. Three jobs without swap were lost the same way
# in release dry run 43295198971. The release-build workflow measured the same limit on this runner type: three Cargo
# jobs finish fastest, four run out of memory. The release profile (LTO, codegen units, optimization level) is
# unchanged. Swap absorbs the link-time peaks.
#
# usage: fit-linux-build-memory.sh
# Environment: SWAP_GB, the swap file size in GB (default 12). A job whose build output nearly fills the root disk
# passes a smaller size, because the swap file shares that disk.
# Exit status: 0 on success; 2 when not run on a Linux runner; otherwise the failing tool's.
if [[ $# != 0 || "${RUNNER_OS:-}" != Linux ]]; then
  printf 'usage: %s (on a Linux GitHub Actions runner)\n' "$0" >&2
  exit 2
fi
free -h
swapon --show || true
df -h / /mnt 2>/dev/null || df -h /
swapfile=/mnt/codex-build-swap
if [[ ! -d /mnt ]] || [[ "$(df --output=avail -BG /mnt | tail -1 | tr -dc 0-9)" -lt 20 ]]; then
  swapfile=/codex-build-swap
fi
swap_gb="${SWAP_GB:-12}"
if [[ ! "$swap_gb" =~ ^[1-9][0-9]*$ ]]; then
  printf 'SWAP_GB must be a positive whole number of GB: %s\n' "$swap_gb" >&2
  exit 2
fi
sudo fallocate -l "${swap_gb}G" "$swapfile"
sudo chmod 600 "$swapfile"
sudo mkswap "$swapfile"
sudo swapon "$swapfile"
free -h
# The x86-64 hosted runner (4 CPUs, 16 GB) lost communication with the server at the same point of the package build
# in attempts 3 and 4 of draft rehearsal 47944813137 (about 47 minutes in, with three jobs and 12 GB of swap), the
# signature of memory starvation, so it takes two jobs. The ARM runner keeps the three jobs it was measured with.
if [[ "$(uname -m)" == x86_64 ]]; then
  echo 'CARGO_BUILD_JOBS=2' >> "$GITHUB_ENV"
else
  echo 'CARGO_BUILD_JOBS=3' >> "$GITHUB_ENV"
fi
# A lost runner leaves no log, so keep the runner's own processes out of the kernel's OOM choice: a memory peak then
# kills a build or test process, which fails visibly, instead of the runner (runs 45363974415 and 45364179895).
for runner_pid in $(pgrep -f 'Runner\.(Listener|Worker)' || true); do
  echo -1000 | sudo tee "/proc/$runner_pid/oom_score_adj" > /dev/null || true
done
nohup setsid bash -c 'while true; do date -u +%H:%M:%S; free -m | sed -n "1,3p"; ps -eo rss,comm --sort=-rss | sed -n "1,4p"; sleep 20; done' \
  > "$RUNNER_TEMP/memory-samples.log" 2>&1 < /dev/null &
