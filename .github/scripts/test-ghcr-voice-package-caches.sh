#!/usr/bin/env bash
# Checks ghcr-voice-runtime-cache.sh and ghcr-package-archives-cache.sh through a real ORAS executable using an owned local
# OCI layout: miss, save, exact hit, a changed input, a corrupt entry and an existing entry.
# CODEX_TEST_ORAS names the real ORAS executable and TMPDIR owns test storage. The fixture is removed on exit.
set -euo pipefail

: "${CODEX_TEST_ORAS:?Set CODEX_TEST_ORAS to the real ORAS executable}"
: "${TMPDIR:?Set TMPDIR to owned test storage}"
script_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
fixture="$(mktemp -d "$TMPDIR/ghcr-voice-package-test.XXXXXX")"
trap 'rm -rf -- "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/temporary"
export RUNNER_TEMP="$fixture/temporary" RUNNER_OS=Linux RUNNER_ARCH=X64 ImageOS=ubuntu24
export CODEX_TEST_ORAS CARGO_CACHE_RETRY_BASE_SECONDS=0
cat > "$fixture/bin/oras" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
operation="$1"
shift
exec "$CODEX_TEST_ORAS" "$operation" --oci-layout "$@"
WRAPPER
chmod +x "$fixture/bin/oras"
export PATH="$fixture/bin:$PATH"
export CARGO_CACHE_REPOSITORY="$fixture/registry"
"$CODEX_TEST_ORAS" push --oci-layout "$CARGO_CACHE_REPOSITORY:seed" --artifact-type application/vnd.codex.cache-test.v1

fail() {
  printf 'FAIL: %s\n' "$1" >&2
  exit 1
}
status_of() {
  local status=0
  "$@" > "$fixture/out.txt" 2>&1 || status=$?
  printf '%s' "$status"
}
expect() {
  # expect <status> <output pattern> <command...>
  local want="$1" pattern="$2" got
  shift 2
  got="$(status_of "$@")"
  [[ "$got" == "$want" ]] || { cat "$fixture/out.txt" >&2; fail "status $got, wanted $want: $*"; }
  grep -q -- "$pattern" "$fixture/out.txt" || { cat "$fixture/out.txt" >&2; fail "no '$pattern' in the output of: $*"; }
}

# ---- the voice runtime cache
voice="$script_root/ghcr-voice-runtime-cache.sh"
target=x86_64-unknown-linux-musl
commit=0123456789abcdef0123456789abcdef01234567
result="$fixture/voice-build-$target"
make_result() {
  mkdir -p "$1/release/runtime" "$1/verification" "$1/evidence"
  printf helper > "$1/release/codex-voice-host"
  printf test > "$1/verification/packaged-runtime-test-bin"
  printf '{"source_commit": "%s", "app_target": "%s"}\n' "$commit" "$target" > "$1/evidence/release_files.json"
  printf 'native voice producer complete\n' > "$1/completed"
}
expect 3 'voice_runtime_cache=miss' bash "$voice" restore "$target" "$commit" "$result"
make_result "$result"
expect 0 'voice_runtime_cache=saved' bash "$voice" save "$target" "$commit" "$result"
expect 0 'voice_runtime_cache=present' bash "$voice" save "$target" "$commit" "$result"
rm -rf -- "$result"
expect 0 'voice_runtime_cache=hit' bash "$voice" restore "$target" "$commit" "$result"
[[ "$(cat "$result/release/codex-voice-host")" == helper && -f "$result/completed" ]] || fail 'restored voice files differ'
expect 3 'reason=result-exists' bash "$voice" restore "$target" "$commit" "$result"
other=fedcba9876543210fedcba9876543210fedcba98
rm -rf -- "$result"
expect 3 'voice_runtime_cache=miss' bash "$voice" restore "$target" "$other" "$result"
[[ ! -e "$result" ]] || fail 'a miss left a result directory'
expect 3 'voice_runtime_cache=miss' env RUNNER_ARCH=ARM64 bash "$voice" restore "$target" "$commit" "$result"
# An entry that is not a completed result for the key's commit is refused and removed.
bad="$fixture/bad-result"
make_result "$bad"
rm -f -- "$bad/completed"
expect 0 'was not cached' bash "$voice" save "$target" "$other" "$bad"
expect 2 'usage' bash "$voice" restore "$target" not-a-commit "$result"

# ---- the package archives cache
archives="$script_root/ghcr-package-archives-cache.sh"
package_root="$RUNNER_TEMP"
metadata="$fixture/metadata"
dist="$fixture/dist"
mkdir -p "$metadata/licenses" "$dist"
printf legal > "$metadata/LICENSE.md"
printf licence > "$metadata/licenses/a"
for variant in codex codex-app-server; do
  mkdir -p "$package_root/$variant-package-$target/bin"
  printf '{}' > "$package_root/$variant-package-$target/codex-package.json"
  printf 'binary of %s' "$variant" > "$package_root/$variant-package-$target/bin/codex"
  ln -s bin/codex "$package_root/$variant-package-$target/link"
done
# A stand-in for the tooling launcher: it stages one legal file, as package-license stage does.
cat > "$fixture/tooling.sh" <<'TOOLING'
#!/usr/bin/env bash
set -euo pipefail
[[ "$1 $2" == "package-license stage" ]] || exit 9
shift 2
while (($#)); do
  if [[ "$1" == --package-dir ]]; then mkdir -p "$2/codex-resources/legal" && printf staged > "$2/codex-resources/legal/LICENSE.md"; fi
  shift
done
TOOLING
export CODEX_TOOLING="$fixture/tooling.sh"
restore_args=("$target" "$package_root" "$metadata" "$dist" "$commit" tooling-tree-1 "$fixture/upstream")
expect 3 'package_archives_cache=miss' bash "$archives" restore "${restore_args[@]}"
[[ -s "$package_root/package-archives-cache-key" ]] || fail 'restore wrote no key'
[[ -z "$(ls "$dist")" ]] || fail 'a miss wrote archives'
expect 0 'were not cached' bash "$archives" save "$target" "$package_root" "$dist"
for variant in codex codex-app-server; do
  for suffix in tar.gz tar.zst; do printf '%s %s' "$variant" "$suffix" > "$dist/$variant-package-$target.$suffix"; done
  # Finalization stages the legal documents into the package directory after the key is computed.
  mkdir -p "$package_root/$variant-package-$target/codex-resources/legal"
  printf staged > "$package_root/$variant-package-$target/codex-resources/legal/LICENSE.md"
done
expect 0 'package_archives_cache=saved' bash "$archives" save "$target" "$package_root" "$dist"
expect 0 'package_archives_cache=present' bash "$archives" save "$target" "$package_root" "$dist"
saved_key="$(cat "$package_root/package-archives-cache-key")"
rm -rf -- "${dist:?}"/* "${package_root:?}"/*-package-"$target"/codex-resources
expect 0 'package_archives_cache=hit' bash "$archives" restore "${restore_args[@]}"
[[ "$(cat "$package_root/package-archives-cache-key")" == "$saved_key" ]] || fail 'the key changed between jobs'
[[ "$(cat "$dist/codex-package-$target.tar.zst")" == 'codex tar.zst' ]] || fail 'restored archive differs'
[[ -f "$package_root/codex-app-server-package-$target/codex-resources/legal/LICENSE.md" ]] || fail 'a hit did not stage the legal documents'
# A change to any input is a miss with another key.
expect 3 'package_archives_cache=miss' bash "$archives" restore "$target" "$package_root" "$metadata" "$dist" "$other" tooling-tree-1 "$fixture/upstream"
expect 3 'package_archives_cache=miss' bash "$archives" restore "$target" "$package_root" "$metadata" "$dist" "$commit" tooling-tree-2 "$fixture/upstream"
printf changed > "$metadata/licenses/a"
expect 3 'package_archives_cache=miss' bash "$archives" restore "${restore_args[@]}"
printf licence > "$metadata/licenses/a"
printf "binary of codex, rebuilt" > "$package_root/codex-app-server-package-$target/bin/codex"
expect 3 'package_archives_cache=miss' bash "$archives" restore "${restore_args[@]}"
printf '%s\n' 'ghcr-voice-package-caches tests passed'
