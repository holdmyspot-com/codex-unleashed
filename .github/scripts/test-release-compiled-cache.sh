#!/usr/bin/env bash
# Checks release-compiled-cache.sh, which wraps a release job's upstream build with a restore and a save of its compiled
# state, against an owned local OCI layout and stand-ins for Rust: the cargo and rustc here print fixed text, and the
# codex-tooling launcher forwards the cache commands to the real tool and accepts the source-freshness commands.
# Covers: a cold restore, a verified save labeled clean with the release alias, an exact warm restore that uploads
# nothing, the next release restoring the earlier release's seed and saving incremental beside the clean entry, an
# unusable restore that clears the target directory and skips the save, a moved source that skips the save, and an
# unverified save, and a save that summarizes the build's timing reports and only warns about one it cannot read.
# CODEX_TEST_ORAS names the real ORAS executable, CODEX_SOURCE_CACHE_TOOL the real codex-tooling launcher, RUNNER_OS the
# platform and TMPDIR owned test storage. The fixture is removed on exit.
set -euo pipefail

: "${CODEX_TEST_ORAS:?Set CODEX_TEST_ORAS to the real ORAS executable}"
: "${CODEX_SOURCE_CACHE_TOOL:?Set CODEX_SOURCE_CACHE_TOOL to the codex-tooling launcher}"
: "${RUNNER_OS:?Set RUNNER_OS to the runner platform}"
: "${TMPDIR:?Set TMPDIR to owned test storage}"
script_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
fixture="$(mktemp -d "$TMPDIR/release-cache-test.XXXXXX")"
trap 'rm -rf -- "$fixture"' EXIT
real_tool="$CODEX_SOURCE_CACHE_TOOL"
mkdir -p "$fixture/bin" "$fixture/temporary" "$fixture/scripts"
export RUNNER_TEMP="$fixture/temporary"
export RUNNER_ARCH=X64
export CODEX_TEST_ORAS

# The registry is a local OCI layout; every other step is the one CI runs.
cat > "$fixture/bin/oras" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
operation="$1"
shift
case "$operation" in
  blob | manifest)
    subcommand="$1"
    shift
    exec "$CODEX_TEST_ORAS" "$operation" "$subcommand" --oci-layout "$@"
    ;;
  cp)
    for argument in "$@"; do
      if [[ "$argument" == --from-oci-layout ]]; then
        exec "$CODEX_TEST_ORAS" cp --to-oci-layout "$@"
      fi
    done
    exec "$CODEX_TEST_ORAS" cp --from-oci-layout "$@"
    ;;
  *) exec "$CODEX_TEST_ORAS" "$operation" --oci-layout "$@" ;;
esac
WRAPPER
chmod +x "$fixture/bin/oras"
cat > "$fixture/bin/rustc" <<'RUSTC'
#!/usr/bin/env bash
printf 'rustc %s (fixture)\nbinary: rustc\n' "${FIXTURE_RUSTC:-1.95.0}"
RUSTC
cat > "$fixture/bin/cargo" <<'CARGO'
#!/usr/bin/env bash
if [[ "$1" == metadata ]]; then
  printf '{"packages":[{"name":"codex-core"}]}'
else
  printf 'cargo 1.95.0 (fixture)\n'
fi
CARGO
chmod +x "$fixture/bin/rustc" "$fixture/bin/cargo"
# A curl that writes FIXTURE_DOWNLOAD to its -o file, and the file the restore adds the download guard's directory to.
cat > "$fixture/bin/curl" <<'CURL'
#!/usr/bin/env bash
while (($#)); do
  if [[ "$1" == -o ]]; then output="$2"; shift; fi
  shift
done
printf '%s' "${FIXTURE_DOWNLOAD:-same}" > "$output"
CURL
chmod +x "$fixture/bin/curl"
# A strip that marks the file it rewrites, standing in for the packaging step's in-place strip.
cat > "$fixture/bin/strip" <<'STRIP'
#!/usr/bin/env bash
printf stripped >> "${@: -1}"
STRIP
chmod +x "$fixture/bin/strip"
export GITHUB_PATH="$fixture/github-path"
: > "$GITHUB_PATH"
# The freshness and lock commands need a real workspace; the cache commands are the real ones. Linux packages a native
# launcher; other runners package a Bash launcher.
if [[ "$RUNNER_OS" == Linux ]]; then
  real_command="\"$real_tool\""
else
  real_command="bash \"$real_tool\""
fi
cat > "$fixture/launcher" <<LAUNCHER
#!/usr/bin/env bash
case "\$1" in
  clean-cached-release-binaries | verify-cargo-lock)
    printf '%s\n' "\$*" >> "$fixture/freshness.log"
    ;;
  *) exec $real_command "\$@" ;;
esac
LAUNCHER
chmod +x "$fixture/launcher"
export PATH="$fixture/bin:$PATH"
bash_path="$(command -v bash)"
wrapper_path="$fixture/bin/oras"
if command -v cygpath > /dev/null 2>&1; then
  bash_path="$(cygpath -m "$bash_path")"
  wrapper_path="$(cygpath -m "$wrapper_path")"
fi
# Native Windows Java resolves oras.exe before an extensionless Bash wrapper, so name the wrapper through Bash.
export CARGO_CACHE_ORAS_COMMAND
CARGO_CACHE_ORAS_COMMAND="$(node -e 'process.stdout.write(JSON.stringify(process.argv.slice(1)))' "$bash_path" "$wrapper_path")"
# Fixture commits must not depend on the runner's Git configuration.
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL="$fixture/gitconfig"
: > "$GIT_CONFIG_GLOBAL"
export GIT_AUTHOR_NAME=fixture GIT_AUTHOR_EMAIL=fixture@example.invalid
export GIT_COMMITTER_NAME=fixture GIT_COMMITTER_EMAIL=fixture@example.invalid
cp "$script_root/cargo-cache-layers.sh" "$script_root/ghcr-cargo-target-cache.sh" "$script_root/native-abi.sh" \
  "$script_root/../cargo-cache-package" "$fixture/scripts/"
export CARGO_CACHE_SCRIPTS="$fixture/scripts"
export CODEX_SOURCE_CACHE_TOOL="$fixture/launcher"
export GITHUB_REPOSITORY_OWNER=Example
export TARGET=x86_64-unknown-linux-musl
export CARGO_TARGET_DIR="$fixture/cargo-target"
export GITHUB_WORKSPACE="$fixture/checkout"
export PATCHES='patches/a/one.patch patches/b/two.patch'
export BUILD_IDENTITY=0.1.0+1
cache="$script_root/release-compiled-cache.sh"
# The local layout stands in for ghcr.io/<owner>/<package>.
registry="$fixture/registry"
export CARGO_CACHE_REPOSITORY="$registry"
mkdir -p "$registry"
"$CODEX_TEST_ORAS" push --oci-layout "$registry:seed" --artifact-type application/vnd.codex.cache-test.v1 > /dev/null

mkdir -p "$GITHUB_WORKSPACE/codex-rs"
git -C "$GITHUB_WORKSPACE" init -q
printf '[workspace]\n' > "$GITHUB_WORKSPACE/codex-rs/Cargo.toml"
printf 'lock one\n' > "$GITHUB_WORKSPACE/codex-rs/Cargo.lock"
printf '[toolchain]\nchannel = "1.95.0"\n' > "$GITHUB_WORKSPACE/codex-rs/rust-toolchain.toml"
git -C "$GITHUB_WORKSPACE" add -A
git -C "$GITHUB_WORKSPACE" commit -q -m fixture

state_value() { sed -n "s/^$2=//p" "$1" | tail -n 1; }
evidence="$RUNNER_TEMP/release-cache-evidence"
state="$evidence/cache-state.txt"
export UPSTREAM_COMMIT=1111111111111111111111111111111111111111
export UPSTREAM_TAG=rust-v0.171.0
binaries=(codex codex-app-server)

fake_build() {
  mkdir -p "$CARGO_TARGET_DIR/$TARGET/release/deps" "$CARGO_TARGET_DIR/$TARGET/release/.fingerprint/serde-0123456789abcdef"
  printf serde > "$CARGO_TARGET_DIR/$TARGET/release/deps/libserde-0123456789abcdef.rlib"
  printf fp > "$CARGO_TARGET_DIR/$TARGET/release/.fingerprint/serde-0123456789abcdef/lib-serde"
  printf '%s' "$1" > "$CARGO_TARGET_DIR/$TARGET/release/deps/libcodex_core-1111111111111111.rlib"
  mkdir -p "$CARGO_TARGET_DIR/$TARGET/release/.fingerprint/codex-core-1111111111111111"
  printf fp > "$CARGO_TARGET_DIR/$TARGET/release/.fingerprint/codex-core-1111111111111111/lib-codex_core"
  # Cargo's PDBs, and the hyphenated copy that the Windows packaging step makes of one.
  printf pdb > "$CARGO_TARGET_DIR/$TARGET/release/codex.pdb"
  printf pdb > "$CARGO_TARGET_DIR/$TARGET/release/codex_app_server.pdb"
  printf stale > "$CARGO_TARGET_DIR/$TARGET/release/codex-app-server.pdb"
}
resolve() { "$CODEX_TEST_ORAS" resolve --oci-layout "$registry:$1"; }

# A cold restore finds nothing, prepares freshness for the job's binaries and leaves a usable target directory.
bash "$cache" restore pkg "${binaries[@]}" > "$fixture/restore-cold.log" 2>&1 ||
  { cat "$fixture/restore-cold.log"; false; }
test "$(state_value "$state" restored_kind)" = none
test "$(state_value "$state" restored_label)" = none
test "$(state_value "$state" build_kind)" = incremental
grep -q "clean-cached-release-binaries .*x86_64-unknown-linux-musl codex codex-app-server" "$fixture/freshness.log"
test "$(state_value "$state" upstream_ref)" = rust-v0.171.0
grep -q 'x86_64-unknown-linux-musl-pkg' "$state"
test -f "$CARGO_TARGET_DIR/.codex-native-abi"
fake_build one
# Two timing reports that the build wrote after the restore: one as Cargo writes it, and one without unit data.
mkdir -p "$CARGO_TARGET_DIR/cargo-timings"
printf 'const UNIT_DATA = [{"name":"codex-core","version":"1.0.0","mode":"todo","start":1.0,"duration":2.0}];\n' \
  > "$CARGO_TARGET_DIR/cargo-timings/cargo-timing-1.html"
printf 'no unit data\n' > "$CARGO_TARGET_DIR/cargo-timings/cargo-timing-2.html"
bash "$cache" save true > "$fixture/save-cold.log" 2>&1 || { cat "$fixture/save-cold.log"; false; }
grep -q '^cargo-timing units=1 wall=3s report=.*cargo-timing-1\.html' "$fixture/save-cold.log"
grep -qx 'cargo-timing unit=codex-core 1\.0\.0 mode=todo start=1s duration=2s end=3s' "$fixture/save-cold.log"
grep -q '^::warning::The Cargo timing report .*cargo-timing-2\.html could not be summarized\.' "$fixture/save-cold.log"
test "$(state_value "$state" saved_label)" = clean
cold_tag="$(state_value "$state" tag)-clean"
test "$(resolve "$cold_tag")" = "$(resolve "cargo-release-$(printf '%s' "$cold_tag" | sha256sum | cut -d ' ' -f 1)-rust-v0.171.0")"
grep -q 'record-source-inputs' "$fixture/freshness.log"
staging=("$RUNNER_TEMP"/codex-ghcr-cache.*)
test ! -e "${staging[0]}"

# The same release and inputs again restores the entry exactly and uploads nothing.
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
bash "$cache" restore pkg "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored_kind)" = exact
test "$(state_value "$state" restored_label)" = clean
test "$(cat "$CARGO_TARGET_DIR/$TARGET/release/deps/libcodex_core-1111111111111111.rlib")" = one
# The packaging step skips its PDB copy when one exists, so a restored copy of an earlier build must not survive; Cargo's
# own PDBs stay.
test -f "$CARGO_TARGET_DIR/$TARGET/release/codex.pdb"
test -f "$CARGO_TARGET_DIR/$TARGET/release/codex_app_server.pdb"
test ! -e "$CARGO_TARGET_DIR/$TARGET/release/codex-app-server.pdb"
bash "$cache" save true > "$fixture/save-warm.log" 2>&1
grep -q 'nothing to upload' "$fixture/save-warm.log"

# Upstream's build action downloads the V8 binding again after the restore. A download that reproduces the file's bytes
# must leave it alone, because its modification time makes Cargo rerun the V8 build script; one that changes them lands.
guarded="$RUNNER_TEMP/rusty_v8"
mkdir -p "$guarded"
printf same > "$guarded/binding.rs"
touch -d '2020-01-01 00:00:00 UTC' "$guarded/binding.rs"
guard_path="$(tail -n 1 "$GITHUB_PATH")"
PATH="$guard_path:$PATH" curl -fsSL https://example.invalid/binding -o "$guarded/binding.rs"
test "$(stat -c %Y "$guarded/binding.rs")" = 1577836800
FIXTURE_DOWNLOAD=different PATH="$guard_path:$PATH" curl -fsSL https://example.invalid/binding -o "$guarded/binding.rs"
test "$(cat "$guarded/binding.rs")" = different
test "$(stat -c %Y "$guarded/binding.rs")" -gt 1577836800
PATH="$guard_path:$PATH" curl -fsSL https://example.invalid/other -o "$RUNNER_TEMP/elsewhere.txt"
test "$(cat "$RUNNER_TEMP/elsewhere.txt")" = same

# The next release restores the earlier release's seed, so it saves incremental and leaves the clean entry alone.
clean_manifest="$(resolve "$cold_tag")"
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
export UPSTREAM_COMMIT=2222222222222222222222222222222222222222 UPSTREAM_TAG=rust-v0.172.0 BUILD_IDENTITY=0.2.0+2
bash "$cache" restore pkg "${binaries[@]}" > "$fixture/restore-next.log" 2>&1 ||
  { cat "$fixture/restore-next.log"; false; }
test "$(state_value "$state" restored_kind)" = seed
test "$(state_value "$state" restored_label)" = clean
# The packaging step strips the executables in place before the save, and Cargo does not relink a restored executable
# that it finds fresh, so the save must hold what Cargo linked: the guard copies an executable aside before it is stripped
# and the save puts it back with its modification time.
executable="$CARGO_TARGET_DIR/$TARGET/release/codex"
printf linked > "$executable"
touch -d '2020-01-01 00:00:00 UTC' "$executable"
PATH="$guard_path:$PATH" strip --strip-debug "$executable"
test "$(cat "$executable")" = linkedstripped
fake_build two
bash "$cache" save true > "$fixture/save-next.log" 2>&1 || { cat "$fixture/save-next.log"; false; }
test "$(state_value "$state" saved_label)" = incremental
next_tag="$(state_value "$state" tag)-incremental"
test "$(resolve "$next_tag")" = "$(resolve "cargo-release-$(printf '%s' "$next_tag" | sha256sum | cut -d ' ' -f 1)-rust-v0.172.0")"
test "$(resolve "$cold_tag")" = "$clean_manifest"
# A repeat of that release prefers the incremental entry.
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
bash "$cache" restore pkg "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored)" = "pull $next_tag"
test "$(state_value "$state" restored_label)" = incremental
test "$(cat "$executable")" = linked
test "$(stat -c %Y "$executable")" = 1577836800

# A line has its own entries: the cross-compiling line finds none of the package line's.
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
bash "$cache" restore cross "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored_kind)" = none

# A change outside the Rust workspace leaves the outputs, and so the exact entry, as they were.
printf 'document\n' > "$GITHUB_WORKSPACE/README.md"
git -C "$GITHUB_WORKSPACE" add README.md
git -C "$GITHUB_WORKSPACE" commit -q -m 'document'
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
bash "$cache" restore pkg "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored_kind)" = exact
git -C "$GITHUB_WORKSPACE" reset -q --hard HEAD~1
# Editing a patch's content keeps the patch list and the identity but changes the patched workspace, so the exact entry
# of the earlier content must miss and the incremental entry's seed be restored instead of an exact hit that would save
# nothing.
printf 'edited patch\n' > "$GITHUB_WORKSPACE/codex-rs/patched.rs"
git -C "$GITHUB_WORKSPACE" add codex-rs/patched.rs
git -C "$GITHUB_WORKSPACE" commit -q -m 'edited patch'
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
bash "$cache" restore pkg "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored_kind)" = seed
git -C "$GITHUB_WORKSPACE" reset -q --hard HEAD~1
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
bash "$cache" restore pkg "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored_kind)" = exact

# A compiler that changed after the restore is not saved.
FIXTURE_RUSTC=1.96.0 bash "$cache" save true > "$fixture/save-compiler.log" 2>&1
grep -q 'The compiler changed after the compiled-state restore' "$fixture/save-compiler.log"

# A target directory that an action reset after the restore is not saved.
rm -f -- "$CARGO_TARGET_DIR/.codex-release-cache-restore"
bash "$cache" save true > "$fixture/save-reset.log" 2>&1
grep -q 'was reset after the compiled-state restore' "$fixture/save-reset.log"
printf 'restored %s\n' "$CARGO_TARGET_DIR" > "$CARGO_TARGET_DIR/.codex-release-cache-restore"

# A source that moved since the restore is not saved.
printf 'changed\n' >> "$GITHUB_WORKSPACE/codex-rs/Cargo.toml"
fake_build three
bash "$cache" save true > "$fixture/save-moved.log" 2>&1
grep -q '::warning::The compiled state was not saved' "$fixture/save-moved.log"
git -C "$GITHUB_WORKSPACE" checkout -q -- codex-rs/Cargo.toml

# A restore that cannot finish clears the directory and disables the save, without failing the step.
fake_build four
CARGO_CACHE_SCRIPTS="$fixture/missing" bash "$cache" restore pkg "${binaries[@]}" > "$fixture/restore-broken.log" 2>&1
grep -q '::warning::The compiled-state cache could not be restored' "$fixture/restore-broken.log"
test -z "$(ls -A "$CARGO_TARGET_DIR")"
test -e "$evidence/cache-disabled"
bash "$cache" save true > "$fixture/save-disabled.log" 2>&1
grep -q 'nothing trustworthy to save' "$fixture/save-disabled.log"

# An unverified save keeps the state of a failed build under the partial tag.
rm -rf -- "$CARGO_TARGET_DIR" "$evidence"
export UPSTREAM_COMMIT=3333333333333333333333333333333333333333 UPSTREAM_TAG=rust-v0.173.0 BUILD_IDENTITY=0.3.0+3
bash "$cache" restore pkg "${binaries[@]}" > /dev/null 2>&1
test "$(state_value "$state" restored_kind)" = seed
fake_build five
bash "$cache" save false > "$fixture/save-partial.log" 2>&1 || { cat "$fixture/save-partial.log"; false; }
partial_tag="$(state_value "$state" tag)-incremental-partial"
resolve "$partial_tag" > /dev/null
test "$(resolve "$partial_tag")" = "$(resolve "cargo-release-$(printf '%s' "$partial_tag" | sha256sum | cut -d ' ' -f 1)-rust-v0.173.0")"

printf 'PASS: release compiled cache: clean and incremental labels, release alias, exact and seed restores, line isolation, skipped saves, unverified save\n'
