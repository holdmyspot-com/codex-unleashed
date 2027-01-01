#!/usr/bin/env bash
# Starts upstream's Docker remote test environment, with its exec-server run by an unprivileged user.
#
# Usage: start-remote-test-environment.sh <upstream checkout> <codex executable> <container name> <environment file>
#
# Mirrors upstream's rust-ci-full-nextest-platform.yml: the codex executable runs `codex exec-server` in a privileged
# Ubuntu container. Tests run in the remote environment when their shell sources the environment file first.
#
# Environment:
#   CARGO_TARGET_DIR  Cargo's target directory. The codex executable is copied to its debug directory.
#   RUNNER_TEMP       Directory that receives the docker and cargo wrappers, which must outlive this script.
# Side effects: starts a container with the given name, replacing one of that name, and writes the environment file.
# Exit status: 0 once the exec-server accepts connections, nonzero otherwise.
set -euo pipefail

upstream="$1"
codex="$2"
container="$3"
environment_file="$4"
port=31987

mkdir -p "${CARGO_TARGET_DIR:?}/debug"
cp "$codex" "$CARGO_TARGET_DIR/debug/codex"
chmod +x "$CARGO_TARGET_DIR/debug/codex"

# The codex executable is already built, so a cargo wrapper answers the build that upstream's script runs.
shim="${RUNNER_TEMP:?}/prebuilt-codex-shim"
mkdir -p "$shim"
printf '%s\n' '#!/usr/bin/env bash' \
  "if [[ \"\$*\" == 'build -p codex-cli --bin codex' ]]; then exit 0; fi" \
  "exec '$(command -v cargo)' \"\$@\"" > "$shim/cargo"
chmod +x "$shim/cargo"

# Tests that run a command in the local environment use the working directory the remote environment names,
# /tmp/codex-core-test-cwd-<id>. With a private container /tmp that directory exists only in the container, so the
# host's chdir fails with ENOENT ("Failed to create unified exec process: No such file or directory"). Sharing /tmp
# lets both sides see it. Upstream's script has no hook for extra docker arguments, so a docker wrapper adds the mount.
real_docker="$(command -v docker)"
printf '%s\n' '#!/usr/bin/env bash' \
  "if [[ \"\${1:-}\" == run ]]; then shift; exec '$real_docker' run -v /tmp:/tmp \"\$@\"; fi" \
  "exec '$real_docker' \"\$@\"" > "$shim/docker"
chmod +x "$shim/docker"

# The exec-server runs as uid 1001 (below), but the tests prepare their directories with `docker exec`, which runs as
# root and leaves directories that the server cannot write into ("bwrap: Can't mkdir ...: Permission denied"). During
# the test run, a docker wrapper makes `docker exec` run as uid 1001 unless the caller names a user. The setup here
# does not use it, so useradd and chown still run as root.
exec_shim="$RUNNER_TEMP/docker-exec-user-shim"
mkdir -p "$exec_shim"
printf '%s\n' '#!/usr/bin/env bash' \
  "if [[ \"\${1:-}\" == exec ]]; then shift; case \" \$* \" in *' -u '*|*' --user'*) exec '$real_docker' exec \"\$@\" ;; esac; exec '$real_docker' exec -u 1001:1001 \"\$@\"; fi" \
  "exec '$real_docker' \"\$@\"" > "$exec_shim/docker"
chmod +x "$exec_shim/docker"

original_path="$PATH"
export CODEX_TEST_REMOTE_ENV_CONTAINER_NAME="$container"
export PATH="$shim:$PATH"
# shellcheck source=/dev/null
source "$upstream/scripts/test-remote-env.sh"
export PATH="$original_path"
{
  printf 'export CODEX_TEST_ENVIRONMENT=%q\n' "${CODEX_TEST_ENVIRONMENT}"
  printf 'export CODEX_TEST_REMOTE_ENV=%q\n' "${CODEX_TEST_REMOTE_ENV}"
  printf 'export CODEX_TEST_REMOTE_ENV_CONTAINER_NAME=%q\n' "${CODEX_TEST_REMOTE_ENV_CONTAINER_NAME}"
  printf 'export CODEX_TEST_REMOTE_EXEC_SERVER_URL=%q\n' "${CODEX_TEST_REMOTE_EXEC_SERVER_URL}"
  printf 'export PATH=%s:%s\n' "$exec_shim" "\$PATH"
} > "$environment_file"

# Upstream's script starts the exec-server as root. The sandbox helper refuses a PATH bwrap that the current user can
# modify, so as root every command that needs the system bubblewrap panics with "bubblewrap is unavailable" (no
# bundled copy sits next to the container's codex). Running the server as an unprivileged user keeps /usr/bin/bwrap
# host-protected, as on a real installation.
docker exec "$container" sh -c 'useradd -m -u 1001 -s /bin/bash codex && chown -R codex /tmp/codex-remote-env && pkill -x codex || true'
sleep 2
docker exec -d "$container" su codex -c "cd /tmp/codex-remote-env && nohup ./codex exec-server --listen ws://0.0.0.0:$port > exec-server.stdout 2>&1"
for _ in $(seq 1 30); do
  docker exec "$container" bash -c "exec 3<>/dev/tcp/127.0.0.1/$port" 2>/dev/null && break
  sleep 1
done
docker exec "$container" bash -c "exec 3<>/dev/tcp/127.0.0.1/$port"
docker exec "$container" sh -c 'ps -o user,pid,cmd -C codex | cut -c1-100'
