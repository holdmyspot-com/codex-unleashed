#!/usr/bin/env bash
# Check cache transfer through a real ORAS executable using an owned local OCI layout.
# Cover missing references, partial/verified aliases, archive bytes, timestamps,
# hardlinks, compatible seed aliases and transport failures; CARGO_CACHE_PARTS=1
# also checks group reuse, changed contents, ownership and legacy imports.
# CODEX_TEST_ORAS names the real ORAS executable and TMPDIR owns test storage.
# Remove the owned fixture on exit; propagate a nonzero command or assertion status.
set -euo pipefail

: "CODEX_TEST_ORAS:?Set CODEX_TEST_ORAS to the real ORAS executable}"
: "TMPDIR:?Set TMPDIR to owned test storage}"
script_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
fixture="$(mktemp -d "$TMPDIR/ghcr-cache-test.XXXXXX")"
trap 'rm -rf -- "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/source target" "$fixture/restored target" "$fixture/temporary"
export RUNNER_TEMP="$fixture/temporary"
export CODEX_TEST_ORAS
cat > "$fixture/bin/oras" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
if [[ "${CODEX_TEST_ORAS_FAIL_RESOLVE:-}" == 1 ]]; then
  case "$1" in
    resolve|manifest)
      printf 'Injected registry transport failure\n' >&2
      exit 42
      ;;
  esac
fi
# CODEX_TEST_ORAS_REFUSE_FILE holds how many more writes to refuse with CODEX_TEST_ORAS_REFUSE_MESSAGE; each write,
# refused or not, also adds a line to that file's .attempts.
refuse_write() {
  [[ -n "${CODEX_TEST_ORAS_REFUSE_FILE:-}" ]] || return 0
  printf 'write\n' >> "$CODEX_TEST_ORAS_REFUSE_FILE.attempts"
  local remaining
  remaining="$(cat "$CODEX_TEST_ORAS_REFUSE_FILE")"
  if ((remaining > 0)); then
    printf '%s\n' "$((remaining - 1))" > "$CODEX_TEST_ORAS_REFUSE_FILE"
    printf '%s\n' "$CODEX_TEST_ORAS_REFUSE_MESSAGE" >&2
    exit 1
  fi
}
operation="$1"
shift
case "$operation" in
  push) refuse_write ;;
  manifest)
    if [[ "$1" == push ]]; then refuse_write; fi
    ;;
esac
case "$operation" in
  tag)
    # Linux run 40332032199 attempt 2 returned not found when resolving the
    # just-pushed release tag. Publication must use its local manifest instead.
    case "$1" in
      *:cargo-release-*)
        printf 'Error response from registry: %s: not found\n' "$1" >&2
        exit 1
        ;;
    esac
    ;;
  blob|manifest)
    subcommand="$1"
    shift
    exec "$CODEX_TEST_ORAS" "$operation" "$subcommand" --oci-layout "$@"
    ;;
  cp)
    # The helper names its own local layout; the registry is the other side.
    for argument in "$@"; do
      if [[ "$argument" == --from-oci-layout ]]; then
        refuse_write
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
# Native Windows Python resolves oras.exe before an extensionless Bash wrapper.
# Pass that wrapper through the caller's Git Bash explicitly on every platform.
export CARGO_CACHE_ORAS_COMMAND
CARGO_CACHE_ORAS_COMMAND="$(node -e 'process.stdout.write(JSON.stringify(process.argv.slice(1)))' "$bash_path" "$wrapper_path")"
repository="$fixture/registry"
"$CODEX_TEST_ORAS" push --oci-layout "$repository:seed" --artifact-type application/vnd.codex.cache-test.v1
target=x86_64-unknown-linux-musl
identity="$(printf fixture-inputs | sha256sum | cut -d ' ' -f 1)"
tag="cargo-v3-$target-$identity"
storage_suffix=""
if [[ "${CARGO_CACHE_PARTS:-}" == 1 ]]; then
  storage_suffix=-parts-v2
fi
cache="$script_root/ghcr-cargo-target-cache.sh"

set +e
bash "$cache" pull "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
result=$?
set -e
test "$result" = 3

release="$fixture/source target/$target/release"
mkdir -p "$release/deps"
printf dependency > "$release/deps/libfixture.rlib"
printf 'initial dependency report' > "$release/codex.d"
node - "$release/deps/libfixture.rlib" <<'JS'
const fs = require('node:fs');
const timestamp = new Date(1700000000123);
fs.utimesSync(process.argv[2], timestamp, timestamp);
JS
printf executable > "$release/deps/codex-fixture"
ln "$release/deps/codex-fixture" "$release/codex"
if [[ "${CARGO_CACHE_PARTS:-}" == 1 ]]; then
  python3 - "$release" <<'PY'
from pathlib import Path
import sys
release = Path(sys.argv[1])
# 32 packages, each with a library unit; the first also has a test unit, which joins its package's group.
units = [(index, index) for index in range(32)] + [(0, 32)]
for package, unit in units:
    (release / "deps" / f"libdependency_{package}-{unit:016x}.rlib").write_text("dependency")
    fingerprint = release / ".fingerprint" / f"dependency_{package}-{unit:016x}"
    fingerprint.mkdir(parents=True)
    (fingerprint / f"lib-dependency_{package}").write_text(f"{unit:016x}")
    (fingerprint / f"lib-dependency_{package}.json").write_text('{"deps":[]}')
PY
fi

bash "$cache" push-partial "$repository" "$tag" "$fixture/source target" rust-v0.164.0
if [[ "${CARGO_CACHE_PARTS:-}" == 1 ]]; then
  oras manifest fetch "$repository:$tag$storage_suffix-partial" > "$fixture/parts-manifest.json"
  node - "$fixture/parts-manifest.json" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
const manifest = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
assert.equal(manifest.artifactType, 'application/vnd.codex-unleashed.cargo-target.v2');
const groups = manifest.layers.map(layer => layer.annotations['io.holdmyspot.cargo.group']);
const steps = groups.filter(group => !group.startsWith('pkg-'));
assert.ok(steps.length <= 2, 'one build step must share an archive across its executable and unhashed outputs, plus metadata');
// Each package forms one group, named by its fingerprints' package name, whatever its number of units.
assert.equal(groups.length - steps.length, 32, 'each package must have its own archive');
assert.ok(groups.includes('pkg-dependency_31'), 'a package group must be named by its package');
JS
  bash "$cache" push-partial "$repository" "$tag" "$fixture/source target" rust-v0.164.0 > "$fixture/unchanged.log"
  grep -q 'transferred_bytes=0 ' "$fixture/unchanged.log"
  printf 'updated dependency report' > "$release/codex.d"
  node - "$release/codex.d" <<'JS'
const fs = require('node:fs');
const timestamp = new Date(1700000001123);
fs.utimesSync(process.argv[2], timestamp, timestamp);
JS
  bash "$cache" push-partial "$repository" "$tag" "$fixture/source target" rust-v0.164.0 > "$fixture/dependency-report.log"
  oras manifest fetch "$repository:$tag$storage_suffix-partial" > "$fixture/dependency-report-manifest.json"
  node - "$fixture/parts-manifest.json" "$fixture/dependency-report-manifest.json" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
const before = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
const after = JSON.parse(fs.readFileSync(process.argv[3], 'utf8'));
// Return the digest of the layer whose cache-group annotation equals name.
// The fixture requires that group to exist; a missing group raises TypeError.
const groupDigest = (manifest, name) => manifest.layers.find(layer => layer.annotations['io.holdmyspot.cargo.group'] === name).digest;
assert.equal(groupDigest(after, 'bootstrap'), groupDigest(before, 'bootstrap'), 'dependency-report changes must reuse the compiled output archive');
assert.notEqual(groupDigest(after, 'metadata'), groupDigest(before, 'metadata'), 'updated dependency reports must still be saved');
JS
fi
set +e
bash "$cache" pull "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
result=$?
set -e
test "$result" = 3
bash "$cache" pull-partial "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
cmp "$release/deps/libfixture.rlib" "$fixture/restored target/$target/release/deps/libfixture.rlib"
cmp "$release/codex" "$fixture/restored target/$target/release/codex"

# Model credential and configuration files kept outside the release job's target tree.
mkdir -p "$fixture/cargo home" "$fixture/registry config" "$fixture/workspace"
printf 'inert Cargo credential fixture\n' > "$fixture/cargo home/credentials.toml"
printf 'inert registry configuration fixture\n' > "$fixture/registry config/config.json"
printf 'inert workspace configuration fixture\n' > "$fixture/workspace/config.toml"

bash "$cache" push "$repository" "$tag" "$fixture/source target" rust-v0.164.0
verified_target="$fixture/verified target"
bash "$cache" pull "$repository" "$tag" "$verified_target" rust-v0.164.0
cmp "$release/codex" "$verified_target/$target/release/codex"
restored_sentinels="$(find "$verified_target" \
  \( -name credentials.toml -o -name config.json -o -name config.toml \) -print)"
if [[ -n "$restored_sentinels" ]]; then
  printf 'Cache restored sibling credential or configuration fixtures:\n%s\n' "$restored_sentinels" >&2
  exit 1
fi
printf 'PASS: restored executable without sibling credential or configuration fixtures\n'
bash "$cache" pull "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
restored="$fixture/restored target/$target/release"
cmp "$release/deps/libfixture.rlib" "$restored/deps/libfixture.rlib"
cmp "$release/codex.d" "$restored/codex.d"
node - "$release/deps/libfixture.rlib" "$restored/deps/libfixture.rlib" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
const original = fs.statSync(process.argv[2], { bigint: true }).mtimeNs;
const restored = fs.statSync(process.argv[3], { bigint: true }).mtimeNs;
assert.notEqual(original % 1000000000n, 0n, 'fixture must exercise a fractional timestamp');
assert.equal(restored, original, 'cache round trip must preserve the exact modification timestamp');
JS
cmp "$release/deps/codex-fixture" "$restored/deps/codex-fixture"
cmp "$release/codex" "$restored/codex"
node - "$restored/deps/codex-fixture" "$restored/codex" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
assert.equal(fs.statSync(process.argv[2], {bigint: true}).ino,
             fs.statSync(process.argv[3], {bigint: true}).ino, 'restore must preserve executable hardlinks');
JS

printf partial-update > "$release/deps/libfixture.rlib"
bash "$cache" push-partial "$repository" "$tag" "$fixture/source target" rust-v0.164.0
bash "$cache" pull "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
test "$(cat "$restored/deps/libfixture.rlib")" = dependency
bash "$cache" pull-partial "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
test "$(cat "$restored/deps/libfixture.rlib")" = partial-update

changed_identity="$(printf changed-fixture-inputs | sha256sum | cut -d ' ' -f 1)"
set +e
bash "$cache" pull "$repository" "cargo-v3-$target-$changed_identity" "$fixture/restored target" rust-v0.164.0
result=$?
set -e
test "$result" = 3

seed_tag="cargo-seed-v2-$target-$identity"
next_tag="cargo-v3-$target-$changed_identity"
bash "$cache" push-partial "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 "$seed_tag"
set +e
bash "$cache" pull "$repository" "$seed_tag" "$fixture/restored target" rust-v0.164.0
result=$?
set -e
test "$result" = 3
bash "$cache" pull-partial "$repository" "$seed_tag" "$fixture/restored target" rust-v0.164.0
test "$(cat "$restored/deps/libfixture.rlib")" = partial-update
test "$(oras resolve "$repository:$next_tag$storage_suffix-partial")" = "$(oras resolve "$repository:$seed_tag$storage_suffix-partial")"

printf verified-seed > "$release/deps/libfixture.rlib"
bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 "$seed_tag"
seed_digest="$(oras resolve "$repository:$seed_tag$storage_suffix")"
test "$(oras resolve "$repository:$next_tag$storage_suffix")" = "$seed_digest"
seed_release_identity="$(printf '%s' "$next_tag$storage_suffix" | sha256sum | cut -d ' ' -f 1)"
test "$(oras resolve "$repository:cargo-release-$seed_release_identity-rust-v0.164.0")" = "$seed_digest"

printf newer-partial > "$release/deps/libfixture.rlib"
bash "$cache" push-partial "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 "$seed_tag"
test "$(oras resolve "$repository:$seed_tag$storage_suffix")" = "$seed_digest"
bash "$cache" pull "$repository" "$seed_tag" "$fixture/restored target" rust-v0.164.0
test "$(cat "$restored/deps/libfixture.rlib")" = verified-seed
bash "$cache" pull-partial "$repository" "$seed_tag" "$fixture/restored target" rust-v0.164.0
test "$(cat "$restored/deps/libfixture.rlib")" = newer-partial

for invalid_seed_tag in '' "cargo-seed-v2-aarch64-unknown-linux-musl-$identity" "$tag"; do
  set +e
  bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 "$invalid_seed_tag"
  result=$?
  set -e
  test "$result" = 2
done
test "$(oras resolve "$repository:$seed_tag$storage_suffix")" = "$seed_digest"

set +e
CODEX_TEST_ORAS_FAIL_RESOLVE=1 bash "$cache" pull "$repository" "$tag" "$fixture/restored target" rust-v0.164.0
result=$?
set -e
test "$result" = 42
if [[ "${CARGO_CACHE_PARTS:-}" == 1 ]]; then
  oras manifest fetch "$repository:$next_tag$storage_suffix-partial" > "$fixture/before-change.json"
  python3 - "$release/deps/libfixture.rlib" <<'PY'
import os
from pathlib import Path
import sys
path = Path(sys.argv[1])
status = path.stat()
path.write_bytes(b'altered-state')
assert path.stat().st_size == status.st_size
os.utime(path, ns=(status.st_atime_ns, status.st_mtime_ns))
PY
  bash "$cache" push-partial "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0
  oras manifest fetch "$repository:$next_tag$storage_suffix-partial" > "$fixture/after-change.json"
  node - "$fixture/before-change.json" "$fixture/after-change.json" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
// Read a fixture manifest and return its layer descriptors; read/JSON errors propagate.
const layers = path => JSON.parse(fs.readFileSync(path, 'utf8')).layers;
const previous = new Map(layers(process.argv[2]).map(layer => [layer.annotations['io.holdmyspot.cargo.group'], layer.digest]));
let changed = 0;
for (const layer of layers(process.argv[3])) {
  const group = layer.annotations['io.holdmyspot.cargo.group'];
  if (group === 'bootstrap') {
    assert.notEqual(layer.digest, previous.get(group), 'same-size, same-mtime content changes require a new archive');
    changed++;
  } else {
    assert.equal(layer.digest, previous.get(group), 'unaffected groups must retain their existing blobs');
  }
}
assert.equal(changed, 1);
JS
  rm -- "$release/deps/libfixture.rlib"
  bash "$cache" push-partial "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0
  bash "$cache" pull-partial "$repository" "$next_tag" "$fixture/restored after deletion" rust-v0.164.0
  test ! -e "$fixture/restored after deletion/$target/release/deps/libfixture.rlib"

  oras manifest fetch "$repository:$next_tag$storage_suffix-partial" > "$fixture/before-step.json"
  printf next-step > "$release/deps/libnext_step.rlib"
  CARGO_CACHE_STAGE=codex-app-server bash "$cache" push-partial "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0
  oras manifest fetch "$repository:$next_tag$storage_suffix-partial" > "$fixture/after-step.json"
  node - "$fixture/before-step.json" "$fixture/after-step.json" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
// Read a fixture manifest and return its layer descriptors; read/JSON errors propagate.
const layers = path => JSON.parse(fs.readFileSync(path, 'utf8')).layers;
const before = new Map(layers(process.argv[2]).map(layer => [layer.annotations['io.holdmyspot.cargo.group'], layer.digest]));
const after = new Map(layers(process.argv[3]).map(layer => [layer.annotations['io.holdmyspot.cargo.group'], layer.digest]));
assert.equal([...after.keys()].filter(group => !group.startsWith('pkg-')).length, 3, 'two build steps need two output archives and metadata');
assert.equal(after.get('bootstrap'), before.get('bootstrap'), 'new step must reuse earlier output archive');
assert.ok(after.has('codex-app-server'));
JS
  bash "$cache" pull-partial "$repository" "$next_tag" "$fixture/restored next step" rust-v0.164.0
  cmp "$release/deps/libnext_step.rlib" "$fixture/restored next step/$target/release/deps/libnext_step.rlib"
  CARGO_CACHE_STAGE=final bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/final-save.log"
  grep 'cache_transfer operation=push' "$fixture/final-save.log"
  grep -q 'transferred_bytes=0 ' "$fixture/final-save.log"

  mv "$fixture/restored next step" "$fixture/moved target"
  CARGO_CACHE_STAGE=final bash "$cache" push-partial "$repository" "$next_tag" "$fixture/moved target" rust-v0.164.0 > "$fixture/moved-save.log"
  grep -q 'transferred_bytes=0 ' "$fixture/moved-save.log"

  printf updated-next-step > "$release/deps/libnext_step.rlib"
  CARGO_CACHE_STAGE=final bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/updated-final.log"
  CARGO_CACHE_STAGE=final bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/repeated-final.log"
  grep 'cache_transfer operation=push' "$fixture/repeated-final.log"
  grep -q 'transferred_bytes=0 ' "$fixture/repeated-final.log"

  CARGO_CACHE_STAGE=final bash "$cache" push-partial "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/verified-to-partial.log"
  grep 'cache_transfer operation=push' "$fixture/verified-to-partial.log"
  grep -q 'transferred_bytes=0 ' "$fixture/verified-to-partial.log"

  CARGO_CACHE_STAGE=final bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0 "$seed_tag" > "$fixture/seed-publication.log"
  migrated_identity="$(printf migrated-wrapper | sha256sum | cut -d ' ' -f 1)"
  migrated_tag="cargo-v3-$target-$migrated_identity"
  CARGO_CACHE_STAGE=final bash "$cache" push-partial "$repository" "$migrated_tag" "$fixture/source target" rust-v0.164.0 "$seed_tag" > "$fixture/seed-reuse.log"
  grep 'cache_transfer operation=push' "$fixture/seed-reuse.log"
  grep -q 'transferred_bytes=0 ' "$fixture/seed-reuse.log"

  fallback_identity="$(printf old-parts-fixture | sha256sum | cut -d ' ' -f 1)"
  fallback_tag="cargo-v3-$target-$fallback_identity"
  oras tag "$repository:$next_tag$storage_suffix" "$fallback_tag-parts-v1"
  bash "$cache" pull "$repository" "$fallback_tag" "$fixture/old parts restored" rust-v0.164.0
  cmp "$release/deps/libnext_step.rlib" "$fixture/old parts restored/$target/release/deps/libnext_step.rlib"

  legacy_identity="$(printf legacy-fixture | sha256sum | cut -d ' ' -f 1)"
  legacy_tag="cargo-v3-$target-$legacy_identity"
  mkdir -p "$fixture/legacy source"
  printf existing-compiled-output > "$fixture/legacy source/output"
  CARGO_CACHE_PARTS=0 bash "$cache" push "$repository" "$legacy_tag" "$fixture/legacy source" rust-v0.164.0
  bash "$cache" pull "$repository" "$legacy_tag" "$fixture/imported target" rust-v0.164.0
  CARGO_CACHE_STAGE=bwrap bash "$cache" push "$repository" "$legacy_tag" "$fixture/imported target" rust-v0.164.0
  oras manifest fetch "$repository:$legacy_tag$storage_suffix" > "$fixture/imported-manifest.json"
  node - "$fixture/imported-manifest.json" <<'JS'
const assert = require('node:assert/strict');
const fs = require('node:fs');
const groups = JSON.parse(fs.readFileSync(process.argv[2], 'utf8')).layers.map(layer => layer.annotations['io.holdmyspot.cargo.group']);
assert.ok(groups.includes('bootstrap'), 'previously cached outputs must belong to imported state, not the next build step');
JS
  bash "$cache" pull "$repository" "$legacy_tag" "$fixture/imported restored" rust-v0.164.0
  cmp "$fixture/legacy source/output" "$fixture/imported restored/output"

  set +e
  CARGO_CACHE_STAGE=unknown-step bash "$cache" push "$repository" "$next_tag" "$fixture/source target" rust-v0.164.0
  result=$?
  set -e
  test "$result" = 2
fi
# Layered families: always parts under the tag itself; a dependency layer reuses the workspace layer's archives.
layered_digest() { printf '%s' "$1" | sha256sum | cut -d ' ' -f 1; }
ws_tag="cargo-ws-v1-$target-$(layered_digest workspace)"
ws_seed_tag="cargo-ws-v1-$target-$(layered_digest workspace-seed)"
deps_tag="cargo-deps-v1-$target-$(layered_digest dependencies)"
deps_seed_tag="cargo-deps-v1-$target-$(layered_digest dependency-seed)"
layered="$fixture/layered target"
mkdir -p "$layered/$target/ci-test/deps" "$layered/$target/ci-test/.fingerprint/serde-0123456789abcdef" \
  "$layered/$target/ci-test/.fingerprint/codex-core-1111111111111111"
printf serde > "$layered/$target/ci-test/deps/libserde-0123456789abcdef.rlib"
printf fingerprint > "$layered/$target/ci-test/.fingerprint/serde-0123456789abcdef/lib-serde"
printf core > "$layered/$target/ci-test/deps/libcodex_core-1111111111111111.rlib"
printf fingerprint > "$layered/$target/ci-test/.fingerprint/codex-core-1111111111111111/lib-codex_core"
printf 'os=fixture\n' > "$layered/.codex-native-abi"
printf '{"packages":[{"name":"codex-core"}]}' > "$fixture/workspace.json"
export CARGO_CACHE_WORKSPACE_METADATA="$fixture/workspace.json"
bash "$cache" push "$repository" "$ws_tag" "$layered" rust-v0.164.0 "$ws_seed_tag"
test "$(oras resolve "$repository:$ws_tag")" = "$(oras resolve "$repository:$ws_seed_tag")"
CARGO_CACHE_REUSE_TAGS="$ws_tag" bash "$cache" push "$repository" "$deps_tag" "$layered" rust-v0.164.0 "$deps_seed_tag" \
  > "$fixture/dependency-layer.log"
grep 'cache_transfer operation=push' "$fixture/dependency-layer.log"
grep -q 'transferred_bytes=0 ' "$fixture/dependency-layer.log"
bash "$cache" pull "$repository" "$deps_seed_tag" "$fixture/layered dependencies" rust-v0.164.0 \
  > "$fixture/dependency-restore.log"
grep -E '^cache_transfer operation=pull blobs=[0-9]+ bytes=[0-9]+ transferred_bytes=[1-9][0-9]* skipped_blobs=0 seconds=' \
  "$fixture/dependency-restore.log"
cmp "$layered/$target/ci-test/deps/libserde-0123456789abcdef.rlib" \
  "$fixture/layered dependencies/$target/ci-test/deps/libserde-0123456789abcdef.rlib"
cmp "$layered/.codex-native-abi" "$fixture/layered dependencies/.codex-native-abi"
test ! -e "$fixture/layered dependencies/$target/ci-test/deps/libcodex_core-1111111111111111.rlib"
bash "$cache" pull "$repository" "$ws_seed_tag" "$fixture/layered workspace" rust-v0.164.0
cmp "$layered/$target/ci-test/deps/libcodex_core-1111111111111111.rlib" \
  "$fixture/layered workspace/$target/ci-test/deps/libcodex_core-1111111111111111.rlib"
for rejected in "push $ws_tag $deps_seed_tag" "push $ws_tag cargo-seed-v2-$target-$(layered_digest workspace-seed)"; do
  read -r -a words <<< "$rejected"
  set +e
  bash "$cache" "${words[0]}" "$repository" "${words[1]}" "$layered" rust-v0.164.0 "${words[2]}"
  result=$?
  set -e
  test "$result" = 2
done
# A layered tag may carry a -clean or -incremental label, which its seed alias must share, and the release alias that
# retention prunes by is made from the labeled tag.
for label in clean incremental; do
  labeled_ws="$ws_tag-$label"
  labeled_seed="$ws_seed_tag-$label"
  bash "$cache" push "$repository" "$labeled_ws" "$layered" rust-v0.164.0 "$labeled_seed" > "$fixture/label-$label.log"
  grep -q 'cache_result=saved' "$fixture/label-$label.log"
  test "$(oras resolve "$repository:$labeled_ws")" = "$(oras resolve "$repository:$labeled_seed")"
  test "$(oras resolve "$repository:$labeled_ws")" = \
    "$(oras resolve "$repository:cargo-release-$(layered_digest "$labeled_ws")-rust-v0.164.0")"
  bash "$cache" pull "$repository" "$labeled_ws" "$fixture/layered labeled $label" rust-v0.164.0
  cmp "$layered/$target/ci-test/deps/libcodex_core-1111111111111111.rlib" \
    "$fixture/layered labeled $label/$target/ci-test/deps/libcodex_core-1111111111111111.rlib"
  bash "$cache" push-partial "$repository" "$labeled_ws" "$layered" rust-v0.164.0 "$labeled_seed" > /dev/null
  bash "$cache" pull-partial "$repository" "$labeled_ws" "$fixture/layered labeled partial $label" rust-v0.164.0
  test "$(oras resolve "$repository:$labeled_ws-partial")" = \
    "$(oras resolve "$repository:cargo-release-$(layered_digest "$labeled_ws-partial")-rust-v0.164.0")"
done
for rejected in "$ws_tag-clean $ws_seed_tag-incremental" "$ws_tag-incremental $ws_seed_tag" "$ws_tag $ws_seed_tag-clean"; do
  read -r -a words <<< "$rejected"
  set +e
  bash "$cache" push "$repository" "${words[0]}" "$layered" rust-v0.164.0 "${words[1]}" > /dev/null 2>&1
  result=$?
  set -e
  test "$result" = 2 || { printf 'FAIL: pushing %s with seed %s exited %s, not 2\n' "${words[0]}" "${words[1]}" "$result" >&2; false; }
done
# A tag that the label and -partial lengthen past the registry's 128 characters is a failed save, which never fails the build.
long_ws="cargo-ws-v1-aarch64-unknown-linux-musl-a-name-that-is-too-long-for-a-tag-$(layered_digest long)-incremental"
bash "$cache" push-partial "$repository" "$long_ws" "$layered" rust-v0.164.0 > "$fixture/long-tag.log" 2>&1
grep -q 'cache_result=save-failed status=tag-too-long' "$fixture/long-tag.log"
set +e
bash "$cache" pull-partial "$repository" "$ws_tag" "$fixture/layered missing" rust-v0.164.0
result=$?
CARGO_CACHE_WORKSPACE_METADATA='' bash "$cache" push "$repository" "$deps_tag" "$layered" rust-v0.164.0
metadata_result=$?
set -e
test "$result" = 3
test "$metadata_result" = 2
unset CARGO_CACHE_WORKSPACE_METADATA

# The layered orchestration restores the closest layer and saves both layers, uploading nothing twice.
layers="$script_root/cargo-cache-layers.sh"
records="$fixture/records"
mkdir -p "$records"
printf 'rustc fixture\n' > "$records/toolchain"
printf 'Cargo.lock one\n' > "$records/lockfile"
printf 'cargo nextest archive\n' > "$records/selection"
printf 'source one\n' > "$records/source"
derive_state() {
  bash "$layers" keys "$1" "$repository" rust-v0.164.0 orchestrated "$records/toolchain" "$records/lockfile" \
    "$records/selection" "$records/source"
}
state_value() { sed -n "s/^$2=//p" "$1" | tail -n 1; }
derive_state "$fixture/state-cold"
bash "$layers" restore "$fixture/state-cold" "$fixture/orchestrated cold" "cargo-seed-v2-orchestrated-$(layered_digest legacy)"
test "$(state_value "$fixture/state-cold" restored)" = none
test "$(state_value "$fixture/state-cold" restored_label)" = none
test "$(state_value "$fixture/state-cold" build_kind)" = incremental
orchestrated="$fixture/orchestrated target"
mkdir -p "$orchestrated/release/deps" "$orchestrated/release/.fingerprint/serde-0123456789abcdef" \
  "$orchestrated/release/.fingerprint/codex-core-1111111111111111"
printf serde > "$orchestrated/release/deps/libserde-0123456789abcdef.rlib"
printf fingerprint > "$orchestrated/release/.fingerprint/serde-0123456789abcdef/lib-serde"
printf core > "$orchestrated/release/deps/libcodex_core-1111111111111111.rlib"
printf fingerprint > "$orchestrated/release/.fingerprint/codex-core-1111111111111111/lib-codex_core"
printf 'os=fixture\n' > "$orchestrated/.codex-native-abi"
bash "$layers" save "$fixture/state-cold" "$orchestrated" true "$fixture/workspace.json" 2>&1 | tee "$fixture/layers-save.log"
test "$(grep -c 'transferred_bytes=0 ' "$fixture/layers-save.log")" = 1
# A build that found no compiled state started from empty outputs, so its entries are clean, with the release alias that
# retention prunes by.
test "$(state_value "$fixture/state-cold" saved_label)" = clean
cold_tag="$(state_value "$fixture/state-cold" tag)-clean"
test "$(oras resolve "$repository:$cold_tag")" = \
  "$(oras resolve "$repository:cargo-release-$(layered_digest "$cold_tag")-rust-v0.164.0")"
oras resolve "$repository:$(state_value "$fixture/state-cold" deps_tag)-clean" > /dev/null
derive_state "$fixture/state-warm"
bash "$layers" restore "$fixture/state-warm" "$fixture/orchestrated warm"
test "$(state_value "$fixture/state-warm" restored)" = "pull $(state_value "$fixture/state-warm" tag)-clean"
test "$(state_value "$fixture/state-warm" restored_label)" = clean
test "$(state_value "$fixture/state-warm" exact_hit)" = true
test "$(state_value "$fixture/state-warm" restored_kind)" = exact
cmp "$orchestrated/release/deps/libcodex_core-1111111111111111.rlib" \
  "$fixture/orchestrated warm/release/deps/libcodex_core-1111111111111111.rlib"
# grep -q would stop reading at its match, failing the save with SIGPIPE under pipefail.
bash "$layers" save "$fixture/state-warm" "$fixture/orchestrated warm" true "$fixture/workspace.json" \
  > "$fixture/layers-warm-save.log"
grep -q 'nothing to upload' "$fixture/layers-warm-save.log"
printf 'source two\n' > "$records/source"
derive_state "$fixture/state-source"
bash "$layers" restore "$fixture/state-source" "$fixture/orchestrated source"
test "$(state_value "$fixture/state-source" restored)" = "pull $(state_value "$fixture/state-source" seed_tag)-clean"
test "$(state_value "$fixture/state-source" exact_hit)" = false
test "$(state_value "$fixture/state-source" restored_kind)" = seed
test "$(state_value "$fixture/state-source" restored_label)" = clean
# An incremental build that restored the clean seed saves its result as incremental and leaves the clean entry alone.
clean_seed_manifest="$(oras resolve "$repository:$(state_value "$fixture/state-source" seed_tag)-clean")"
bash "$layers" save "$fixture/state-source" "$fixture/orchestrated source" true "$fixture/workspace.json" \
  > "$fixture/layers-incremental-save.log" 2>&1
test "$(state_value "$fixture/state-source" saved_label)" = incremental
test "$(oras resolve "$repository:$(state_value "$fixture/state-source" seed_tag)-clean")" = "$clean_seed_manifest"
source_tag="$(state_value "$fixture/state-source" tag)-incremental"
test "$(oras resolve "$repository:$source_tag")" = \
  "$(oras resolve "$repository:cargo-release-$(layered_digest "$source_tag")-rust-v0.164.0")"
oras resolve "$repository:$(state_value "$fixture/state-source" deps_tag)-incremental" > /dev/null
derive_state "$fixture/state-source-again"
bash "$layers" restore "$fixture/state-source-again" "$fixture/orchestrated source again"
test "$(state_value "$fixture/state-source-again" restored)" = "pull $source_tag"
test "$(state_value "$fixture/state-source-again" restored_label)" = incremental
test "$(state_value "$fixture/state-source-again" exact_hit)" = true
# A clean build restores no compiled outputs even though entries exist, and saves a clean entry beside the incremental
# one without touching it.
incremental_manifest="$(oras resolve "$repository:$source_tag")"
derive_state "$fixture/state-clean"
CARGO_CACHE_BUILD_KIND=clean bash "$layers" restore "$fixture/state-clean" "$fixture/orchestrated clean"
test "$(state_value "$fixture/state-clean" build_kind)" = clean
test "$(state_value "$fixture/state-clean" restored_kind)" = none
test "$(state_value "$fixture/state-clean" restored_label)" = none
test -z "$(ls -A "$fixture/orchestrated clean")"
CARGO_CACHE_BUILD_KIND=clean bash "$layers" save "$fixture/state-clean" "$orchestrated" true "$fixture/workspace.json" \
  > "$fixture/layers-clean-save.log" 2>&1
test "$(state_value "$fixture/state-clean" saved_label)" = clean
oras resolve "$repository:$(state_value "$fixture/state-clean" tag)-clean" > /dev/null
test "$(oras resolve "$repository:$source_tag")" = "$incremental_manifest"
# With both labels present for the exact inputs, an incremental build restores the incremental entry.
derive_state "$fixture/state-both"
bash "$layers" restore "$fixture/state-both" "$fixture/orchestrated both"
test "$(state_value "$fixture/state-both" restored)" = "pull $source_tag"
# An entry saved before labels existed counts as incremental, and wins over a clean entry for the same inputs.
printf 'source three\n' > "$records/source"
derive_state "$fixture/state-unlabeled"
bash "$cache" push "$repository" "$(state_value "$fixture/state-unlabeled" tag)-clean" "$orchestrated" rust-v0.164.0 > /dev/null
bash "$layers" restore "$fixture/state-unlabeled" "$fixture/orchestrated unlabeled clean"
test "$(state_value "$fixture/state-unlabeled" restored_label)" = clean
bash "$cache" push "$repository" "$(state_value "$fixture/state-unlabeled" tag)" "$orchestrated" rust-v0.164.0 > /dev/null
bash "$layers" restore "$fixture/state-unlabeled" "$fixture/orchestrated unlabeled"
test "$(state_value "$fixture/state-unlabeled" restored)" = "pull $(state_value "$fixture/state-unlabeled" tag)"
test "$(state_value "$fixture/state-unlabeled" restored_label)" = incremental
set +e
CARGO_CACHE_BUILD_KIND=bogus bash "$layers" restore "$fixture/state-unlabeled" "$fixture/orchestrated bogus" 2> /dev/null
result=$?
set -e
test "$result" = 2
printf 'source two\n' > "$records/source"
printf 'Cargo.lock two\n' > "$records/lockfile"
derive_state "$fixture/state-lockfile"
bash "$layers" restore "$fixture/state-lockfile" "$fixture/orchestrated lockfile"
test "$(state_value "$fixture/state-lockfile" restored)" = "pull $(state_value "$fixture/state-lockfile" deps_seed_tag)-incremental"
test "$(state_value "$fixture/state-lockfile" restored_kind)" = dependency-seed
test -f "$fixture/orchestrated lockfile/release/deps/libserde-0123456789abcdef.rlib"
test ! -e "$fixture/orchestrated lockfile/release/deps/libcodex_core-1111111111111111.rlib"
# Another build's workspace seed comes before this build's dependency layer.
printf 'cargo build -p another\n' > "$records/selection"
derive_state "$fixture/state-related"
printf 'related_seed_tag=%s\n' "$(state_value "$fixture/state-warm" seed_tag)" >> "$fixture/state-related"
bash "$layers" restore "$fixture/state-related" "$fixture/orchestrated related"
test "$(state_value "$fixture/state-related" restored_kind)" = related
test -f "$fixture/orchestrated related/release/deps/libcodex_core-1111111111111111.rlib"
printf '#!/usr/bin/env bash\nexit 1\n' > "$fixture/incompatible-abi.sh"
CARGO_CACHE_NATIVE_ABI="$fixture/incompatible-abi.sh" CARGO_CACHE_NATIVE_IDENTITY="$fixture/identity" \
  bash "$layers" restore "$fixture/state-warm" "$fixture/orchestrated incompatible"
test "$(state_value "$fixture/state-warm" restored)" = none
test "$(state_value "$fixture/state-warm" restored_kind)" = none
test -z "$(ls -A "$fixture/orchestrated incompatible")"
bash "$layers" save "$fixture/state-lockfile" "$orchestrated" false "$fixture/workspace.json"
# The build restored dependency state, so it started incremental and its partial is labeled so.
bash "$cache" pull-partial "$repository" "$(state_value "$fixture/state-lockfile" tag)-incremental" "$fixture/orchestrated partial" \
  rust-v0.164.0
set +e
bash "$cache" pull "$repository" "$(state_value "$fixture/state-lockfile" deps_tag)-incremental" "$fixture/orchestrated no deps" \
  rust-v0.164.0
result=$?
set -e
test "$result" = 3

# Asserts that a log holds a pattern; a log that lacks it is printed, because the log is redirected from the run's output.
expect_log() {
  if ! grep -q -- "$1" "$2"; then
    printf 'FAIL: %s does not contain %s:\n' "$2" "$1" >&2
    cat -- "$2" >&2
    return 1
  fi
}

# A registry that refuses writes for a passing reason (the rate limit that failed run 46950277721) costs a pause, not the
# save, and one that refuses them for good costs the save, not the build.
rate_tag="cargo-v3-$target-$(printf rate-limited | sha256sum | cut -d ' ' -f 1)"
export CODEX_TEST_ORAS_REFUSE_FILE="$fixture/refusals"
export CODEX_TEST_ORAS_REFUSE_MESSAGE='Error from destination registry for "ghcr.io/example/cache@sha256:04a5": toomanyrequests: retry-after: 11.609017ms, allowed: 2000/minute'
if [[ "${CARGO_CACHE_PARTS:-}" != 1 ]]; then
  # The Bash retry's waits are scaled to zero; the parts transfer's retry is tested in Java with an injected pause.
  export CARGO_CACHE_RETRY_BASE_SECONDS=0
fi
printf 1 > "$CODEX_TEST_ORAS_REFUSE_FILE"
: > "$CODEX_TEST_ORAS_REFUSE_FILE.attempts"
bash "$cache" push-partial "$repository" "$rate_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/rate-limited.log" 2>&1
expect_log 'refused for a transient reason' "$fixture/rate-limited.log"
expect_log 'cache_result=saved' "$fixture/rate-limited.log"
test "$(cat "$CODEX_TEST_ORAS_REFUSE_FILE")" = 0
test "$(wc -l < "$CODEX_TEST_ORAS_REFUSE_FILE.attempts")" -ge 2
bash "$cache" pull-partial "$repository" "$rate_tag" "$fixture/rate-limited restored" rust-v0.164.0
cmp "$release/codex" "$fixture/rate-limited restored/$target/release/codex"
# GHCR answers some pushes with "unknown: unknown error" (run 47482731896's macOS arm workspace layer), which a repeat cures.
export CODEX_TEST_ORAS_REFUSE_MESSAGE='Error from destination registry for "ghcr.io/example/cache@sha256:04a5": unknown: unknown error'
unknown_tag="cargo-v3-$target-$(printf unknown-error | sha256sum | cut -d ' ' -f 1)"
printf 1 > "$CODEX_TEST_ORAS_REFUSE_FILE"
: > "$CODEX_TEST_ORAS_REFUSE_FILE.attempts"
bash "$cache" push-partial "$repository" "$unknown_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/unknown.log" 2>&1
expect_log 'refused for a transient reason' "$fixture/unknown.log"
expect_log 'cache_result=saved' "$fixture/unknown.log"
unset CARGO_CACHE_RETRY_BASE_SECONDS

if [[ "${CARGO_CACHE_PARTS:-}" != 1 ]]; then
  # A registry that never recovers is asked five times and then the save is given up without failing the build.
  export CARGO_CACHE_RETRY_BASE_SECONDS=0
  persistent_tag="cargo-v3-$target-$(printf persistently-limited | sha256sum | cut -d ' ' -f 1)"
  printf 1000 > "$CODEX_TEST_ORAS_REFUSE_FILE"
  : > "$CODEX_TEST_ORAS_REFUSE_FILE.attempts"
  bash "$cache" push "$repository" "$persistent_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/persistent.log" 2>&1
  expect_log 'cache_result=save-failed' "$fixture/persistent.log"
  test "$(wc -l < "$CODEX_TEST_ORAS_REFUSE_FILE.attempts" | tr -d ' ')" = 5
  unset CARGO_CACHE_RETRY_BASE_SECONDS
fi

# A refusal that no wait cures is not repeated, and a save that fails does not fail the build.
denied_tag="cargo-v3-$target-$(printf denied | sha256sum | cut -d ' ' -f 1)"
export CODEX_TEST_ORAS_REFUSE_MESSAGE='denied: permission_denied: write_package'
printf 1000 > "$CODEX_TEST_ORAS_REFUSE_FILE"
: > "$CODEX_TEST_ORAS_REFUSE_FILE.attempts"
bash "$cache" push-partial "$repository" "$denied_tag" "$fixture/source target" rust-v0.164.0 > "$fixture/denied.log" 2>&1
expect_log '::warning::Saving the compiled cache' "$fixture/denied.log"
expect_log 'cache_result=save-failed' "$fixture/denied.log"
expect_log 'cache_transfer_seconds=' "$fixture/denied.log"
test "$(wc -l < "$CODEX_TEST_ORAS_REFUSE_FILE.attempts" | tr -d ' ')" = 1
set +e
bash "$cache" pull-partial "$repository" "$denied_tag" "$fixture/denied restored" rust-v0.164.0
result=$?
set -e
test "$result" = 3 || { printf 'FAIL: pulling a save that was denied exited %s, not 3\n' "$result" >&2; false; }
unset CODEX_TEST_ORAS_REFUSE_FILE CODEX_TEST_ORAS_REFUSE_MESSAGE

# Cargo's download state repeats a rate-limited call and never fails the build.
home_root="$fixture/home cache"
mkdir -p "$home_root/codex-rs" "$home_root/cargo home/registry/cache"
printf lock-one > "$home_root/codex-rs/Cargo.lock"
printf crate > "$home_root/cargo home/registry/cache/crate-1.0.crate"
# A git checkout whose files are new, as a fresh clone leaves them.
mkdir -p "$home_root/cargo home/git/checkouts/repo-1/abc/src"
printf source > "$home_root/cargo home/git/checkouts/repo-1/abc/src/lib.rs"
# Runs the Cargo home script with tracing into the log named by the first argument, and prints the log if the script fails.
home_cache() {
  local log="$1"
  shift
  CARGO_CACHE_REPOSITORY="$repository" CODEX_REPO_ROOT="$home_root" CARGO_HOME="$home_root/cargo home" \
    RUNNER_OS=Linux RUNNER_ARCH=X64 bash -x "$script_root/ghcr-cargo-home-cache.sh" "$@" > "$log" 2>&1 || {
    printf 'FAIL: ghcr-cargo-home-cache.sh %s exited %s:\n' "$*" "$?" >&2
    cat -- "$log" >&2
    return 1
  }
}
export CARGO_CACHE_RETRY_BASE_SECONDS=0
export CODEX_TEST_ORAS_REFUSE_FILE="$fixture/home-refusals"
export CODEX_TEST_ORAS_REFUSE_MESSAGE='Error from destination registry: toomanyrequests: retry-after: 11.609017ms, allowed: 2000/minute'
printf 1 > "$CODEX_TEST_ORAS_REFUSE_FILE"
: > "$CODEX_TEST_ORAS_REFUSE_FILE.attempts"
home_cache "$fixture/home-save.log" save
expect_log 'refused for a transient reason' "$fixture/home-save.log"
expect_log 'cargo_home_cache=saved' "$fixture/home-save.log"
rm -rf -- "$home_root/cargo home/registry" "$home_root/cargo home/git"
home_cache "$fixture/home-restore.log" restore
expect_log 'cargo_home_cache=hit' "$fixture/home-restore.log"
test "$(cat "$home_root/cargo home/git/checkouts/repo-1/abc/src/lib.rs")" = source ||
  { printf 'FAIL: the restored git checkout file differs\n' >&2; false; }
test "$(cat "$home_root/cargo home/registry/cache/crate-1.0.crate")" = crate ||
  { printf 'FAIL: the restored crate differs\n' >&2; cat -- "$fixture/home-restore.log" >&2; false; }
printf lock-two > "$home_root/codex-rs/Cargo.lock"
rm -f -- "$RUNNER_TEMP/cargo-home-cache.lock-digest"
# A changed Cargo.lock restores nothing. Restoring the entry of another lock file made each save carry every earlier
# source forward, until the restored Cargo home filled the Windows runner's system disk (release run 52104408129).
rm -rf -- "$home_root/cargo home/registry" "$home_root/cargo home/git"
home_cache "$fixture/home-changed-lock.log" restore
expect_log 'cargo_home_cache=miss' "$fixture/home-changed-lock.log"
test ! -e "$home_root/cargo home/git/checkouts" ||
  { printf 'FAIL: a changed Cargo.lock restored the sources of an earlier one\n' >&2; false; }
mkdir -p "$home_root/cargo home/registry/cache"
printf crate > "$home_root/cargo home/registry/cache/crate-2.0.crate"
rm -f -- "$RUNNER_TEMP/cargo-home-cache.lock-digest"
export CODEX_TEST_ORAS_REFUSE_MESSAGE='denied: permission_denied: write_package'
printf 1000 > "$CODEX_TEST_ORAS_REFUSE_FILE"
home_cache "$fixture/home-denied.log" save
expect_log 'Cargo home cache save failed' "$fixture/home-denied.log"
unset CARGO_CACHE_RETRY_BASE_SECONDS CODEX_TEST_ORAS_REFUSE_FILE CODEX_TEST_ORAS_REFUSE_MESSAGE

# A checkout path with a backslash, as on Windows, still yields a key that is a valid registry tag (GNU sha256sum prints
# a backslash before the digest when the file name given to it contains one).
slash_root="$fixture/back\\slash"
mkdir -p "$slash_root/codex-rs"
printf lock-three > "$slash_root/codex-rs/Cargo.lock"
rm -f -- "$RUNNER_TEMP/cargo-home-cache.lock-digest"
CARGO_CACHE_REPOSITORY="$repository" CODEX_REPO_ROOT="$slash_root" CARGO_HOME="$fixture/slash-home" \
  RUNNER_OS=Windows RUNNER_ARCH=X64 bash "$script_root/ghcr-cargo-home-cache.sh" restore > "$fixture/slash-restore.log" 2>&1
expect_log "cargo_home_cache=miss exact=cargo-home-v3-windows-x64-$(printf lock-three | sha256sum | cut -d ' ' -f 1)$" \
  "$fixture/slash-restore.log"

printf 'PASS: archive bytes/timestamps/links, executable retention, compatible aliases, release association, successful/partial isolation, invalid alias rejection, changed-input miss, transport failure propagation, write retries and a non-fatal failed save, layered families, layered orchestration\n'
