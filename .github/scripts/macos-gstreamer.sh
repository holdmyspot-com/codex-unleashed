#!/usr/bin/env bash
# Provide the GStreamer development libraries that voice-host links on a hosted macOS runner, installing them in the
# background so the steps between start and finish overlap with the install.
#
#   macos-gstreamer.sh start    Begin the Homebrew install and return at once.
#   macos-gstreamer.sh finish   Wait for the install, verify the libraries and export PKG_CONFIG_PATH to later steps.
#
# RUNNER_TEMP owns the background task (see background-task.sh). GITHUB_ENV receives PKG_CONFIG_PATH at finish. PATH must
# provide Homebrew's brew and, after the install, pkg-config.
# Exit nonzero when the install fails or pkg-config does not report the libraries. PKG_CONFIG_PATH is exported only after
# both succeed.
set -euo pipefail
script_directory="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
background_task="$script_directory/background-task.sh"
if [[ ! -f "$background_task" ]]; then
  echo "macos-gstreamer.sh requires $background_task" >&2
  exit 1
fi
task_name=gstreamer

# Begin installing pkgconf and the GStreamer libraries without waiting for the install.
# Side effects:
#   Starts the background task that runs brew install.
start_install() {
  bash "$background_task" start "$task_name" brew install pkgconf gstreamer gst-plugins-base
}

# Wait for the install, verify the libraries and export their pkg-config search path.
# Environment:
#   GITHUB_ENV - the file that receives PKG_CONFIG_PATH for the job's later steps
# Output:
#   the install's output and the installed GStreamer versions
# Side effects:
#   Appends PKG_CONFIG_PATH to GITHUB_ENV.
# Exit status:
#   nonzero when the install failed or a library is missing
finish_install() {
  local prefix
  bash "$background_task" join "$task_name"
  pkg-config --modversion gstreamer-1.0 gstreamer-app-1.0 gstreamer-audio-1.0
  prefix="$(brew --prefix)"
  printf 'PKG_CONFIG_PATH=%s\n' "$prefix/lib/pkgconfig:$prefix/share/pkgconfig" >> "$GITHUB_ENV"
}

case "${1:-}" in
  start) start_install ;;
  finish) finish_install ;;
  *)
    echo "usage: macos-gstreamer.sh start | finish" >&2
    exit 2
    ;;
esac
