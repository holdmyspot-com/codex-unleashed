#!/usr/bin/env bash
# Runs the voice build with BuildBuddy's remote cache, so Bazel reuses the results of earlier builds whose inputs match.
# Bazel fails a build whose remote cache it cannot use, such as during an outage or with a revoked key, so a build that
# fails with the cache runs once more without it.
#
# Usage: BUILDBUDDY_API_KEY=<key> build-voice-with-remote-cache.sh <source-root> <instance-name> <result-dir> <command>...
# An empty key runs the command without the cache. The command must create <result-dir>. A failed attempt's result
# directory is kept beside it, with the suffix -with-remote-cache.
set -euo pipefail

if (( $# < 4 )); then
  echo "usage: $0 <source-root> <instance-name> <result-dir> <command>..." >&2
  exit 2
fi
source_root="$1"
instance="$2"
result_dir="$3"
shift 3
key="${BUILDBUDDY_API_KEY:-}"
unset BUILDBUDDY_API_KEY
if [[ -z "$key" ]]; then
  exec "$@"
fi

# The key goes into a bazelrc that upstream's .bazelrc imports and its .gitignore excludes, not onto a command line.
bazelrc="$source_root/user.bazelrc"
if [[ -e "$bazelrc" ]]; then
  echo "error: refusing to overwrite $bazelrc" >&2
  exit 1
fi
trap 'rm -f -- "$bazelrc"' EXIT
(
  umask 077
  printf '%s\n' \
    'common --remote_cache=grpcs://remote.buildbuddy.io' \
    "common --remote_instance_name=$instance" \
    "common --remote_header=x-buildbuddy-api-key=$key" \
    > "$bazelrc"
)
if "$@"; then
  exit 0
fi

echo '::warning::The voice build failed with the remote cache. Building it again without the cache.'
rm -f -- "$bazelrc"
if [[ -e "$result_dir" ]]; then
  mv -- "$result_dir" "$result_dir-with-remote-cache"
fi
"$@"
