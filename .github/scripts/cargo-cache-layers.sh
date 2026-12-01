#!/usr/bin/env bash
set -euo pipefail

# Sequences the layered compiled-output cache for one Cargo target directory: a workspace layer (cargo-ws-v1) that holds
# the whole directory and a dependency layer (cargo-deps-v1) that holds only third-party crate outputs. The transfers
# themselves are ghcr-cargo-target-cache.sh; this script only chooses the candidates and records what it restored.
#
#   keys <state> <repository> <upstream-ref> <cache-target> <toolchain> <lockfile> <selection> <source>
#       Derive the four layered tags from the records (see `codex-tooling cargo-cache-keys layered`) and start the
#       state file with them, the repository and the upstream ref.
#   restore <state> <target-directory> [legacy-tag ...]
#       Restore the first accepted candidate, in this order: workspace exact, exact partial, workspace seed, seed
#       partial, each related_seed_tag= in the state (the workspace seed of another build that shares this one's
#       outputs), dependency exact, dependency seed, then each legacy tag verified and partial. Appends restored=,
#       restored_kind= and exact_hit= to the state. restored_kind is exact, exact-partial, seed, seed-partial, related,
#       dependencies, dependency-seed, legacy or none; only the first four restore this build's own workspace layer.
#       Returns 0 on a cold start too; a candidate whose transfer fails is cleared and skipped.
#   save <state> <target-directory> <verified> <workspace-metadata>
#       Publish the target directory. A verified run (true) pushes the workspace layer with its seed alias, then the
#       dependency layer, whose push reuses the parts just uploaded and so transfers nothing new; a verified exact hit
#       uploads nothing. An unverified run pushes only the workspace partial. <workspace-metadata> is the output of
#       `cargo metadata --no-deps --format-version 1`, which separates workspace crates from dependencies.
#
# When CARGO_CACHE_NATIVE_ABI names native-abi.sh and CARGO_CACHE_NATIVE_IDENTITY this runner's identity file, a
# restored directory must carry a compatible .codex-native-abi record or it is discarded. A legacy candidate without a
# record is accepted: only the lint caches lack one, and their legacy keys include the runner image version.
# Requires RUNNER_OS, RUNNER_TEMP, CODEX_SOURCE_CACHE_TOOL and a logged-in oras.

script_directory="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
transport="$script_directory/ghcr-cargo-target-cache.sh"

usage() {
  printf 'usage: %s keys <state> <repository> <upstream-ref> <cache-target> <toolchain> <lockfile> <selection> <source>\n' "$0" >&2
  printf '       %s restore <state> <target-directory> [legacy-tag ...]\n' "$0" >&2
  printf '       %s save <state> <target-directory> <true|false> <workspace-metadata>\n' "$0" >&2
  exit 2
}

run_codex_tooling() {
  # Linux packages a native launcher; other runners package a Bash launcher.
  if [[ "$RUNNER_OS" == Linux ]]; then
    "$CODEX_SOURCE_CACHE_TOOL" "$@"
  else
    bash "$CODEX_SOURCE_CACHE_TOOL" "$@"
  fi
}

read_state() {
  sed -n "s/^$2=//p" "$1" | tail -n 1
}

keys() {
  local state="$1" repository="$2" upstream_ref="$3" cache_target="$4" output
  output="$(run_codex_tooling cargo-cache-keys layered "$cache_target" "$5" "$6" "$7" "$8")"
  if [[ "$output" != *deps_seed_tag=* ]]; then
    printf 'No layered cache tags exist for %s.\n' "$cache_target" >&2
    return 1
  fi
  printf 'repository=%s\nupstream_ref=%s\n%s\n' "$repository" "$upstream_ref" "$output" > "$state"
}

# Exit 0 when the restored directory may reach the build.
accepted() {
  local target_directory="$1" legacy="$2"
  [[ -n "${CARGO_CACHE_NATIVE_ABI:-}" ]] || return 0
  if [[ ! -f "$target_directory/.codex-native-abi" ]]; then
    [[ "$legacy" == true ]]
    return
  fi
  bash "$CARGO_CACHE_NATIVE_ABI" compatible "$target_directory/.codex-native-abi" "$CARGO_CACHE_NATIVE_IDENTITY"
}

restore() {
  local state="$1" target_directory="$2"
  shift 2
  local repository upstream_ref tag seed_tag deps_tag deps_seed_tag
  repository="$(read_state "$state" repository)"
  upstream_ref="$(read_state "$state" upstream_ref)"
  tag="$(read_state "$state" tag)"
  seed_tag="$(read_state "$state" seed_tag)"
  deps_tag="$(read_state "$state" deps_tag)"
  deps_seed_tag="$(read_state "$state" deps_seed_tag)"
  local candidates=("exact pull $tag" "exact-partial pull-partial $tag" "seed pull $seed_tag"
    "seed-partial pull-partial $seed_tag")
  local related_tag legacy_tag
  while IFS= read -r related_tag; do
    candidates+=("related pull $related_tag")
  done < <(sed -n 's/^related_seed_tag=//p' "$state")
  candidates+=("dependencies pull $deps_tag" "dependency-seed pull $deps_seed_tag")
  for legacy_tag in "$@"; do
    candidates+=("legacy pull $legacy_tag" "legacy pull-partial $legacy_tag")
  done
  mkdir -p "$target_directory"
  local entry kind operation candidate result
  for entry in "${candidates[@]}"; do
    read -r kind operation candidate <<< "$entry"
    set +e
    bash "$transport" "$operation" "$repository" "$candidate" "$target_directory" "$upstream_ref"
    result=$?
    set -e
    case "$result" in
      0)
        if accepted "$target_directory" "$([[ $kind == legacy ]] && echo true || echo false)"; then
          printf 'restored=%s %s\nrestored_kind=%s\nexact_hit=%s\n' "$operation" "$candidate" "$kind" \
            "$([[ $kind == exact ]] && echo true || echo false)" | tee -a "$state"
          return 0
        fi
        # Outputs built against an incompatible native ABI must not reach the build.
        printf 'Discarding %s: its native ABI does not match this runner.\n' "$candidate"
        ;;
      3) continue ;;
      *)
        # A failed transfer or extraction costs a rebuild, not the job.
        printf 'Cache %s of %s failed with %s; trying the next candidate.\n' "$operation" "$candidate" "$result"
        ;;
    esac
    rm -rf -- "$target_directory"
    mkdir -p "$target_directory"
  done
  printf 'restored=none\nrestored_kind=none\nexact_hit=false\n' | tee -a "$state"
  printf 'No compatible compiled state exists; this build starts cold.\n'
}

save() {
  local state="$1" target_directory="$2" verified="$3" metadata="$4"
  local repository upstream_ref tag seed_tag
  repository="$(read_state "$state" repository)"
  upstream_ref="$(read_state "$state" upstream_ref)"
  tag="$(read_state "$state" tag)"
  seed_tag="$(read_state "$state" seed_tag)"
  # The workspace layer groups its outputs the same way, so the dependency push finds every dependency part uploaded.
  export CARGO_CACHE_WORKSPACE_METADATA="$metadata"
  if [[ "$verified" != true ]]; then
    bash "$transport" push-partial "$repository" "$tag" "$target_directory" "$upstream_ref" "$seed_tag"
    return
  fi
  if [[ "$(read_state "$state" exact_hit)" == true ]]; then
    printf 'The verified exact state was restored and the build passed; nothing to upload.\n'
    return 0
  fi
  bash "$transport" push "$repository" "$tag" "$target_directory" "$upstream_ref" "$seed_tag"
  CARGO_CACHE_REUSE_TAGS="$tag" bash "$transport" push "$repository" "$(read_state "$state" deps_tag)" \
    "$target_directory" "$upstream_ref" "$(read_state "$state" deps_seed_tag)"
}

: "${RUNNER_OS:?RUNNER_OS must name the runner platform}"
case "${1:-}" in
  keys) [[ $# == 9 ]] || usage; keys "${@:2}" ;;
  restore) [[ $# -ge 3 ]] || usage; restore "${@:2}" ;;
  save)
    [[ $# == 5 ]] || usage
    [[ "$4" == true || "$4" == false ]] || usage
    save "${@:2}"
    ;;
  *) usage ;;
esac
