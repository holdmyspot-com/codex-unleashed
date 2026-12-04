#!/usr/bin/env bash
set -euo pipefail

# Checks that fit-build-resources.sh plans the job counts the hosted runners' measured outcomes require, and fails
# early, with the numbers, when no job fits.
#
# usage: test-fit-build-resources.sh
# Exit status: 0 when every case passes, 1 otherwise.
script="$(dirname -- "${BASH_SOURCE[0]}")/fit-build-resources.sh"
failures=0

# Expects the plan for the given measurements to choose the given job count.
expect_jobs() {
  local expected="$1"
  shift
  local output
  if ! output="$(bash "$script" plan "$@")"; then
    printf 'FAIL plan %s: exited %s\n%s\n' "$*" "$?" "$output"
    failures=$((failures + 1))
    return
  fi
  if [[ "$(sed -n 's/^jobs=//p' <<< "$output")" != "$expected" ]]; then
    printf 'FAIL plan %s: expected %s jobs\n%s\n' "$*" "$expected" "$output"
    failures=$((failures + 1))
    return
  fi
  printf 'ok plan %s -> %s jobs\n' "$*" "$expected"
}

# Hosted runners: ubuntu-24.04 and ubuntu-24.04-arm have 4 CPUs, 15982 MiB and a 3071 MiB image swap file;
# windows-2025 and windows-11-arm have 4 CPUs, 16379 MiB and a 2944 MiB page file; macos-15 has 3 CPUs and 7168 MiB;
# macos-15-intel has 4 CPUs and 14336 MiB.
expect_jobs 3 linux release 4 15982 $((3071 + 12288))
expect_jobs 3 linux test 4 15982 $((3071 + 8192))
# Run 46186000214: four jobs with only the image swap were OOM-killed.
expect_jobs 3 linux test 4 15982 3071
expect_jobs 4 linux check 4 15982 3071
# Run 47325300678: four jobs of the primary bundle committed 17371 MiB, over the 17275 MiB cap that the image's own
# page file leaves, so they need the 8 GiB of added paging, and fit three jobs without it.
expect_jobs 4 windows release 4 16379 $((2944 + 8192))
expect_jobs 3 windows release 4 16379 2944
expect_jobs 2 windows test 4 16379 $((2944 + 8192))
# Run 46199293172: two jobs exhausted the default commit limit.
expect_jobs 1 windows test 4 16379 2944
expect_jobs 4 windows check 4 16379 2944
expect_jobs 2 macos release 3 7168 0
expect_jobs 4 macos release 4 14336 0
expect_jobs 3 macos test 3 7168 0
expect_jobs 4 macos test 4 14336 0
expect_jobs 3 macos check 3 7168 0
# A larger runner gets more jobs, up to its CPU count.
expect_jobs 10 linux release 16 65536 0
expect_jobs 2 linux check 2 65536 0

if output="$(bash "$script" plan linux release 4 4096 0)"; then
  printf 'FAIL a 4 GiB runner was planned a release build\n%s\n' "$output"
  failures=$((failures + 1))
elif [[ "$output" != *'::error::'*'6144 MiB per job'*'2048 MiB'*'4096 MiB memory'* ]]; then
  printf 'FAIL the too-small runner error lacks its numbers: %s\n' "$output"
  failures=$((failures + 1))
else
  printf 'ok a 4 GiB runner fails early: %s\n' "$output"
fi

# Expects the disk that a cold build of a class needs on an operating system.
expect_disk() {
  local expected="$1" output
  shift
  output="$(bash "$script" disk "$@")"
  if [[ "$output" != "$expected" ]]; then
    printf 'FAIL disk %s: expected %s GiB, got %s\n' "$*" "$expected" "$output"
    failures=$((failures + 1))
    return
  fi
  printf 'ok disk %s -> %s GiB\n' "$*" "$expected"
}

# Run 46950277721: a cold Linux test build grew the disk by 74 GiB and the save and packaging then had no room, so the
# Linux test build needs more than the 60 GiB that macOS needs; the 90 is within the 110 GiB that a hosted image frees.
expect_disk 90 linux test
expect_disk 60 macos test
expect_disk 70 windows test
expect_disk 30 linux release
expect_disk 20 linux check

for arguments in 'disk linux bench' 'disk solaris test' 'disk linux' 'plan solaris release 4 1 1' 'plan linux bench 4 1 1' 'plan linux release four 1 1' 'apply release'; do
  read -r -a words <<< "$arguments"
  status=0
  bash "$script" "${words[@]}" 2> /dev/null || status=$?
  if [[ "$status" != 2 ]]; then
    printf 'FAIL %s: expected status 2, got %s\n' "$arguments" "$status"
    failures=$((failures + 1))
  else
    printf 'ok %s is rejected\n' "$arguments"
  fi
done

if ((failures > 0)); then
  printf '%s case(s) failed\n' "$failures"
  exit 1
fi
printf 'All fit-build-resources cases passed.\n'
