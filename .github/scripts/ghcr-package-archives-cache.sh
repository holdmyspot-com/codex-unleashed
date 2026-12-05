#!/usr/bin/env bash
set -euo pipefail

# Transfers the four finalized package archives of a target (the codex and codex-app-server packages, each as .tar.gz and
# .tar.zst, with the supplied legal documents inside) through GHCR, so a job whose package inputs are byte for byte those of an
# earlier verified job does not compress and check them again (that takes 2.5 to 5.5 minutes).
#
#   restore <target> <package-root> <metadata-root> <archive-root> <source-commit> <tooling-tree> <upstream-root>
#       Computes the entry's key from the inputs below, writes it to <package-root>/package-archives-cache-key and pulls the
#       entry into <archive-root>. On a hit it also stages the legal documents into the package directories with the tooling
#       launcher named by CODEX_TOOLING, as the finalization would have. Exit status: 0 for a hit, 3 for a miss (nothing was
#       written to <archive-root>), 2 for a usage error. A registry failure is a miss, never a failure of the job.
#   save <target> <package-root> <archive-root>
#       Pushes the archives under the key that restore wrote, unless the entry exists. Call it only after the finalized
#       archives passed the final package verification. A failed push is a warning. Exit status: 0.
#
# The key is the digest of the inputs that finalization reads and nothing else: the target, the commit of the patched upstream
# source (it fixes the upstream legal notices, the archive writer and the zstd selection), the tooling tree that implements the
# finalization, the files of the legal metadata root, and the contents of both package directories as they are before the
# legal documents are staged. It is not keyed on the Cargo state, the voice cache or the run. A job whose binaries differ in a
# byte has another key and finalizes as before.
#
# Environment: RUNNER_OS, RUNNER_ARCH and RUNNER_TEMP, as on a GitHub Actions runner; a logged-in oras;
# CARGO_CACHE_REPOSITORY, or GITHUB_REPOSITORY_OWNER and the cargo-cache-package file beside this script.
usage() {
  printf 'usage: %s restore <target> <package-root> <metadata-root> <archive-root> <source-commit> <tooling-tree> <upstream-root>\n' "$0" >&2
  printf '       %s save <target> <package-root> <archive-root>\n' "$0" >&2
  exit 2
}
operation="${1:-}"
if [[ "$operation" == restore && $# == 8 ]]; then
  target="$2" package_root="$3" metadata_root="$4" archive_root="$5" source_commit="$6" tooling_tree="$7" upstream_root="$8"
elif [[ "$operation" == save && $# == 4 ]]; then
  target="$2" package_root="$3" archive_root="$4"
else
  usage
fi
[[ "$target" =~ ^[a-z0-9_]+(-[a-z0-9_]+)+$ ]] || usage
: "${RUNNER_OS:?}" "${RUNNER_ARCH:?}" "${RUNNER_TEMP:?}"
if [[ -z "${CARGO_CACHE_REPOSITORY:-}" ]]; then
  CARGO_CACHE_REPOSITORY="ghcr.io/$(printf '%s' "${GITHUB_REPOSITORY_OWNER:?Set the GHCR cache repository}" |
    LC_ALL=C tr '[:upper:]' '[:lower:]')/$(cat "$(dirname -- "${BASH_SOURCE[0]}")/cargo-cache-package")"
fi
variants=(codex codex-app-server)
archives=()
for variant in "${variants[@]}"; do
  archives+=("$variant-package-$target.tar.gz" "$variant-package-$target.tar.zst")
done
key_file="$package_root/package-archives-cache-key"
lower() { printf '%s' "$1" | LC_ALL=C tr '[:upper:]' '[:lower:]' | LC_ALL=C tr -c 'a-z0-9_\n.-' '-'; }
work="$(mktemp -d "$RUNNER_TEMP/codex-package-archives-cache.XXXXXX")"
trap 'rm -rf -- "$work"' EXIT
started="$SECONDS"
if command -v sha256sum > /dev/null 2>&1; then
  hasher=(sha256sum)
else
  hasher=(shasum -a 256)
fi

# Runs a registry command, repeating it while its stderr reports a rate limit, a server error or a broken connection,
# for at most five attempts. This is the function of ghcr-cargo-home-cache.sh, which workflows copy without its neighbours.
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

# Prints "<digest>  <path>" for each file under a directory and "link <target>  <path>" for each symbolic link, sorted by path.
tree_manifest() {
  (
    cd "$1"
    find . -type f -exec "${hasher[@]}" {} +
    find . -type l -exec sh -c 'for link; do printf "link %s  %s\n" "$(readlink "$link")" "$link"; done' sh {} +
  ) | LC_ALL=C sort -k 2
}

# Prints the key's tag. The package directories are read before the legal documents are staged into them.
entry_tag() {
  local digest variant
  digest="$({
    printf 'target=%s\nsource=%s\ntooling=%s\n' "$target" "$source_commit" "$tooling_tree"
    printf 'metadata\n'
    tree_manifest "$metadata_root"
    for variant in "${variants[@]}"; do
      printf 'package %s\n' "$variant"
      tree_manifest "$package_root/$variant-package-$target"
    done
  } | "${hasher[@]}" | cut -d ' ' -f 1)"
  printf 'package-archives-v1-%s-%s-%s-%s' "$(lower "$RUNNER_OS")" "$(lower "$RUNNER_ARCH")" "$target" "$digest"
}

case "$operation" in
  restore)
    for variant in "${variants[@]}"; do
      [[ -f "$package_root/$variant-package-$target/codex-package.json" ]] || {
        printf 'package_archives_cache=miss reason=no-package-directory variant=%s\n' "$variant"
        exit 3
      }
    done
    tag="$(entry_tag)"
    printf '%s\n' "$tag" > "$key_file"
    digest="$(oras_retry oras resolve "$CARGO_CACHE_REPOSITORY:$tag" 2> /dev/null)" || digest=""
    if [[ -z "$digest" ]]; then
      printf 'package_archives_cache=miss tag=%s\n' "$tag"
      exit 3
    fi
    mkdir "$work/pulled"
    if ! ( cd "$work/pulled" && oras_retry oras pull "$CARGO_CACHE_REPOSITORY@$digest" --output . ); then
      printf 'package_archives_cache=miss tag=%s reason=pull-failed\n' "$tag"
      exit 3
    fi
    mkdir "$work/archives"
    # The same host-name rule applies to -C with a "D:\" path, so enter the directory with cd instead.
    if ! ( cd "$work/archives" && tar -xf - ) < "$work/pulled/package-archives.tar"; then
      printf 'package_archives_cache=miss tag=%s reason=extract-failed\n' "$tag"
      exit 3
    fi
    for archive in "${archives[@]}"; do
      [[ -s "$work/archives/$archive" ]] || {
        printf 'package_archives_cache=miss tag=%s reason=missing-%s\n' "$tag" "$archive"
        exit 3
      }
    done
    # Finalization stages the legal documents into the package directories; later steps record those directories.
    for variant in "${variants[@]}"; do
      if ! bash "${CODEX_TOOLING:?Set CODEX_TOOLING to the tooling launcher}" package-license stage \
        --metadata-root "$metadata_root" --upstream-root "$upstream_root" --package-dir "$package_root/$variant-package-$target"; then
        printf 'package_archives_cache=miss tag=%s reason=staging-failed\n' "$tag"
        exit 3
      fi
    done
    mkdir -p "$archive_root"
    for archive in "${archives[@]}"; do
      mv -f -- "$work/archives/$archive" "$archive_root/$archive"
    done
    printf 'package_archives_cache=hit tag=%s digest=%s seconds=%s\n' "$tag" "$digest" "$((SECONDS - started))"
    ;;
  save)
    if [[ ! -s "$key_file" ]]; then
      printf '::warning::The package archives were not cached: restore recorded no key.\n'
      exit 0
    fi
    tag="$(cat "$key_file")"
    for archive in "${archives[@]}"; do
      if [[ ! -s "$archive_root/$archive" ]]; then
        printf '::warning::The package archives were not cached: %s is missing.\n' "$archive"
        exit 0
      fi
    done
    if oras_retry oras resolve "$CARGO_CACHE_REPOSITORY:$tag" > /dev/null 2>&1; then
      printf 'package_archives_cache=present tag=%s\n' "$tag"
      exit 0
    fi
    # The archives are already compressed, so they are stored in a plain tar. GNU tar reads "D:" in a -f path as a host name,
    # so the file is only ever opened by the shell (as in the other cache scripts).
    ( cd "$archive_root" && tar -cf - "${archives[@]}" > "$work/package-archives.tar" )
    du -sk "$work/package-archives.tar"
    if ( cd "$work" && oras_retry oras push "$CARGO_CACHE_REPOSITORY:$tag" \
      --artifact-type application/vnd.codex-unleashed.package-archives.v1 \
      'package-archives.tar:application/vnd.codex-unleashed.package-archives.tar' ); then
      printf 'package_archives_cache=saved tag=%s seconds=%s\n' "$tag" "$((SECONDS - started))"
    else
      printf '::warning::Saving the package archives failed; the next job finalizes them again.\n'
    fi
    ;;
esac
