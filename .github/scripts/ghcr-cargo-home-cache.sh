#!/usr/bin/env bash
set -euo pipefail

# Transfer Cargo's download state (registry index, downloaded crates, git database and git checkouts) under a
# cargo-home-v2 tag keyed by the OS, the architecture and the hash of codex-rs/Cargo.lock as it is when the
# command runs, so run it after the patches are applied. Restore falls back to the newest saved entry for the same
# OS and architecture (the -latest tag) on a miss. Save pushes only when no entry exists for the exact key, and
# moves -latest to it. The extracted registry sources (registry/src) and bin are not stored: Cargo re-extracts the
# sources from the stored crates, whose files keep the modification time of the crate archive.
#
# The git checkouts are stored because a fresh one costs a network clone of every submodule (rusty_v8 has about 20, the
# Windows build spent 5.5 minutes on them) and because its files then carry the time of the clone. A build script that
# lists them in rerun-if-changed (v8's) is rerun, and the crates built with it recompile, when a file is newer than
# the build script's recorded output; a compiled state restored from an earlier run therefore recompiled v8 and the
# crates that use it after every exact hit. Every file under git/checkouts is therefore given a fixed old time
# (2001-01-01 UTC), after a restore and before a save, so no restored output is older than a checkout. This script
# never touches a source file of the workspace.
#
# The path is CARGO_HOME, or the default of the operating system. The build's own path can differ: upstream's
# build-cargo-package-binaries sets it to $GITHUB_WORKSPACE/.cargo-home on Linux after any earlier step, so the
# workflow passes that path in CARGO_HOME for this script.
#
# Every outcome exits 0: an unavailable cache costs time, never the build. A registry call refused for a passing
# reason (a rate limit or a server error) is repeated up to five times first.
# Requires oras to be logged in and RUNNER_TEMP. CARGO_CACHE_REPOSITORY defaults to ghcr.io/<repository owner>/<the
# package named by cargo-cache-package beside this script>; CODEX_REPO_ROOT defaults to GITHUB_WORKSPACE.
if [[ $# != 1 || ( "$1" != restore && "$1" != save ) ]]; then
  printf 'usage: %s <restore|save>\n' "$0" >&2
  exit 2
fi
operation="$1"
: "${RUNNER_TEMP:?RUNNER_TEMP must name owned cache-transfer storage}"
if [[ -z "${CARGO_CACHE_REPOSITORY:-}" ]]; then
  CARGO_CACHE_REPOSITORY="ghcr.io/$(printf '%s' "${GITHUB_REPOSITORY_OWNER:?Set the GHCR cache repository}" |
    LC_ALL=C tr '[:upper:]' '[:lower:]')/$(cat "$(dirname -- "${BASH_SOURCE[0]}")/cargo-cache-package")"
fi
: "${CODEX_REPO_ROOT:=${GITHUB_WORKSPACE:?Set the source checkout}}"

cargo_home="${CARGO_HOME:-}"
if [[ -z "$cargo_home" ]]; then
  case "$OSTYPE" in
    msys*|cygwin*) cargo_home="$(cygpath -u -- "$USERPROFILE")/.cargo" ;;
    *) cargo_home="$HOME/.cargo" ;;
  esac
fi
case "$OSTYPE" in
  msys*|cygwin*) cargo_home="$(cygpath -u -- "$cargo_home")" ;;
esac
archive_tar=tar
if command -v gtar > /dev/null 2>&1; then
  archive_tar=gtar
fi
# The file is read from standard input: GNU sha256sum prefixes its output line with a backslash when the file name
# contains one, as a Windows runner's checkout path does, and that backslash made the key an invalid registry tag.
if command -v sha256sum > /dev/null 2>&1; then
  lock_digest="$(sha256sum < "$CODEX_REPO_ROOT/codex-rs/Cargo.lock" | cut -d ' ' -f 1)"
else
  lock_digest="$(shasum -a 256 < "$CODEX_REPO_ROOT/codex-rs/Cargo.lock" | cut -d ' ' -f 1)"
fi
# Save reuses the key restore computed: the build can rewrite Cargo.lock in between.
key_file="$RUNNER_TEMP/cargo-home-cache.lock-digest"
if [[ "$operation" == save && -s "$key_file" ]]; then
  lock_digest="$(cat "$key_file")"
else
  printf '%s\n' "$lock_digest" > "$key_file"
fi
family="cargo-home-v2-$(printf '%s-%s' "$RUNNER_OS" "$RUNNER_ARCH" | LC_ALL=C tr '[:upper:]' '[:lower:]')"
exact="$family-$lock_digest"
latest="$family-latest"
state_paths=(registry/index registry/cache git/db git/checkouts)

work_directory="$(mktemp -d "$RUNNER_TEMP/codex-cargo-home.XXXXXX")"
trap 'rm -rf -- "$work_directory"' EXIT
archive="$work_directory/cargo-home.tar.zst"

# Runs a registry command, repeating it while its stderr reports a rate limit, a server error or a broken connection,
# for at most five attempts. The command's stdout is the caller's; each attempt's stderr is passed on. The first wait is
# CARGO_CACHE_RETRY_BASE_SECONDS (default 5) and each later one doubles it; tests set it to 0. This is the function of
# ghcr-cargo-target-cache.sh, which workflows copy without its neighbours, so it is repeated here.
oras_retry() {
  local attempt status error_file delay backoff asked
  error_file="$(mktemp "$work_directory/oras-retry.XXXXXX")"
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
    # The registry's own request, a Go duration such as 11.6ms or 2s, or a count of seconds, raises the wait. A
    # refusal without one leaves grep and so the pipeline failing, which must not end the script.
    asked="$(grep -Eio 'retry-after: *[0-9]+(\.[0-9]+)?(ms|s|m)?' "$error_file" | head -n 1 | sed -E 's/^[^:]*: *//' |
      awk '{ value = $1 + 0; unit = $1; sub(/^[0-9.]+/, "", unit);
        if (unit == "ms") value /= 1000; else if (unit == "m") value *= 60;
        printf "%d", (value == int(value)) ? value : int(value) + 1 }' || true)"
    if [[ -n "$asked" ]] && ((asked > 120)); then
      rm -f -- "$error_file"
      return "$status"
    fi
    if [[ -n "$asked" ]] && ((asked > delay)); then delay="$asked"; fi
    if ((delay > 60)); then delay=60; fi
    printf 'Registry call %s attempt %s of 5 was refused for a transient reason (status %s); retrying in %s s.\n' \
      "$2" "$attempt" "$status" "$delay" >&2
    sleep "$delay"
  done
}

# Gives every file under git/checkouts that is newer than the fixed time that time (find -quit is not in macOS find, so
# sed ends the listing), so a checkout is never newer than the
# outputs a compiled state restored beside it holds. The time is given as a local one with TZ=UTC because GNU and BSD
# touch (macOS) agree on -t but not on -d.
normalize_checkout_times() {
  local checkouts="$cargo_home/git/checkouts" changed
  [[ -d "$checkouts" ]] || return 0
  changed="$(TZ=UTC find "$checkouts" -newermt 2001-01-01 -print | sed -n 1p)"
  [[ -n "$changed" ]] || { printf 'cargo_home_checkout_times=already-fixed\n'; return 0; }
  TZ=UTC find "$checkouts" -newermt 2001-01-01 -exec touch -h -t 200101010000 {} +
  printf 'cargo_home_checkout_times=fixed\n'
}

resolve() {
  oras_retry oras resolve "$CARGO_CACHE_REPOSITORY:$1" 2> /dev/null
}

# A failed subshell needs "|| soft": Bash 3.2, which macOS ships, exits on it without running the ERR trap.
soft() {
  printf 'Cargo home cache %s failed (exit %s); continuing without it.\n' "$operation" "$?" >&2
  exit 0
}
trap soft ERR

case "$operation" in
  restore)
    mkdir -p "$cargo_home"
    for tag in "$exact" "$latest"; do
      if digest="$(resolve "$tag")"; then
        ( cd "$work_directory" && oras_retry oras pull "$CARGO_CACHE_REPOSITORY@$digest" --output . ) || soft
        "$archive_tar" --zstd -xf - -C "$cargo_home" < "$archive"
        normalize_checkout_times
        printf 'cargo_home_cache=hit tag=%s digest=%s\n' "$tag" "$digest"
        exit 0
      fi
    done
    printf 'cargo_home_cache=miss exact=%s\n' "$exact"
    ;;
  save)
    if resolve "$exact" > /dev/null; then
      printf 'cargo_home_cache=present tag=%s\n' "$exact"
      exit 0
    fi
    existing=()
    for path in "${state_paths[@]}"; do
      if [[ -d "$cargo_home/$path" ]]; then existing+=("$path"); fi
    done
    if (( ${#existing[@]} == 0 )); then
      printf 'cargo_home_cache=empty home=%s\n' "$cargo_home"
      exit 0
    fi
    normalize_checkout_times
    "$archive_tar" --format=pax --zstd -cf - -C "$cargo_home" "${existing[@]}" > "$archive"
    du -sk "$archive"
    ( cd "$work_directory" && oras_retry oras push "$CARGO_CACHE_REPOSITORY:$exact,$latest" \
      --artifact-type application/vnd.codex-unleashed.cargo-home.v1 \
      'cargo-home.tar.zst:application/vnd.codex-unleashed.cargo-home.tar+zstd' ) || soft
    printf 'cargo_home_cache=saved tag=%s\n' "$exact"
    ;;
esac
