#!/usr/bin/env bash
# Check that a restored compiled cache never hides a build-script input change. Each case builds a one-package Cargo
# fixture whose lib includes build-script output, records its source inputs and saves the target directory through
# cargo-cache-layers.sh, then clones a fresh checkout at the same path, restores the target directory, prepares it with
# clean-cached-release-binaries and builds again with `cargo build -v`. Only the registry is local: an owned OCI layout
# stands in for GHCR, so archive creation, extraction (metadata last) and the source timestamp handling are the real ones.
# Cases: a rerun-if-env-changed variable changes; a rerun-if-changed file changes content at the same size; a file of a
# package whose build script declares no rerun-if directive changes; and a control in which nothing changes.
# CODEX_TEST_ORAS names the real ORAS executable, CODEX_SOURCE_CACHE_TOOL the codex-tooling launcher, RUNNER_OS the
# platform and TMPDIR owned test storage; cargo, rustc, git and node must be on PATH. The fixture is removed on exit.
set -euo pipefail

: "${CODEX_TEST_ORAS:?Set CODEX_TEST_ORAS to the real ORAS executable}"
: "${CODEX_SOURCE_CACHE_TOOL:?Set CODEX_SOURCE_CACHE_TOOL to the codex-tooling launcher}"
: "${RUNNER_OS:?Set RUNNER_OS to the runner platform}"
: "${TMPDIR:?Set TMPDIR to owned test storage}"
script_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
layers="$script_root/cargo-cache-layers.sh"
fixture="$(mktemp -d "$TMPDIR/build-script-inputs.XXXXXX")"
trap 'rm -rf -- "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/temporary"
export RUNNER_TEMP="$fixture/temporary"
export CODEX_TEST_ORAS
# The registry is a local OCI layout; every other step is the one CI runs.
cat > "$fixture/bin/oras" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
operation="$1"
shift
case "$operation" in
  blob|manifest)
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
esac
exec "$CODEX_TEST_ORAS" "$operation" --oci-layout "$@"
WRAPPER
chmod +x "$fixture/bin/oras"
export PATH="$fixture/bin:$PATH"
bash_path="$(command -v bash)"
wrapper_path="$fixture/bin/oras"
if command -v cygpath >/dev/null 2>&1; then
  bash_path="$(cygpath -m "$bash_path")"
  wrapper_path="$(cygpath -m "$wrapper_path")"
fi
# Native Windows Java resolves oras.exe before an extensionless Bash wrapper, so name the wrapper through Bash.
export CARGO_CACHE_ORAS_COMMAND
CARGO_CACHE_ORAS_COMMAND="$(node -e 'process.stdout.write(JSON.stringify(process.argv.slice(1)))' "$bash_path" "$wrapper_path")"
host="$(rustc -vV | sed -n 's/^host: //p')"
package=build-input-fixture
# Fixture commits must not depend on the runner's Git configuration.
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL="$fixture/gitconfig"
: > "$GIT_CONFIG_GLOBAL"
export GIT_AUTHOR_NAME=fixture GIT_AUTHOR_EMAIL=fixture@example.invalid
export GIT_COMMITTER_NAME=fixture GIT_COMMITTER_EMAIL=fixture@example.invalid

run_codex_tooling() {
  # Linux packages a native launcher; other runners package a Bash launcher.
  if [[ "$RUNNER_OS" == Linux ]]; then
    "$CODEX_SOURCE_CACHE_TOOL" "$@"
  else
    bash "$CODEX_SOURCE_CACHE_TOOL" "$@"
  fi
}

state_value() { sed -n "s/^$2=//p" "$1" | tail -n 1; }

# Writes the fixture package; <directive> is env, file or none and selects the build script's rerun-if directive.
write_package() {
  local source="$1" directive="$2" rerun=""
  case "$directive" in
    env) rerun='println!("cargo:rerun-if-env-changed=FIXTURE_VAR");' ;;
    file) rerun='println!("cargo:rerun-if-changed=data/input.txt");' ;;
    none) ;;
    *) return 2 ;;
  esac
  mkdir -p "$source/src" "$source/data"
  printf '[package]\nname = "%s"\nversion = "0.1.0"\nedition = "2021"\n\n[profile.ci-test]\ninherits = "dev"\n' \
    "$package" > "$source/Cargo.toml"
  cat > "$source/build.rs" <<RUST
use std::{env, fs, path::Path};

fn main() {
    $rerun
    let variable = env::var("FIXTURE_VAR").unwrap_or_default();
    let input = fs::read_to_string("data/input.txt").unwrap();
    let generated = Path::new(&env::var("OUT_DIR").unwrap()).join("generated.rs");
    fs::write(generated, format!("pub const INPUT: &str = {:?};\n", variable + &input)).unwrap();
}
RUST
  printf 'include!(concat!(env!("OUT_DIR"), "/generated.rs"));\n' > "$source/src/lib.rs"
  printf 'fn main() {\n    print!("{}", build_input_fixture::INPUT);\n}\n' > "$source/src/main.rs"
  printf 'alpha\n' > "$source/data/input.txt"
  printf 'first\n' > "$source/notes.txt"
  printf '/Cargo.lock\n' > "$source/.gitignore"
}

# Restores the compiled state for the checkout at <workspace> into CARGO_TARGET_DIR and prepares its source timestamps,
# as the restore action does, from the current case's registry; the state file then names what was restored.
restore_and_prepare() {
  local case_root="$1" workspace="$2" state="$3"
  mkdir -p "$case_root/records"
  {
    rustc -vV
    cargo --version
    printf 'profile=ci-test\ntarget=%s\n' "$host"
  } > "$case_root/records/toolchain"
  cp "$workspace/Cargo.toml" "$case_root/records/lockfile"
  printf 'cargo build --profile ci-test --target %s %s\n' "$host" "$(basename "$case_root")" > "$case_root/records/selection"
  git -C "$workspace" rev-parse HEAD > "$case_root/records/source"
  bash "$layers" keys "$state" "$repository" rust-v0.164.0 "$host" "$case_root/records/toolchain" \
    "$case_root/records/lockfile" "$case_root/records/selection" "$case_root/records/source"
  bash "$layers" restore "$state" "$CARGO_TARGET_DIR"
  run_codex_tooling clean-cached-release-binaries --profile ci-test "$workspace" "$host" "$package"
}

# The checks below read Cargo's verbose log, so it is uncoloured: CI sets CARGO_TERM_COLOR=always, and a colour code
# would separate each `Running` from the command it names.
build() {
  local workspace="$1" log="$2"
  (cd "$workspace" && cargo build -v --color never --offline --profile ci-test --target "$host") 2>&1 | tee "$log"
}

# Matches the line on which Cargo compiles the fixture's lib, whose source Windows names as 'src\lib.rs'.
lib_compilation='Running `.*rustc.* .?src[/\\]lib\.rs'

# Runs one case: <directive> selects the build script, <change> is env, file, other or none, and <expect> is rerun or
# fresh.
run_case() {
  local name="$1" directive="$2" change="$3" expect="$4"
  local case_root="$fixture/$name"
  local source="$case_root/source" workspace="$case_root/workspace" origin="$case_root/origin.git"
  # Each case owns its registry, so no case restores another's layers.
  repository="$case_root/registry"
  mkdir -p "$case_root"
  "$CODEX_TEST_ORAS" push --oci-layout "$repository:seed" --artifact-type application/vnd.codex.cache-test.v1
  export CARGO_TARGET_DIR="$case_root/target"
  export FIXTURE_VAR=one
  write_package "$source" "$directive"
  git init -q "$source"
  git -C "$source" add -A
  git -C "$source" commit -q -m fixture
  git clone -q --bare "$source" "$origin"
  git clone -q "$origin" "$workspace"

  # The producer: cold restore, preparation, build, recorded inputs and a verified save.
  restore_and_prepare "$case_root" "$workspace" "$case_root/producer-state"
  test "$(state_value "$case_root/producer-state" restored_kind)" = none
  build "$workspace" "$case_root/producer.log"
  grep -Eq 'build-script-build(\.exe)?`' "$case_root/producer.log"
  # The producer compiles everything, so its log must show the lines that the consumer's checks look for.
  if ! grep -Eq "$lib_compilation" "$case_root/producer.log"; then
    printf '%s: the producer log shows no line compiling the lib, so the consumer checks cannot see one.\n' "$name" >&2
    return 1
  fi
  run_codex_tooling clean-cached-release-binaries --record-source-inputs --profile ci-test "$workspace" "$host"
  (cd "$workspace" && cargo metadata --offline --no-deps --format-version 1) > "$case_root/workspace.json"
  bash "$layers" save "$case_root/producer-state" "$CARGO_TARGET_DIR" true "$case_root/workspace.json"

  # The next commit, if any, then a fresh checkout at the same path: every file gets a new timestamp.
  case "$change" in
    env) FIXTURE_VAR=two ;;
    file) printf 'omega\n' > "$source/data/input.txt" ;;
    other) printf 'second\n' > "$source/notes.txt" ;;
    none) ;;
    *) return 2 ;;
  esac
  if [[ "$change" == file || "$change" == other ]]; then
    git -C "$source" commit -q -a -m change
    git -C "$source" push -q "$origin" HEAD:refs/heads/"$(git -C "$source" symbolic-ref --short HEAD)"
  fi
  rm -rf -- "$workspace" "$CARGO_TARGET_DIR"
  git clone -q "$origin" "$workspace"
  restore_and_prepare "$case_root" "$workspace" "$case_root/consumer-state"
  case "$(state_value "$case_root/consumer-state" restored_kind)" in
    exact | seed) ;;
    *)
      printf '%s: the consumer restored no compiled state of its own build.\n' "$name" >&2
      return 1
      ;;
  esac
  build "$workspace" "$case_root/consumer.log"
  local log="$case_root/consumer.log"
  if [[ "$expect" == fresh ]]; then
    if ! grep -q "Fresh $package v0.1.0" "$log"; then
      printf '%s: an unchanged restored state was not fresh.\n' "$name" >&2
      return 1
    fi
    if grep -q 'Running `' "$log"; then
      printf '%s: an unchanged restored state ran a build step.\n' "$name" >&2
      return 1
    fi
  else
    # The restored build script binary is reused, its run is repeated and the lib that includes its output recompiles.
    if ! grep -Eq 'build-script-build(\.exe)?`' "$log"; then
      printf '%s: the restored state hid the build-script input change; the build script did not rerun.\n' "$name" >&2
      return 1
    fi
    if ! grep -Eq "$lib_compilation" "$log"; then
      printf '%s: the build script reran but the crate including its output did not recompile.\n' "$name" >&2
      return 1
    fi
    if grep -q -- '--crate-name build_script_build' "$log"; then
      printf '%s: the build script itself recompiled, so the restored state was not reused.\n' "$name" >&2
      return 1
    fi
  fi
  printf 'PASS: %s\n' "$name"
}

run_case env-variable env env rerun
run_case rerun-if-changed-file file file rerun
run_case package-file-without-directive none other rerun
run_case unchanged file none fresh
printf 'PASS: a restored compiled cache reruns build scripts for changed environment variables, declared files and package files, and keeps an unchanged build fresh\n'
