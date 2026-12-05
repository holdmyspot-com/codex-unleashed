#!/usr/bin/env bash
set -euo pipefail

# Transfers a sealed voice runtime build result of a Linux or Windows package job through GHCR, so a job whose patched source
# was built before does not build it again (the build takes 9 to 14 minutes).
#
#   restore <target> <build-commit> <result-dir>
#       Pulls the entry for exactly these inputs into <result-dir>, which must not exist, and checks that it is a completed
#       producer result for this commit and target. Exit status: 0 for a hit, 3 for a miss or an entry that failed its checks
#       (<result-dir> is removed), 2 for a usage error. A registry failure is a miss, never a failure of the job.
#   save <target> <build-commit> <result-dir>
#       Pushes <result-dir> unless the entry exists. Call it only after the package that embeds the result passed its final
#       verification, so that every entry is a result that was used successfully. A failed push is a warning. Exit status: 0.
#
# The entry is keyed on the inputs of the build and nothing else: the target, the commit of the patched source that the
# producer embeds in the voice helper (the commit also fixes the Bazel version, the toolchain pins and the producer script,
# which the patch queue installs), and the runner's operating system, architecture and image, whose toolchains the build
# links against. It is not keyed on the Cargo state, the legal documents or the tooling runtime, none of which the voice
# build reads, and a change to them leaves the entry usable. The macOS bundles keep their own, stricter cache
# (macos-sealed-voice-cache.sh).
#
# Environment: RUNNER_OS, RUNNER_ARCH and RUNNER_TEMP, as on a GitHub Actions runner; ImageOS when the image sets it;
# a logged-in oras; CARGO_CACHE_REPOSITORY, or GITHUB_REPOSITORY_OWNER and the cargo-cache-package file beside this script.
usage() {
  printf 'usage: %s <restore|save> <target> <build-commit> <result-dir>\n' "$0" >&2
  exit 2
}
if [[ $# != 4 || ( "$1" != restore && "$1" != save ) ]]; then usage; fi
operation="$1" target="$2" build_commit="$3" result_dir="$4"
[[ "$target" =~ ^[a-z0-9_]+(-[a-z0-9_]+)+$ && "$build_commit" =~ ^[0-9a-f]{40}$ ]] || usage
: "${RUNNER_OS:?}" "${RUNNER_ARCH:?}" "${RUNNER_TEMP:?}"
if [[ -z "${CARGO_CACHE_REPOSITORY:-}" ]]; then
  CARGO_CACHE_REPOSITORY="ghcr.io/$(printf '%s' "${GITHUB_REPOSITORY_OWNER:?Set the GHCR cache repository}" |
    LC_ALL=C tr '[:upper:]' '[:lower:]')/$(cat "$(dirname -- "${BASH_SOURCE[0]}")/cargo-cache-package")"
fi
archive_tar=tar
if command -v gtar > /dev/null 2>&1; then archive_tar=gtar; fi
lower() { printf '%s' "$1" | LC_ALL=C tr '[:upper:]' '[:lower:]' | LC_ALL=C tr -c 'a-z0-9_\n.-' '-'; }
tag="voice-runtime-v1-$(lower "$RUNNER_OS")-$(lower "$RUNNER_ARCH")-$(lower "${ImageOS:-unknown}")-$target-$build_commit"
work="$(mktemp -d "$RUNNER_TEMP/codex-voice-cache.XXXXXX")"
trap 'rm -rf -- "$work"' EXIT
archive="$work/voice-runtime.tar.zst"
started="$SECONDS"

# Runs a registry command, repeating it while its stderr reports a rate limit, a server error or a broken connection,
# for at most five attempts. The command's stdout is the caller's. This is the function of ghcr-cargo-home-cache.sh, which
# workflows copy without its neighbours, so it is repeated here.
oras_retry() {
  local attempt status error_file delay backoff
  error_file="$(mktemp "$work/oras-retry.XXXXXX")"
  for ((attempt = 1; ; ++attempt)); do
    status=0
    "$@" 2> "$error_file" || status=$?
    cat "$error_file" >&2
    if [[ "$status" == 0 ]]; then
      rm -f -- "$error_file"
      return 0
    fi
    if ((attempt == 5)) || ! grep -Eiq 'toomanyrequests|too many requests|(^|[^0-9])429([^0-9]|$)|rate limit|retry-after|internal server error|bad gateway|service unavailable|gateway time-?out|status code 5[0-9]{2}|status: 5[0-9]{2}|http 5[0-9]{2}|stream error|protocol_error|internal_error|goaway|connection reset|connection refused|broken pipe|unexpected eof|i/o timeout|timed out|timeout|temporarily unavailable|unknown: unknown error' "$error_file"; then
      rm -f -- "$error_file"
      return "$status"
    fi
    backoff=$((${CARGO_CACHE_RETRY_BASE_SECONDS:-5} * (1 << (attempt - 1))))
    delay=$((backoff + RANDOM % (backoff / 2 + 1)))
    if ((delay > 60)); then delay=60; fi
    printf 'Registry call %s attempt %s of 5 was refused for a transient reason (status %s); retrying in %s s.\n' \
      "$2" "$attempt" "$status" "$delay" >&2
    sleep "$delay"
  done
}

# Prints the completed result's problems, one per line, or nothing for a result that is complete and for this build.
result_problems() {
  local root="$1"
  [[ -f "$root/completed" ]] || printf 'no completed marker\n'
  [[ -d "$root/release" ]] || printf 'no release directory\n'
  [[ -d "$root/verification" ]] || printf 'no verification directory\n'
  if [[ -f "$root/evidence/release_files.json" ]]; then
    grep -Fq -- "\"source_commit\": \"$build_commit\"" "$root/evidence/release_files.json" ||
      printf 'the inventory names another source commit\n'
    grep -Fq -- "\"app_target\": \"$target\"" "$root/evidence/release_files.json" ||
      printf 'the inventory names another target\n'
  else
    printf 'no release file inventory\n'
  fi
}

case "$operation" in
  restore)
    if [[ -e "$result_dir" ]]; then
      printf 'voice_runtime_cache=skipped reason=result-exists\n'
      exit 3
    fi
    digest="$(oras_retry oras resolve "$CARGO_CACHE_REPOSITORY:$tag" 2> /dev/null)" || digest=""
    if [[ -z "$digest" ]]; then
      printf 'voice_runtime_cache=miss tag=%s\n' "$tag"
      exit 3
    fi
    if ! ( cd "$work" && oras_retry oras pull "$CARGO_CACHE_REPOSITORY@$digest" --output . ); then
      printf 'voice_runtime_cache=miss tag=%s reason=pull-failed\n' "$tag"
      exit 3
    fi
    mkdir -p "$result_dir"
    if ! "$archive_tar" --zstd -xf - -C "$result_dir" < "$archive"; then
      rm -rf -- "$result_dir"
      printf 'voice_runtime_cache=miss tag=%s reason=extract-failed\n' "$tag"
      exit 3
    fi
    problems="$(result_problems "$result_dir")"
    if [[ -n "$problems" ]]; then
      rm -rf -- "$result_dir"
      printf 'voice_runtime_cache=miss tag=%s reason=%s\n' "$tag" "$(printf '%s' "$problems" | tr '\n' ';')"
      exit 3
    fi
    printf 'voice_runtime_cache=hit tag=%s digest=%s seconds=%s\n' "$tag" "$digest" "$((SECONDS - started))"
    ;;
  save)
    if oras_retry oras resolve "$CARGO_CACHE_REPOSITORY:$tag" > /dev/null 2>&1; then
      printf 'voice_runtime_cache=present tag=%s\n' "$tag"
      exit 0
    fi
    problems="$(result_problems "$result_dir")"
    if [[ -n "$problems" ]]; then
      printf '::warning::The voice runtime was not cached: %s\n' "$(printf '%s' "$problems" | tr '\n' ';')"
      exit 0
    fi
    "$archive_tar" --format=pax --zstd -cf - -C "$result_dir" . > "$archive"
    du -sk "$archive"
    if ( cd "$work" && oras_retry oras push "$CARGO_CACHE_REPOSITORY:$tag" \
      --artifact-type application/vnd.codex-unleashed.voice-runtime.v1 \
      'voice-runtime.tar.zst:application/vnd.codex-unleashed.voice-runtime.tar+zstd' ); then
      printf 'voice_runtime_cache=saved tag=%s seconds=%s\n' "$tag" "$((SECONDS - started))"
    else
      printf '::warning::Saving the voice runtime failed; the next job builds it again.\n'
    fi
    ;;
esac
