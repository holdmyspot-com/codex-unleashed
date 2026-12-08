#!/usr/bin/env bash
set -euo pipefail

# Runs a Cargo command after giving the V8 binding file back the modification time that the compiled-state restore prepared.
#
# The restore gives an unchanged binding file (RUSTY_V8_SRC_BINDING_PATH) its recorded time, so that Cargo finds the v8 crate's
# build script up to date. Upstream's build action then downloads the same file again, which gives it the time of the download;
# Cargo sees a file newer than the last build and recompiles v8 and every crate that depends on it. A workflow step cannot sit
# between the action's download and its Cargo commands, but CODEX_PACKAGE_BUILD_LIMITER names a script that the action runs
# before each Cargo command as `bash <script> cargo ...`, so this is that script.
#
# usage: keep-v8-binding-time.sh COMMAND [ARGUMENT...]
# Environment:
#   RUSTY_V8_SRC_BINDING_PATH         the binding file; when unset, the command runs unchanged
#   CODEX_V8_BINDING_PREPARED         a copy of the file made with its time (cp -p) right after the restore; when it is
#                                     absent, the command runs unchanged
#   CODEX_INNER_BUILD_LIMITER         a Bash script that the command then runs as the arguments of, such as
#                                     run-memory-limited.sh; when unset, the command runs directly
# The file's time is restored only when its content is byte for byte the prepared copy's; a changed binding keeps the time of
# its download, so Cargo rebuilds what depends on it.
# Exit status: the command's; 2 for a usage error.
if [[ $# == 0 ]]; then
  printf 'usage: %s COMMAND [ARGUMENT...]\n' "$0" >&2
  exit 2
fi
binding="${RUSTY_V8_SRC_BINDING_PATH:-}"
prepared="${CODEX_V8_BINDING_PREPARED:-}"
if [[ -n "$binding" && -n "$prepared" ]]; then
  if command -v cygpath > /dev/null 2>&1; then
    binding="$(cygpath -u "$binding")"
    prepared="$(cygpath -u "$prepared")"
  fi
  if [[ -f "$binding" && -f "$prepared" ]]; then
    if cmp -s -- "$binding" "$prepared"; then
      touch -r "$prepared" "$binding"
      printf 'V8 binding unchanged since the restore; its modification time is restored.\n'
    else
      printf 'V8 binding differs from the restored one; Cargo will rebuild what depends on it.\n'
    fi
  fi
fi
if [[ -n "${CODEX_INNER_BUILD_LIMITER:-}" ]]; then
  exec bash "$CODEX_INNER_BUILD_LIMITER" "$@"
fi
exec "$@"
