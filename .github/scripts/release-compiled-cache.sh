#!/usr/bin/env bash
set -euo pipefail

# Restores and saves the compiled Cargo state of a release job that builds with upstream's own build actions, which
# run one `cargo build --release` for the job's binaries and cannot be wrapped by a step of ours. The job restores
# before that action and saves after it, as an incremental build: it starts from the closest compiled state of an
# earlier release and saves its result labeled incremental (see cargo-cache-layers.sh for the labels). The state is
# bound to the upstream release by the release alias that cache-retention.yml prunes by, so it expires after three
# stable releases like every other compiled-state cache.
#
# The cache line is the job's own: a package job and the cross-compiling job compile a different binary set, in one
# Cargo invocation, with the environment and the Cargo home that upstream's actions set, so their outputs do not match
# the per-binary builds of baseline-release-builds.yml and share no entry with them.
#
#   restore <line> <binary>...
#       Derive the keys of line <line> (pkg or cross, appended to the target in the cache name) for the job's
#       binaries, restore the closest compiled state, stamp this runner's native ABI on it and prepare the source
#       freshness the way the baseline release build does. A failure of any of this clears the target directory and
#       lets the build start cold; it never fails the job.
#   save <verified>
#       Publish the target directory after the build: true after a build that passed, false to keep the state of one
#       that failed for the next attempt. A source or dependency change since the restore, or any failure, skips the
#       save with a warning; it never fails the job.
#
# Environment: RUNNER_OS, RUNNER_ARCH, RUNNER_TEMP, GITHUB_WORKSPACE (the patched upstream checkout), TARGET, CARGO_TARGET_DIR,
# CODEX_SOURCE_CACHE_TOOL (the codex-tooling launcher), UPSTREAM_TAG and UPSTREAM_COMMIT (the release being built),
# PATCHES (its patch queue, space-separated), BUILD_IDENTITY (its package version and build number), and
# CARGO_CACHE_SCRIPTS, a directory outside the checkout that holds cargo-cache-layers.sh, ghcr-cargo-target-cache.sh,
# native-abi.sh and cargo-cache-package. CARGO_CACHE_REPOSITORY, when set, replaces the registry repository that
# GITHUB_REPOSITORY_OWNER and cargo-cache-package name. A logged-in oras is required.
# Exit status: 0, including for a cache that could not be used; 2 for invalid arguments.

usage() {
  printf 'usage: %s restore <pkg|cross> <binary>...\n' "$0" >&2
  printf '       %s save <true|false>\n' "$0" >&2
  exit 2
}

: "${RUNNER_OS:?}" "${RUNNER_TEMP:?}" "${GITHUB_WORKSPACE:?}" "${TARGET:?}" "${CARGO_TARGET_DIR:?}"
: "${CODEX_SOURCE_CACHE_TOOL:?}" "${UPSTREAM_TAG:?}" "${UPSTREAM_COMMIT:?}" "${CARGO_CACHE_SCRIPTS:?}"
evidence="$RUNNER_TEMP/release-cache-evidence"
state="$evidence/cache-state.txt"
layers="$CARGO_CACHE_SCRIPTS/cargo-cache-layers.sh"
native_abi="$CARGO_CACHE_SCRIPTS/native-abi.sh"

run_codex_tooling() {
  # Linux packages a native launcher; other runners package a Bash launcher.
  if [[ "$RUNNER_OS" == Linux ]]; then
    "$CODEX_SOURCE_CACHE_TOOL" "$@"
  else
    bash "$CODEX_SOURCE_CACHE_TOOL" "$@"
  fi
}

# The environment that shapes the compiled outputs, as baseline-release-builds.yml keys it.
release_environment() {
  env | LC_ALL=C sort | grep -E '^(RUSTC|RUSTC_WRAPPER|RUSTFLAGS|RUSTDOCFLAGS|RUSTY_V8_[A-Z_]+|CARGO_INCREMENTAL|CARGO_BUILD_TARGET|CARGO_BUILD_RUSTFLAGS|CARGO_ENCODED_RUSTFLAGS|CARGO_PROFILE_RELEASE_[A-Z_]+|CARGO_TARGET_[A-Z0-9_]+_LINKER|CC(_[A-Za-z0-9_]+)?|CXX(_[A-Za-z0-9_]+)?|AR(_[A-Za-z0-9_]+)?|TARGET_CC|TARGET_CXX|CFLAGS(_[A-Za-z0-9_]+)?|CXXFLAGS(_[A-Za-z0-9_]+)?|CMAKE_[A-Z_]+|([A-Z0-9_]+_)?OPENSSL_[A-Z_]+|AWS_LC_SYS_NO_JITTER_ENTROPY[A-Za-z0-9_]*|LIBSQLITE3_FLAGS|MACOSX_DEPLOYMENT_TARGET|PKG_CONFIG_[A-Za-z0-9_]+)=' || true
}

# The compiler and Cargo that a build in codex-rs uses.
toolchain_identity() {
  (cd "$GITHUB_WORKSPACE/codex-rs" && rustc -vV && cargo --version)
}

# Appends a line to the job summary when there is one.
summarize() {
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '%s\n' "$1" >> "$GITHUB_STEP_SUMMARY"
  fi
}

# Empties the target directory, so that a build after a failed restore starts from nothing.
clear_target_directory() {
  if [[ -n "$CARGO_TARGET_DIR" && "$CARGO_TARGET_DIR" != / && "$CARGO_TARGET_DIR" != "${HOME:-/}" ]]; then
    rm -rf -- "$CARGO_TARGET_DIR"
    mkdir -p "$CARGO_TARGET_DIR"
  fi
}

# Writes the download guard, a curl for the later steps' PATH that leaves a file of the V8 download directory untouched when
# a download reproduces its bytes. Upstream's build action downloads the verified V8 binding again after this restore, and
# a rewritten file has a new modification time, which makes Cargo rerun the V8 build script and rebuild V8 and the crates
# that use it even on an exact hit (warm runs 47455689577: three crates recompiled). The restore had set that file's time
# from its content record; the guard keeps it.
#
# Arguments:
#   guard_directory: Directory that receives the curl.
write_download_guard() {
  local guard_directory="$1" real
  real="$(command -v curl)" || return 0
  cat > "$guard_directory/curl" <<GUARD
#!/usr/bin/env bash
real='$real'
arguments=("\$@")
output_index=-1
for index in "\${!arguments[@]}"; do
  if [[ "\${arguments[index]}" == -o || "\${arguments[index]}" == --output ]]; then
    output_index=\$((index + 1))
  fi
done
if ((output_index > 0)) && [[ -f "\${arguments[output_index]}" ]] &&
  [[ "\$(basename "\$(dirname "\${arguments[output_index]}")")" == rusty_v8 ]]; then
  target="\${arguments[output_index]}"
  download="\$(mktemp)"
  arguments[output_index]="\$download"
  status=0
  "\$real" "\${arguments[@]}" || status=\$?
  if ((status == 0)) && ! cmp -s "\$download" "\$target"; then
    cp -- "\$download" "\$target" || status=\$?
  fi
  rm -f -- "\$download"
  exit "\$status"
fi
exec "\$real" "\$@"
GUARD
  chmod +x "$guard_directory/curl"
}

# Writes the pre-strip guard: a strip and an objcopy for the later steps' PATH that copy an executable of the target
# directory aside before the first command that touches it. Upstream's packaging step strips the executables in place, and
# the compiled state is saved after it, so a restored executable would be stripped: Cargo finds it fresh and does not
# relink it, the packaging step then finds no symbols in codex-code-mode-host, and the symbol files of the others come out
# empty. The save puts the copies back (see restore_prestrip_executables).
#
# Arguments:
#   guard_directory: Directory that receives the commands.
write_prestrip_guard() {
  local guard_directory="$1" tool real target_directory
  target_directory="$(cd "$CARGO_TARGET_DIR" && pwd -P)"
  for tool in strip objcopy; do
    real="$(command -v "$tool")" || continue
    cat > "$guard_directory/$tool" <<GUARD
#!/usr/bin/env bash
real='$real'
target_directory='$target_directory'
store='$RUNNER_TEMP/prestrip'
for argument in "\$@"; do
  if [[ -f "\$argument" && ! -L "\$argument" ]]; then
    absolute="\$(cd "\$(dirname "\$argument")" && pwd -P)/\$(basename "\$argument")"
    if [[ "\$absolute" == "\$target_directory"/* ]]; then
      relative="\${absolute#"\$target_directory"/}"
      if [[ ! -e "\$store/\$relative" ]]; then
        mkdir -p "\$store/\$(dirname "\$relative")"
        cp -p -- "\$absolute" "\$store/\$relative"
      fi
    fi
  fi
done
exec "\$real" "\$@"
GUARD
    chmod +x "$guard_directory/$tool"
  done
}

# Puts the download guard, and on Linux and macOS the pre-strip guard, in front of the later steps' PATH.
install_guards() {
  [[ -n "${GITHUB_PATH:-}" ]] || return 0
  local guard_directory directory_for_path
  guard_directory="$RUNNER_TEMP/release-cache-guards"
  rm -rf -- "$guard_directory" "$RUNNER_TEMP/prestrip"
  mkdir -p "$guard_directory"
  write_download_guard "$guard_directory"
  case "$TARGET" in
    *-windows-*) ;;
    *) write_prestrip_guard "$guard_directory" ;;
  esac
  directory_for_path="$guard_directory"
  if command -v cygpath > /dev/null 2>&1; then
    directory_for_path="$(cygpath -w "$guard_directory")"
  fi
  printf '%s\n' "$directory_for_path" >> "$GITHUB_PATH"
}

# Puts back the executables that the packaging step stripped, so that the saved state holds what Cargo linked. The copies
# keep the modification times that the build gave them.
restore_prestrip_executables() {
  local store="$RUNNER_TEMP/prestrip" file
  [[ -d "$store" ]] || return 0
  while IFS= read -r -d '' file; do
    cp -p -- "$store/$file" "$CARGO_TARGET_DIR/$file"
  done < <(cd "$store" && find . -type f -print0)
}

# Prints where the build's time went, from the Cargo timing report that the build wrote after the restore. Upstream's
# package build passes --timings, and the report lists every compiled unit with its start and duration, so the long
# silent stretch after the last "Compiling" line (the link-time optimization of each executable) can be read from the job
# log. A missing or unreadable report prints a note and never fails the save.
report_cargo_timings() {
  local reports=''
  # A build that never ran Cargo has no report directory, which is not a failure.
  if [[ -d "$CARGO_TARGET_DIR/cargo-timings" ]]; then
    reports="$(find "$CARGO_TARGET_DIR/cargo-timings" -maxdepth 1 -name 'cargo-timing-*.html' \
      -newer "$CARGO_TARGET_DIR/.codex-release-cache-restore" | LC_ALL=C sort)"
  fi
  if [[ -z "$reports" ]]; then
    printf 'No Cargo timing report was written after the restore, so no unit was built.\n'
    return 0
  fi
  # One report per cargo build command; an exact hit has reports whose units are all fresh and so are not listed.
  local report
  while IFS= read -r report; do
    python3 -I - "$report" <<'PY' || printf '::warning::The Cargo timing report %s could not be summarized.\n' "$report"
import json
import sys

text = open(sys.argv[1], encoding="utf-8").read()
marker = "UNIT_DATA = "
start = text.index(marker) + len(marker)
units, _ = json.JSONDecoder().raw_decode(text[start:])
rows = sorted(units, key=lambda unit: unit["duration"], reverse=True)
finish = max((unit["start"] + unit["duration"] for unit in units), default=0)
print("cargo-timing units=%d wall=%.0fs report=%s" % (len(units), finish, sys.argv[1]))
for unit in rows[:12]:
    print("cargo-timing unit=%s %s mode=%s start=%.0fs duration=%.0fs end=%.0fs" % (
        unit["name"], unit["version"], unit.get("mode", ""), unit["start"], unit["duration"],
        unit["start"] + unit["duration"]))
PY
  done <<< "$reports"
}

restore_state() {
  local line="$1"
  shift
  mkdir -p "$evidence" "$CARGO_TARGET_DIR"
  rm -f -- "$evidence/cache-disabled"
  local repository="${CARGO_CACHE_REPOSITORY:-}" owner package
  if [[ -z "$repository" ]]; then
    owner="$(printf '%s' "${GITHUB_REPOSITORY_OWNER:?}" | LC_ALL=C tr '[:upper:]' '[:lower:]')"
    package="$(cat "$CARGO_CACHE_SCRIPTS/cargo-cache-package")"
    repository="ghcr.io/$owner/$package"
  fi
  export CARGO_CACHE_NATIVE_ABI="$native_abi" CARGO_CACHE_NATIVE_IDENTITY="$evidence/native-abi.txt"
  bash "$native_abi" identity > "$CARGO_CACHE_NATIVE_IDENTITY"
  # The build runs in codex-rs, where rust-toolchain.toml selects the compiler, so the compiler is identified from there.
  toolchain_identity > "$evidence/rustc-identity.txt"
  {
    cat "$evidence/rustc-identity.txt"
    printf 'profile=release\ntarget=%s\n' "$TARGET"
    printf '%s\n' "$RUNNER_OS" "${RUNNER_ARCH:-}" "${ImageOS:-}"
    release_environment
    printf 'rust-toolchain.toml %s\n' "$(sha256sum < "$GITHUB_WORKSPACE/codex-rs/rust-toolchain.toml" | cut -d' ' -f1)"
  } > "$evidence/cache-toolchain.txt"
  {
    printf 'Cargo.lock %s\n' "$(sha256sum < "$GITHUB_WORKSPACE/codex-rs/Cargo.lock" | cut -d' ' -f1)"
    printf 'Cargo.toml %s\n' "$(sha256sum < "$GITHUB_WORKSPACE/codex-rs/Cargo.toml" | cut -d' ' -f1)"
  } > "$evidence/cache-lockfile.txt"
  # The build command: the job's own binary set, built in one invocation.
  printf 'line=%s\nbinaries=%s\n' "$line" "$*" > "$evidence/cache-selection.txt"
  # A package job saves the unstripped executables (restore_prestrip_executables). Entries that earlier package jobs saved
  # held stripped ones, which Cargo does not relink, so this line keeps them out of every restore. A compile job strips
  # nothing, so its entries stay valid.
  if [[ "$line" == pkg ]]; then
    printf 'executables=unstripped\n' >> "$evidence/cache-selection.txt"
  fi
  {
    printf '%s\n' "$UPSTREAM_COMMIT" "${BUILD_IDENTITY:-}"
    # shellcheck disable=SC2086 # The patch queue is a space-separated list of paths without spaces.
    printf '%s\n' ${PATCHES:-}
    # The patched Rust workspace itself: editing a patch's content leaves the list above unchanged, and the exact entry of
    # the earlier content would then be restored as an exact hit, which saves nothing, so the edit would rebuild every
    # run. Only codex-rs is hashed, because nothing the build compiles lies outside it: a patch to a workflow, a script or
    # a document leaves the outputs, and so the key, as they were.
    git -C "$GITHUB_WORKSPACE" rev-parse 'HEAD:codex-rs'
  } > "$evidence/cache-source.txt"
  cp "$GITHUB_WORKSPACE/codex-rs/Cargo.lock" "$evidence/source-Cargo.lock"
  git -C "$GITHUB_WORKSPACE" rev-parse HEAD > "$evidence/source-commit"
  bash "$layers" keys "$state" "$repository" "$UPSTREAM_TAG" "$TARGET-$line" "$evidence/cache-toolchain.txt" \
    "$evidence/cache-lockfile.txt" "$evidence/cache-selection.txt" "$evidence/cache-source.txt"
  # This job builds from the compiled state of an earlier release, so it is an incremental build.
  CARGO_CACHE_BUILD_KIND=incremental bash "$layers" restore "$state" "$CARGO_TARGET_DIR" 2>&1 \
    | tee "$evidence/compiled-cache-restore.log"
  # Every save of this directory records the native ABI it was built under.
  cp "$CARGO_CACHE_NATIVE_IDENTITY" "$CARGO_TARGET_DIR/.codex-native-abi"
  # An action between the restore and the save may reset the directory (setup-ci reprovisions a Windows Dev Drive); the
  # save then finds this stamp missing and publishes nothing instead of an emptied state.
  printf 'restored %s\n' "$CARGO_TARGET_DIR" > "$CARGO_TARGET_DIR/.codex-release-cache-restore"
  grep -E '^(build_kind|restored|restored_kind|restored_label|exact_hit)=' "$state" > "$evidence/compiled-cache-label.txt"
  run_codex_tooling clean-cached-release-binaries "$GITHUB_WORKSPACE/codex-rs" "$TARGET" "$@" \
    2>&1 | tee "$evidence/source-cache-prepare.log"
  # The packaging step copies each hyphenated binary's PDB (Cargo names it with underscores) to the hyphenated name, and
  # skips the copy when that file exists. Cargo does not own the copy, so a restored one describes the earlier build while
  # a relinked executable carries a new debug signature (warm run 47455689577, Windows arm: the symbol-signature smoke
  # test failed). Removing the copies makes the packaging step copy the PDB that the build produced. Other platforms
  # have no such files.
  local binary
  for binary in "$@"; do
    [[ "$binary" == *-* ]] && rm -f -- "${CARGO_TARGET_DIR:?}/${TARGET:?}/release/${binary:?}.pdb"
  done
  install_guards
  summarize "Compiled-state cache $TARGET-$line: restored $(sed -n 's/^restored_kind=//p' "$state" | tail -n 1), label $(sed -n 's/^restored_label=//p' "$state" | tail -n 1)."
}

save_state() {
  local verified="$1"
  if [[ -e "$evidence/cache-disabled" || ! -f "$state" ]]; then
    printf 'The compiled-state restore did not complete, so there is nothing trustworthy to save.\n'
    return 0
  fi
  if [[ ! -f "$CARGO_TARGET_DIR/.codex-release-cache-restore" ]]; then
    printf '::warning::The target directory %s was reset after the compiled-state restore, so nothing is saved.\n' \
      "$CARGO_TARGET_DIR"
    return 0
  fi
  # A step between the restore and the save may have installed another compiler, and the entry is keyed to the first.
  if [[ "$(toolchain_identity)" != "$(cat "$evidence/rustc-identity.txt")" ]]; then
    printf '::warning::The compiler changed after the compiled-state restore, so nothing is saved.\n'
    return 0
  fi
  # The save must describe the source that the build compiled.
  test "$(git -C "$GITHUB_WORKSPACE" rev-parse HEAD)" = "$(cat "$evidence/source-commit")"
  git -C "$GITHUB_WORKSPACE" diff --exit-code HEAD -- . ':(exclude)codex-rs/Cargo.lock'
  (cd "$GITHUB_WORKSPACE/codex-rs" && cargo metadata --no-deps --format-version 1) > "$evidence/workspace-metadata.json"
  run_codex_tooling verify-cargo-lock "$evidence/source-Cargo.lock" "$GITHUB_WORKSPACE/codex-rs/Cargo.lock" \
    "$evidence/workspace-metadata.json" | tee "$evidence/lock-verification.json"
  cp "$evidence/native-abi.txt" "$CARGO_TARGET_DIR/.codex-native-abi"
  if [[ "$verified" == true ]]; then
    run_codex_tooling clean-cached-release-binaries --record-source-inputs "$GITHUB_WORKSPACE/codex-rs" "$TARGET" \
      2>&1 | tee "$evidence/source-cache-record.log"
  fi
  restore_prestrip_executables
  report_cargo_timings
  df -Pk "$CARGO_TARGET_DIR" "$RUNNER_TEMP" | tee "$evidence/disk-save.txt"
  local status=0
  CARGO_CACHE_STAGE=final CARGO_CACHE_BUILD_KIND=incremental \
    bash "$layers" save "$state" "$CARGO_TARGET_DIR" "$verified" "$evidence/workspace-metadata.json" 2>&1 \
    | tee "$evidence/compiled-cache-save.log" || status=$?
  grep -E '^saved_label=' "$state" >> "$evidence/compiled-cache-label.txt" || true
  # Remove what the save staged, so that the steps after it keep the disk the save used.
  rm -rf -- "$RUNNER_TEMP"/codex-ghcr-cache.*
  return "$status"
}

# The two commands run as separate processes: errexit is ignored inside a function that an || list tests, and the
# restore and the save must stop at their first failing command so that the failure is judged below.
case "${1:-}" in
  restore)
    [[ $# -ge 3 && ( "$2" == pkg || "$2" == cross ) ]] || usage
    status=0
    bash "${BASH_SOURCE[0]}" restore-state "${@:2}" || status=$?
    if [[ "$status" != 0 ]]; then
      printf '::warning::The compiled-state cache could not be restored (status %s); the build starts from empty outputs.\n' \
        "$status"
      mkdir -p "$evidence"
      clear_target_directory
      printf 'restore failed with status %s\n' "$status" > "$evidence/cache-disabled"
    fi
    ;;
  save)
    [[ $# == 2 && ( "$2" == true || "$2" == false ) ]] || usage
    status=0
    bash "${BASH_SOURCE[0]}" save-state "$2" || status=$?
    if [[ "$status" != 0 ]]; then
      printf '::warning::The compiled state was not saved (status %s); the build is unaffected and the next run rebuilds it.\n' \
        "$status"
    fi
    ;;
  restore-state) restore_state "${@:2}" ;;
  save-state) save_state "$2" ;;
  *) usage ;;
esac
