#!/usr/bin/env bash
# Build the maintained tooling runtime and append its launcher paths to GITHUB_ENV.
# TOOLING_ROOT names the checkout containing tooling/cli/pom.xml. RUNNER_TEMP owns
# the codex-tooling build, Maven cache and temporary directories. RUNNER_OS selects
# Windows path conversion. PATH must provide Maven, Bash and, on Windows, cygpath;
# the caller must select the JDK before invoking this script.
# Exit nonzero on a build, path conversion or missing-launcher failure. Build and
# cache directories remain under RUNNER_TEMP; launcher exports are appended only
# after the build and path conversion succeed.
# Maven runs through maven-retry.sh, which retries an artifact-resolution failure with -U and a new empty repository.
# TOOLING_RUNTIME_RESTORED=true says the caller restored the runtime from a cache; the script then skips Maven when the
# restored runtime carries its completion marker and launcher, and otherwise discards the restore and builds.
set -euo pipefail
root="$RUNNER_TEMP/codex-tooling"
tooling_root="$TOOLING_ROOT"
if [[ "$RUNNER_OS" == Windows ]]; then
  tooling_root="$(cygpath -u "$tooling_root")"
fi
launcher="$root/build/runtime/bin/codex-tooling"
mkdir -p "$root/build" "$root/tmp"
restored_runtime_is_complete=false
if [[ "${TOOLING_RUNTIME_RESTORED:-false}" == true && -f "$root/build/runtime/.complete" && -f "$launcher" ]]; then
  restored_runtime_is_complete=true
fi
if [[ "$restored_runtime_is_complete" == true ]]; then
  echo "Tooling runtime: restored from cache; Maven build skipped"
else
  if [[ "${TOOLING_RUNTIME_RESTORED:-false}" == true ]]; then
    echo "::warning::The restored tooling runtime is incomplete; building it instead"
  fi
  rm -rf -- "$root/build"
  mkdir -p "$root/build"
  export TMPDIR="$root/tmp" TMP="$root/tmp" TEMP="$root/tmp"
  bash "$(dirname "${BASH_SOURCE[0]}")/maven-retry.sh" "$root/maven" -q -f "$tooling_root/tooling/cli/pom.xml" -Pruntime -DskipTests \
    "-Dtooling.build.directory=$root/build" \
    "-Djava.io.tmpdir=$root/tmp" package
fi
bash_path="$(command -v bash)"
test -f "$launcher"
if [[ "$RUNNER_OS" == Windows ]]; then
  launcher="$(cygpath -w "$launcher")"
  bash_path="$(cygpath -w "$bash_path")"
  root="$(cygpath -w "$root")"
fi
{
  printf 'CODEX_TOOLING=%s\n' "$launcher"
  printf 'CODEX_TOOLING_BASH=%s\n' "$bash_path"
  printf 'CODEX_TOOLING_ROOT=%s\n' "$root"
} >> "$GITHUB_ENV"
