#!/usr/bin/env bash
set -euo pipefail

# Tests keep-v8-binding-time.sh: an unchanged binding regains its prepared time, a changed one keeps its new time, the inner
# limiter wraps the command, and a missing configuration runs the command as it is.
script="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/keep-v8-binding-time.sh"
root="$(mktemp -d "${TMPDIR:-/tmp}/test-keep-v8-binding-time.XXXXXX")"
trap 'rm -rf -- "$root"' EXIT
failures=0
check() {
  if [[ "$2" != "$3" ]]; then
    printf 'FAIL %s: expected [%s], got [%s]\n' "$1" "$2" "$3" >&2
    failures=$((failures + 1))
  else
    printf 'ok   %s\n' "$1"
  fi
}
mtime() { stat -c %Y -- "$1" 2> /dev/null || stat -f %m -- "$1"; }

printf 'binding\n' > "$root/binding.rs"
touch -d '2001-01-01 00:00:00' "$root/binding.rs"
cp -p "$root/binding.rs" "$root/prepared.rs"
old="$(mtime "$root/prepared.rs")"

printf 'binding\n' > "$root/binding.rs"
RUSTY_V8_SRC_BINDING_PATH="$root/binding.rs" CODEX_V8_BINDING_PREPARED="$root/prepared.rs" \
  bash "$script" true > /dev/null
check 'unchanged binding regains the prepared time' "$old" "$(mtime "$root/binding.rs")"

printf 'other\n' > "$root/binding.rs"
fresh="$(mtime "$root/binding.rs")"
RUSTY_V8_SRC_BINDING_PATH="$root/binding.rs" CODEX_V8_BINDING_PREPARED="$root/prepared.rs" \
  bash "$script" true > /dev/null
check 'changed binding keeps its own time' "$fresh" "$(mtime "$root/binding.rs")"

printf 'binding\n' > "$root/binding.rs"
fresh="$(mtime "$root/binding.rs")"
RUSTY_V8_SRC_BINDING_PATH="$root/binding.rs" bash "$script" true > /dev/null
check 'no prepared copy leaves the time' "$fresh" "$(mtime "$root/binding.rs")"
CODEX_V8_BINDING_PREPARED="$root/prepared.rs" bash "$script" true > /dev/null
check 'no binding path leaves the time' "$fresh" "$(mtime "$root/binding.rs")"

cat > "$root/inner.sh" <<'INNER'
#!/usr/bin/env bash
printf '%s\n' "$*" > "$INNER_LOG"
exec "$@"
INNER
INNER_LOG="$root/inner.log" CODEX_INNER_BUILD_LIMITER="$root/inner.sh" bash "$script" printf '%s' hello > /dev/null
check 'inner limiter receives the command' 'printf %s hello' "$(cat "$root/inner.log")"

status=0
bash "$script" bash -c 'exit 41' > /dev/null || status=$?
check 'the command status is returned' 41 "$status"
status=0
bash "$script" > /dev/null 2>&1 || status=$?
check 'no command is a usage error' 2 "$status"

((failures == 0)) || exit 1
