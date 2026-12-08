#!/usr/bin/env bash
set -euo pipefail

# Restores and saves compiled Cargo dependencies for the lint workflows through the private GHCR compiled-cache
# transport that the release builds use: cargo-cache-layers.sh over ghcr-cargo-target-cache.sh, and the bundled
# codex-tooling helper, which derives the tags. This script only sequences those tools for a lint job.
#
#   preserve <restart-directory> <workflow-path> [input-file ...]
#       Run before the upstream checkout cleans the workspace. Copies the transport, the layer sequencing, native-abi.sh,
#       the helper sources, the cache package name and fit-build-resources.sh, which the job runs from there before
#       Cargo, out of the restart checkout. The workflow and input-file arguments are accepted for existing callers;
#       they no longer shape the tags, so editing a workflow or script keeps the cache.
#   restore <evidence-directory> <cache-name> <target-directory> <command>
#       Run after the toolchain and build environment are final and before Cargo. Builds the helper once and derives
#       the layered tags: the toolchain record (compiler, Cargo, runner platform and build environment), the lockfile
#       record (the files named by LINT_CACHE_INPUT_FILES; default: codex-rs/Cargo.lock and
#       codex-rs/rust-toolchain.toml), the command text and the source (upstream commit and applied patches). Restores
#       the closest state in the order cargo-cache-layers.sh documents, then the compatible tag of the previous format.
#       A state whose native ABI does not match this runner is discarded. The cache name is the Cargo target name that
#       the tags embed, at most 32 characters of [A-Za-z0-9_-].
#   save <evidence-directory> <cache-name> <target-directory>
#       Run after Cargo. Publishes the target directory: both layers when LINT_OUTCOME is success, otherwise a
#       workspace partial. A verified exact hit that a successful run leaves unchanged is not uploaded. The workspace
#       whose crates the dependency layer leaves out is the one beside the first Cargo.lock in LINT_CACHE_INPUT_FILES;
#       without one, every crate counts as a dependency.
#
# Cargo runs in full after every restore, so its own fingerprints decide what is rebuilt and the lint output is the same
# with and without the cache. A restore or save failure never fails the lint: restore leaves an empty target directory
# and the job runs cold; either one reports a workflow warning. Evidence goes to <evidence-directory>.
# Requires RUNNER_TEMP and RUNNER_OS; restore and save need GHCR_TOKEN, GITHUB_ACTOR, GITHUB_REPOSITORY_OWNER, oras,
# Maven and a JDK.

digest() {
  if command -v sha256sum > /dev/null 2>&1; then
    sha256sum "$@"
  else
    shasum -a 256 "$@"
  fi
}

run_codex_tooling() {
  # Linux packages a native launcher; other runners package a Bash launcher.
  if [[ "$RUNNER_OS" == Linux ]]; then
    "$CODEX_SOURCE_CACHE_TOOL" "$@"
  else
    bash "$CODEX_SOURCE_CACHE_TOOL" "$@"
  fi
}

usage() {
  printf 'usage: %s preserve <restart-directory> <workflow-path> [input-file ...]\n' "$0" >&2
  printf '       %s restore <evidence-directory> <cache-name> <target-directory> <command>\n' "$0" >&2
  printf '       %s save <evidence-directory> <cache-name> <target-directory>\n' "$0" >&2
  exit 2
}

: "${RUNNER_TEMP:?RUNNER_TEMP must name owned cache-transfer storage}"
cache_root="$RUNNER_TEMP/lint-cache"
helper_tool="$cache_root/build/runtime/bin/codex-tooling"
export TMPDIR="$cache_root/tmp"

preserve() {
  local restart="$1"
  mkdir -p "$cache_root" "$TMPDIR"
  cp "$restart/.github/scripts/ghcr-cargo-target-cache.sh" "$restart/.github/scripts/lint-compiled-cache.sh" \
    "$restart/.github/scripts/maven-retry.sh" "$restart/.github/scripts/fit-build-resources.sh" \
    "$restart/.github/scripts/add-windows-page-file.ps1" "$restart/.github/scripts/cargo-cache-layers.sh" \
    "$restart/.github/scripts/native-abi.sh" "$restart/.github/cargo-cache-package" "$cache_root/"
  cp -R "$restart/tooling/cli" "$cache_root/source-cache-helper"
}

build_helper() {
  [[ -e "$helper_tool" ]] && return 0
  bash "$cache_root/maven-retry.sh" "$cache_root/maven" -f "$cache_root/source-cache-helper/pom.xml" -Pruntime -DskipTests \
    "-Dtooling.build.directory=$cache_root/build" \
    "-Djava.io.tmpdir=$TMPDIR" package > "$cache_root/helper-build.log" 2>&1 || {
    tail -n 60 "$cache_root/helper-build.log" >&2
    return 1
  }
}

lint_environment() {
  env | LC_ALL=C sort | grep -E '^(RUSTC|RUSTC_WRAPPER|RUSTFLAGS|RUSTDOCFLAGS|RUSTY_V8_[A-Z_]+|CARGO_INCREMENTAL|CARGO_BUILD_TARGET|CARGO_BUILD_RUSTFLAGS|CARGO_ENCODED_RUSTFLAGS|CARGO_PROFILE_[A-Z_]+|CARGO_TARGET_[A-Z0-9_]+_LINKER|CC(_[A-Za-z0-9_]+)?|CXX(_[A-Za-z0-9_]+)?|AR(_[A-Za-z0-9_]+)?|TARGET_CC|TARGET_CXX|CFLAGS(_[A-Za-z0-9_]+)?|CXXFLAGS(_[A-Za-z0-9_]+)?|CMAKE_[A-Z_]+|([A-Z0-9_]+_)?OPENSSL_[A-Z_]+|AWS_LC_SYS_NO_JITTER_ENTROPY[A-Za-z0-9_]*|LIBSQLITE3_FLAGS|MACOSX_DEPLOYMENT_TARGET|PKG_CONFIG_[A-Za-z0-9_]+)=' || true
}

# Starts the state file with the layered tags, then adds the previous format's compatible tag as legacy_tag= and the
# workspace manifest as manifest=.
derive_state() {
  local evidence="$1" cache_name="$2" command="$3" state="$4"
  local input_files owner
  read -r -a input_files <<< "${LINT_CACHE_INPUT_FILES:-codex-rs/Cargo.lock codex-rs/rust-toolchain.toml}"
  # The native ABI check on restore replaces the image version that the previous format keyed.
  {
    rustc -vV
    cargo --version
    printf '%s\n' "$RUNNER_OS" "${RUNNER_ARCH:-}" "${ImageOS:-}"
    lint_environment
  } > "$evidence/lint-cache-toolchain-$cache_name.txt"
  digest "${input_files[@]}" > "$evidence/lint-cache-lockfile-$cache_name.txt"
  printf 'command=%s\n' "$command" > "$evidence/lint-cache-selection-$cache_name.txt"
  cat "$evidence/upstream-commit" "$evidence/applied-patches.txt" > "$evidence/lint-cache-source-$cache_name.txt"
  owner="$(printf '%s' "$GITHUB_REPOSITORY_OWNER" | LC_ALL=C tr '[:upper:]' '[:lower:]')"
  bash "$cache_root/cargo-cache-layers.sh" keys "$state" "ghcr.io/$owner/$(cat "$cache_root/cargo-cache-package")" \
    "$(cat "$evidence/upstream-ref")" "$cache_name" "$evidence/lint-cache-toolchain-$cache_name.txt" \
    "$evidence/lint-cache-lockfile-$cache_name.txt" "$evidence/lint-cache-selection-$cache_name.txt" \
    "$evidence/lint-cache-source-$cache_name.txt"
  # One transition reads the compatible tag of the previous format, whose compiler record this reproduces.
  local compiler="$evidence/lint-cache-compiler-inputs.txt"
  {
    rustc -vV
    cargo --version
    printf 'cache=%s\ncommand=%s\n' "$cache_name" "$command"
    printf '%s\n' "$RUNNER_OS" "${RUNNER_ARCH:-}" "${ImageOS:-}" "${ImageVersion:-}"
    lint_environment
    digest "${input_files[@]}"
  } > "$compiler"
  run_codex_tooling cargo-cache-keys "$cache_name" "$evidence/upstream-commit" "$compiler" "$compiler" "$compiler" \
    "$evidence/applied-patches.txt" | sed -n 's/^seed_tag=/legacy_tag=/p' >> "$state"
  local file manifest=
  for file in "${input_files[@]}"; do
    if [[ "$file" == Cargo.lock || "$file" == */Cargo.lock ]]; then
      manifest="$(dirname "$file")/Cargo.toml"
      break
    fi
  done
  printf 'manifest=%s\n' "$manifest" >> "$state"
}

read_state() {
  local state="$1" key="$2"
  sed -n "s/^$key=//p" "$state" | tail -n 1
}

restore_state() {
  local evidence="$1" cache_name="$2" target_dir="$3" command="$4"
  local state="$cache_root/$cache_name.state"
  mkdir -p "$evidence" "$target_dir"
  build_helper
  export CODEX_SOURCE_CACHE_TOOL="$helper_tool" CARGO_CACHE_PARTS=1
  printf '%s' "$GHCR_TOKEN" | oras login ghcr.io --username "$GITHUB_ACTOR" --password-stdin
  derive_state "$evidence" "$cache_name" "$command" "$state"
  cp "$state" "$evidence/lint-cache-keys-$cache_name.txt"
  export CARGO_CACHE_NATIVE_ABI="$cache_root/native-abi.sh"
  export CARGO_CACHE_NATIVE_IDENTITY="$cache_root/native-abi.txt"
  bash "$CARGO_CACHE_NATIVE_ABI" identity > "$CARGO_CACHE_NATIVE_IDENTITY"
  local legacy_tags=() legacy_tag
  legacy_tag="$(read_state "$state" legacy_tag)"
  [[ -z "$legacy_tag" ]] || legacy_tags=("$legacy_tag")
  bash "$cache_root/cargo-cache-layers.sh" restore "$state" "$target_dir" ${legacy_tags[@]+"${legacy_tags[@]}"} 2>&1 \
    | tee -a "$evidence/lint-cache-restore-$cache_name.log"
  return "${PIPESTATUS[0]}"
}

save_state() {
  local evidence="$1" cache_name="$2" target_dir="$3"
  local state="$cache_root/$cache_name.state"
  if [[ ! -f "$state" ]]; then
    printf 'No restore state for %s; nothing to save.\n' "$cache_name"
    return 0
  fi
  local verified=false manifest metadata="$evidence/lint-cache-workspace-$cache_name.json"
  [[ "${LINT_OUTCOME:-failure}" == success ]] && verified=true
  manifest="$(read_state "$state" manifest)"
  if [[ -n "$manifest" ]]; then
    cargo metadata --no-deps --format-version 1 --manifest-path "$manifest" > "$metadata"
  else
    printf '{"packages":[]}\n' > "$metadata"
  fi
  cp "$cache_root/native-abi.txt" "$target_dir/.codex-native-abi"
  export CODEX_SOURCE_CACHE_TOOL="$helper_tool" CARGO_CACHE_PARTS=1 CARGO_CACHE_STAGE=final
  bash "$cache_root/cargo-cache-layers.sh" save "$state" "$target_dir" "$verified" "$metadata" 2>&1 \
    | tee "$evidence/lint-cache-save-$cache_name.log"
  return "${PIPESTATUS[0]}"
}

case "${1:-}" in
  preserve)
    [[ $# -ge 3 ]] || usage
    shift
    preserve "$@"
    ;;
  restore)
    [[ $# == 5 ]] || usage
    # The unreadable-state case is a cache fault, not a lint fault: run cold with an empty target directory.
    status=0
    bash "$0" _restore "${@:2}" || status=$?
    if [[ "$status" != 0 ]]; then
      printf '::warning::The compiled-cache restore for %s failed with status %s (the cause is in this step'"'"'s log above); this lint runs without it.\n' \
        "$3" "$status"
      rm -rf -- "$4"
      mkdir -p "$4"
      rm -f -- "$cache_root/$3.state"
    fi
    ;;
  save)
    [[ $# == 4 ]] || usage
    status=0
    bash "$0" _save "${@:2}" || status=$?
    if [[ "$status" != 0 ]]; then
      printf '::warning::The compiled-cache save for %s failed with status %s (the cause is in this step'"'"'s log above); the lint result is unaffected.\n' \
        "$3" "$status"
    fi
    ;;
  _restore) restore_state "${@:2}" ;;
  _save) save_state "${@:2}" ;;
  *) usage ;;
esac
