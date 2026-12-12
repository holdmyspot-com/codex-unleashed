#!/usr/bin/env bash
# Provide the native voice libraries that voice-host links on a hosted macOS x86_64 runner, built by upstream's own recipe
# from its pinned source archives (third_party/voice/build_native.py), as the Linux test job does. Homebrew publishes no
# Intel bottles for the current macos-15-intel image, so installing GStreamer from it compiles about ninety formulae and
# exceeds the job's time limit.
#
#   macos-native-voice.sh provide   Restore the prefix from the registry cache, or build it and cache it; then publish it
#                                   to the shard jobs beside the nextest archive and export the build environment.
#   macos-native-voice.sh install   Unpack the prefix that the archive job published and export the build environment.
#
# The cache entry is keyed on everything that the build reads: the contents of third_party/voice (the recipe, its patches
# and the pinned source manifest), the target, the deployment target, the runner's architecture and image, and the C
# compiler and CMake versions. Nothing else invalidates it, so it is rebuilt only when one of those changes.
#
# Environment: GITHUB_WORKSPACE (the upstream checkout), RUNNER_TEMP, RUNNER_OS, RUNNER_ARCH, GITHUB_ENV, TARGET, and for
# provide a logged-in oras and CARGO_CACHE_REPOSITORY. ImageOS is used when the image sets it. PATH must provide Homebrew's
# brew when pkg-config is missing.
# Output: the cache outcome (voice_native_cache=hit|miss|saved|present) and the installed library versions.
# Exit nonzero when the build fails or pkg-config does not report the libraries. A registry failure is a cache miss, and a
# failed save is a warning, never a failure of the job.
set -euo pipefail

deployment_target=14.0
native="$RUNNER_TEMP/baseline-test-native"
build="$native/build"
prefix="$build/prefix"
published="$RUNNER_TEMP/nextest-archive/native-prefix.tar.zst"
archive_tar=tar
if command -v gtar > /dev/null 2>&1; then archive_tar=gtar; fi

# Retry a registry command a few times, since GHCR answers transiently with rate limits and server errors.
oras_retry() {
  local attempt
  for attempt in 1 2 3 4 5; do
    if "$@"; then return 0; fi
    if ((attempt == 5)); then return 1; fi
    sleep $((attempt * 10))
  done
}

# Export the pkg-config and dynamic-loader paths of the prefix to the job's later steps, and check the libraries.
export_environment() {
  local pkg_config_path="$prefix/lib/pkgconfig:$prefix/share/pkgconfig"
  # voice-host's tests load the plugins from <runtime>/plugins on macOS, where upstream's staging step puts them. The recipe
  # installs them in lib/gstreamer-1.0, so the prefix gets a link to that directory.
  ln -sfn lib/gstreamer-1.0 "$prefix/plugins"
  PKG_CONFIG_PATH="$pkg_config_path" pkg-config --modversion gstreamer-1.0 gstreamer-app-1.0 gstreamer-audio-1.0
  {
    printf 'PKG_CONFIG_PATH=%s\n' "$pkg_config_path"
    printf 'DYLD_FALLBACK_LIBRARY_PATH=%s\n' "$prefix/lib"
    printf 'CODEX_TEST_VOICE_RUNTIME=%s\n' "$prefix"
  } >> "$GITHUB_ENV"
}

# Print the cache tag for the inputs of this build.
cache_tag() {
  local digest
  digest="$(cd "$GITHUB_WORKSPACE/third_party/voice" && find . -type f ! -name '*.pyc' -print0 | LC_ALL=C sort -z |
    xargs -0 shasum -a 256 | shasum -a 256 | cut -c1-40)"
  local toolchain
  toolchain="$({ cc --version | head -n 1; cmake --version | head -n 1; } | shasum -a 256 | cut -c1-12)"
  printf 'voice-native-macos-v1-%s-%s-%s-%s-%s' "$(printf '%s' "$RUNNER_ARCH" | tr '[:upper:]' '[:lower:]')" \
    "$(printf '%s' "${ImageOS:-unknown}" | tr -c 'a-zA-Z0-9\n' '-' | tr '[:upper:]' '[:lower:]')" \
    "$deployment_target" "$toolchain" "$digest"
}

# Build the prefix with upstream's recipe from its pinned source archives.
build_prefix() {
  local archives="$native/archives"
  mkdir -p "$archives" "$RUNNER_TEMP/baseline-macos-nextest-evidence"
  (cd "$GITHUB_WORKSPACE" && jq -r '.sources[] | [.url, .archive, .sha256] | @tsv' third_party/voice/sources.json) \
    > "$native/sources.tsv"
  while IFS=$'\t' read -r url archive digest; do
    curl --fail --location --retry 3 --retry-all-errors --output "$archives/$archive" "$url"
    printf '%s  %s\n' "$digest" "$archives/$archive" | shasum -a 256 -c -
  done < "$native/sources.tsv"
  (cd "$GITHUB_WORKSPACE" && MACOSX_DEPLOYMENT_TARGET="$deployment_target" python3 third_party/voice/build_native.py \
    --archives "$archives" \
    --output "$build" \
    --cc "$(command -v cc)" --cxx "$(command -v c++)" \
    --cmake "$(command -v cmake)" --make /usr/bin/make \
    --pkg-config "$(command -v pkg-config)" --shell /bin/bash \
    --target "$TARGET" --deployment-target "$deployment_target") \
    2>&1 | tee "$RUNNER_TEMP/baseline-macos-nextest-evidence/native-voice-build.log"
  cp "$build/built.json" "$RUNNER_TEMP/baseline-macos-nextest-evidence/native-voice-built.json"
}

provide() {
  : "${TARGET:?}" "${CARGO_CACHE_REPOSITORY:?}"
  command -v pkg-config > /dev/null 2>&1 || brew install pkgconf
  local tag started="$SECONDS" digest=""
  tag="$(cache_tag)"
  # The exit trap runs after this function returns, so the directory is a global that the trap can still read.
  work="$(mktemp -d "$RUNNER_TEMP/voice-native-cache.XXXXXX")"
  trap 'rm -rf -- "$work"' EXIT
  mkdir -p "$native" "$(dirname "$published")"
  # A missing entry makes resolve fail, which is an ordinary miss, so it is not retried.
  digest="$(oras resolve "$CARGO_CACHE_REPOSITORY:$tag" 2> /dev/null)" || digest=""
  if [[ -n "$digest" ]] && (cd "$work" && oras_retry oras pull "$CARGO_CACHE_REPOSITORY@$digest" --output .) &&
    mkdir -p "$build" && "$archive_tar" --zstd -xf "$work/voice-native.tar.zst" -C "$build" && [[ -d "$prefix" ]]; then
    printf 'voice_native_cache=hit tag=%s digest=%s seconds=%s\n' "$tag" "$digest" "$((SECONDS - started))"
  else
    printf 'voice_native_cache=miss tag=%s\n' "$tag"
    rm -rf -- "$build"
    build_prefix
    "$archive_tar" --format=pax --zstd -cf "$work/voice-native.tar.zst" -C "$build" .
    if (cd "$work" && oras_retry oras push "$CARGO_CACHE_REPOSITORY:$tag" \
      --artifact-type application/vnd.codex-unleashed.voice-native.v1 \
      'voice-native.tar.zst:application/vnd.codex-unleashed.voice-native.tar+zstd'); then
      printf 'voice_native_cache=saved tag=%s seconds=%s\n' "$tag" "$((SECONDS - started))"
    else
      printf '::warning::Saving the native voice libraries failed; the next job builds them again.\n'
    fi
  fi
  "$archive_tar" --format=pax --zstd -cf "$published" -C "$build" .
  export_environment
}

install() {
  : "${TARGET:?}"
  command -v pkg-config > /dev/null 2>&1 || brew install pkgconf
  mkdir -p "$build"
  "$archive_tar" --zstd -xf "$published" -C "$build"
  rm -f -- "$published"
  export_environment
}

case "${1:-}" in
  provide) provide ;;
  install) install ;;
  *)
    echo "usage: macos-native-voice.sh provide | install" >&2
    exit 2
    ;;
esac
