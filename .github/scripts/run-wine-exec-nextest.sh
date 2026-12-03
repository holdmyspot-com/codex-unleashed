#!/usr/bin/env bash
# Runs nextest inside the environment that wine-exec-test-runner prepares.
#
# wine-exec-test-runner starts a Windows exec-server under Wine, sets CODEX_TEST_ENVIRONMENT=wine-exec and
# CODEX_TEST_REMOTE_EXEC_SERVER_URL, and then runs the program that CODEX_WINE_EXEC_TEST_BINARY names. Upstream names
# a libtest binary there. This repository names this script, so one Wine exec-server serves a whole nextest run, as
# one Docker exec-server serves the remote lane of baseline-linux-tests.yml.
#
# usage: CODEX_WINE_EXEC_TEST_BINARY=run-wine-exec-nextest.sh WINE_EXEC_NEXTEST_ARGS_FILE=<file> wine-exec-test-runner
# The file holds one `cargo nextest run` argument per line. The script exits with nextest's status.
set -euo pipefail

: "${WINE_EXEC_NEXTEST_ARGS_FILE:?names the file of nextest arguments, one per line}"
test "${CODEX_TEST_ENVIRONMENT:-}" = wine-exec
: "${CODEX_TEST_REMOTE_EXEC_SERVER_URL:?is set by wine-exec-test-runner}"

mapfile -t arguments < "$WINE_EXEC_NEXTEST_ARGS_FILE"
exec cargo-nextest nextest run "${arguments[@]}"
