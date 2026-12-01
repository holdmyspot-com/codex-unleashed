#!/usr/bin/env bash
set -euo pipefail

# Transfer compiled Cargo outputs under an exact cargo-v3 tag. Push accepts an
# optional cargo-seed-v2 tag for the same target, attaching it to the same manifest;
# pull accepts either tag family. Callers must run Cargo and verification after
# every restore. Partial operations append -partial to both references and never
# update their successful counterparts. A protected-release alias accompanies
# every upload. Pull returns 3 for a miss and invalid arguments return 2; other
# failures retain the tool status. RUNNER_TEMP owns transient archive storage.
# CARGO_CACHE_PARTS=1 selects build-step groups under -parts-v2 tags, reading
# earlier -parts-v1 groups or legacy archives on a miss. CARGO_CACHE_STAGE names
# the step owning new outputs; an unset stage defaults to bootstrap. It requires
# CODEX_SOURCE_CACHE_TOOL to name the bundled codex-tooling launcher. Each
# compilation unit is its own group; unchanged groups require no archive uploads,
# and a pull skips the groups an indexed target directory already holds. Parts
# move CARGO_CACHE_CONCURRENCY blobs at once (default 16), in batches that fit in
# half the free disk, each batch's archives deleted before the next; a transfer
# fails with an ::error:: annotation before moving a blob the free disk cannot
# hold. Each transfer logs a cache_transfer line with its blob count, total
# bytes, transferred bytes, skipped blobs and seconds.
# The layered families, cargo-ws-v1 (the whole output directory) and cargo-deps-v1
# (third-party crate outputs only), are always transferred as parts under the
# tag itself, with no legacy fallback; their seed alias must be of the same
# family and target. A cargo-deps-v1 push needs CARGO_CACHE_WORKSPACE_METADATA.
# CARGO_CACHE_REUSE_TAGS lists further tags, space-separated, whose unchanged
# parts a push reuses.
run_codex_tooling() {
  # Linux packages a native launcher; other runners package a Bash launcher.
  if [[ "$RUNNER_OS" == Linux ]]; then
    "$CODEX_SOURCE_CACHE_TOOL" "$@"
  else
    bash "$CODEX_SOURCE_CACHE_TOOL" "$@"
  fi
}
if [[ $# != 5 && $# != 6 ]]; then
  printf 'usage: %s <pull|push|pull-partial|push-partial> <repository> <tag> <target-directory> <upstream-tag> [compatible-seed-tag]\n' "$0" >&2
  exit 2
fi
operation="$1"
repository="$2"
tag="$3"
target_directory="$4"
upstream_tag="$5"
seed_tag="${6:-}"
layered_family=
if [[ "$tag" =~ ^(cargo-ws-v1|cargo-deps-v1)-([A-Za-z0-9_-]+)-([0-9a-f]{64})$ ]]; then
  layered_family="${BASH_REMATCH[1]}"
  cache_target="${BASH_REMATCH[2]}"
elif [[ "$tag" =~ ^cargo-v3-([A-Za-z0-9_-]+)-([0-9a-f]{64})$ ]]; then
  cache_target="${BASH_REMATCH[1]}"
elif [[ "$tag" =~ ^cargo-seed-v2-([A-Za-z0-9_-]+)-([0-9a-f]{64})$ ]]; then
  cache_target="${BASH_REMATCH[1]}"
  case "$operation" in
    pull|pull-partial) ;;
    *) printf 'Compatible seed tags are pull references; push requires an exact cargo-v3 tag.\n' >&2; exit 2 ;;
  esac
else
  printf 'Cargo cache tag must contain a supported family, target and 64-character digest: %s\n' "$tag" >&2
  exit 2
fi
if [[ $# == 6 ]]; then
  case "$operation" in
    push|push-partial) ;;
    *) printf 'A compatible seed alias is accepted only when pushing outputs.\n' >&2; exit 2 ;;
  esac
  if [[ -n "$layered_family" ]]; then
    if [[ ! "$seed_tag" =~ ^$layered_family-$cache_target-([0-9a-f]{64})$ ]]; then
      printf 'Seed alias must be a %s tag for target %s: %s\n' "$layered_family" "$cache_target" "$seed_tag" >&2
      exit 2
    fi
  elif [[ ! "$seed_tag" =~ ^cargo-seed-v2-$cache_target-([0-9a-f]{64})$ ]]; then
    printf 'Compatible seed alias must name target %s and a 64-character digest: %s\n' "$cache_target" "$seed_tag" >&2
    exit 2
  fi
fi

parts=
if [[ -n "$layered_family" ]]; then
  : "${CODEX_SOURCE_CACHE_TOOL:?Set the bundled codex-tooling launcher}"
  parts=layered
elif [[ "${CARGO_CACHE_PARTS:-}" == 1 ]]; then
  : "${CODEX_SOURCE_CACHE_TOOL:?Set the bundled codex-tooling launcher}"
  parts=v2
  tag="$tag-parts-v2"
  if [[ -n "$seed_tag" ]]; then
    seed_tag="$seed_tag-parts-v2"
  fi
fi

cache_state=verified
case "$operation" in
  pull|push) ;;
  pull-partial|push-partial)
    operation="${operation%-partial}"
    cache_state=partial
    tag="$tag-partial"
    if [[ -n "$seed_tag" ]]; then
      seed_tag="$seed_tag-partial"
    fi
    ;;
  *) printf 'Unsupported Cargo cache operation: %s\n' "$operation" >&2; exit 2 ;;
esac
case "$OSTYPE" in
  msys*|cygwin*) target_directory="$(cygpath -u -- "$target_directory")" ;;
esac
archive_tar=tar
if command -v gtar >/dev/null 2>&1; then
  archive_tar=gtar
fi
: "${RUNNER_TEMP:?RUNNER_TEMP must name owned cache-transfer storage}"
mkdir -p "$target_directory"
target_directory="$(cd -- "$target_directory" && pwd)"
archive_directory="$(mktemp -d "$RUNNER_TEMP/codex-ghcr-cache.XXXXXX")"
trap 'rm -rf -- "$archive_directory"' EXIT
reference="$repository:$tag"
archive="$archive_directory/cargo-target.tar.zst"
transfer_started=$SECONDS
printf 'Cache operation=%s state=%s reference=%s\n' "$operation" "$cache_state" "$reference"
df -Pk "$target_directory" "$archive_directory"

case "$operation" in
  pull)
    if [[ -n "$parts" ]]; then
      candidates=("$reference")
      if [[ "$parts" == v2 ]]; then
        candidates+=("$repository:${tag/-parts-v2/-parts-v1}" "$repository:${tag/-parts-v2/}")
      fi
      for candidate in "${candidates[@]}"; do
        set +e
        run_codex_tooling cargo-cache-parts pull "$repository" "$candidate" "$candidate" "$target_directory" "$archive_directory"
        result=$?
        set -e
        case "$result" in
          0) printf 'cache_transfer_seconds=%s\n' "$((SECONDS-transfer_started))"; exit 0 ;;
          3) ;;
          *) exit "$result" ;;
        esac
      done
      printf 'cache_result=miss\n'
      exit 3
    fi
    set +e
    digest="$(oras resolve "$reference" 2> "$archive_directory/resolve.stderr")"
    result=$?
    set -e
    if [[ "$result" != 0 ]]; then
      cat "$archive_directory/resolve.stderr" >&2
      if grep -Eq 'not found|MANIFEST_UNKNOWN|NAME_UNKNOWN|404 Not Found' "$archive_directory/resolve.stderr"; then
        printf 'cache_result=miss\n'
        exit 3
      fi
      exit "$result"
    fi
    # GHCR occasionally resets a blob stream mid-download (HTTP/2 PROTOCOL_ERROR, run 45930574103).
    for attempt in 1 2 3; do
      if oras pull "$repository@$digest" --output "$archive_directory"; then break; fi
      rm -f "$archive"
      if [[ "$attempt" == 3 ]]; then exit 1; fi
      printf 'Pull attempt %s failed; retrying.\n' "$attempt" >&2
      sleep $((attempt * 10))
    done
    du -sk "$archive"
    "$archive_tar" --zstd -xf - -C "$target_directory" < "$archive"
    printf 'cache_result=hit digest=%s\n' "$digest"
    ;;
  push)
    du -sk "$target_directory"
    if [[ -z "$parts" ]]; then
      "$archive_tar" --format=pax --zstd -cf - -C "$target_directory" . > "$archive"
      du -sk "$archive"
    fi
    (
      cd "$archive_directory"
      # Keep the release association used by the existing retention policy.
      cache_identity="$(printf '%s' "$tag" | sha256sum | cut -d ' ' -f 1)"
      publication_reference="$repository:cargo-release-$cache_identity-$upstream_tag,$tag"
      if [[ -n "$seed_tag" ]]; then
        publication_reference="$publication_reference,$seed_tag"
      fi
      # GHCR accepted a push but immediately returned not found for its tag.
      # Publish every alias from the local manifest without resolving that tag.
      if [[ -n "$parts" ]]; then
        options=(--reuse-reference "$repository:${seed_tag:-$tag}")
        read -r -a reuse_tags <<< "${CARGO_CACHE_REUSE_TAGS:-}"
        for reuse_tag in ${reuse_tags[@]+"${reuse_tags[@]}"}; do
          options+=(--reuse-reference "$repository:$reuse_tag")
        done
        if [[ "$layered_family" == cargo-deps-v1 ]]; then
          options+=(--layer dependencies)
        fi
        run_codex_tooling cargo-cache-parts push "$repository" "$publication_reference" "$reference" "$target_directory" "$archive_directory" "${options[@]}"
      else
        oras push "$publication_reference" \
          --artifact-type application/vnd.codex-unleashed.cargo-target.v1 \
          'cargo-target.tar.zst:application/vnd.codex-unleashed.cargo-target.tar+zstd'
      fi
    )
    printf 'cache_result=saved\n'
    ;;
esac
df -Pk "$target_directory" "$archive_directory"
printf 'cache_transfer_seconds=%s\n' "$((SECONDS-transfer_started))"
