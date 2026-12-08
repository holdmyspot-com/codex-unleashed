#!/usr/bin/env bash
# Run a command detached from the workflow step that starts it, so later steps overlap with it, and collect its result in
# a later step of the same job.
#
#   background-task.sh start NAME COMMAND [ARGUMENT...]   Launch COMMAND and return at once.
#   background-task.sh join NAME                          Wait for the task, print its output and exit with its status.
#
# RUNNER_TEMP owns the task's files: $RUNNER_TEMP/background-tasks/NAME holds the command's combined output (output.log),
# the start and finish times in epoch seconds, and the exit status (status), which appears only after the command ends.
# BACKGROUND_TASK_TIMEOUT_SECONDS bounds how long join waits (default 3600). BACKGROUND_TASK_POLL_SECONDS is the delay
# between checks for the status (default 1).
# Exit nonzero when the task was not started, did not finish within the timeout, or its command failed.
set -euo pipefail

# Print the directory that holds the files of a task.
# Arguments:
#   $1 - the task name
# Environment:
#   RUNNER_TEMP - the job-owned temporary directory that contains every task directory
# Output:
#   the task directory path
task_directory() {
  printf '%s/background-tasks/%s\n' "$RUNNER_TEMP" "$1"
}

# Launch a command detached from the calling step, with its input closed and its output kept in the task directory.
# Arguments:
#   $1 - the task name, which names the task directory and may be started once per job
#   $2... - the command and its arguments
# Environment:
#   RUNNER_TEMP - the job-owned temporary directory that receives the task directory
# Side effects:
#   Creates the task directory and a detached process that records the command's status when it ends.
# Errors:
#   Fails when the task name is already in use.
start_task() {
  local name=$1
  shift
  local directory
  directory="$(task_directory "$name")"
  if [[ -e "$directory" ]]; then
    echo "::error::Background task $name was already started in this job" >&2
    return 1
  fi
  mkdir -p "$directory"
  date +%s > "$directory/started"
  (
    set +e
    "$@" > "$directory/output.log" 2>&1 < /dev/null
    status=$?
    date +%s > "$directory/finished"
    printf '%s\n' "$status" > "$directory/status.partial"
    mv "$directory/status.partial" "$directory/status"
  ) > /dev/null 2>&1 < /dev/null &
  disown
  echo "Background task $name started: $*"
}

# Wait for a task, print its output and report whether its command succeeded.
# Arguments:
#   $1 - the task name that start_task received
# Environment:
#   RUNNER_TEMP - the job-owned temporary directory that contains the task directory
#   BACKGROUND_TASK_TIMEOUT_SECONDS - the longest wait before the task counts as lost, default 3600
#   BACKGROUND_TASK_POLL_SECONDS - the delay between checks, default 1
# Output:
#   how long the task ran and how long this call waited, then the task's output
# Exit status:
#   the task's status, or 1 when the task was never started or did not finish within the timeout
join_task() {
  local name=$1
  local directory waited_from now status
  directory="$(task_directory "$name")"
  if [[ ! -f "$directory/started" ]]; then
    echo "::error::Background task $name was never started in this job" >&2
    return 1
  fi
  waited_from="$(date +%s)"
  while [[ ! -f "$directory/status" ]]; do
    now="$(date +%s)"
    if (( now - waited_from > ${BACKGROUND_TASK_TIMEOUT_SECONDS:-3600} )); then
      echo "::error::Background task $name did not finish within ${BACKGROUND_TASK_TIMEOUT_SECONDS:-3600} seconds" >&2
      cat "$directory/output.log" 2>/dev/null || true
      return 1
    fi
    sleep "${BACKGROUND_TASK_POLL_SECONDS:-1}"
  done
  now="$(date +%s)"
  status="$(< "$directory/status")"
  echo "Background task $name ran $(( $(< "$directory/finished") - $(< "$directory/started") )) seconds and exited with status $status; this step waited $(( now - waited_from )) seconds"
  cat "$directory/output.log"
  return "$status"
}

# Dispatch the command-line operation.
# Arguments:
#   $1 - start or join
#   $2... - the arguments of that operation
# Exit status:
#   the operation's status, or 2 for a usage error
main() {
  case "${1:-}" in
    start)
      if (( $# < 3 )); then
        echo "usage: background-task.sh start NAME COMMAND [ARGUMENT...]" >&2
        return 2
      fi
      shift
      start_task "$@"
      ;;
    join)
      if (( $# != 2 )); then
        echo "usage: background-task.sh join NAME" >&2
        return 2
      fi
      join_task "$2"
      ;;
    *)
      echo "usage: background-task.sh start NAME COMMAND [ARGUMENT...] | join NAME" >&2
      return 2
      ;;
  esac
}

main "$@"
