# Project Evidence Directories

## Design Goals

- Locate retained output for each delegated or background task in its owning session.

## Guidance

Keep each delegated or background task's evidence under a separate child of `${CAT_TEMP}`. When starting a background
command whose result someone will read later, send its logs, captured outputs and result to that directory.

Before stopping a background task, confirm that this session started it and that it is no longer needed. A task list
can also show tasks that a running subagent started, so match the task's ID or command to one this session launched;
if it belongs to a subagent, ask that subagent instead of stopping it. Never judge a task stale from its output
file's timestamp alone: those timestamps are in local time, which can differ from the UTC times in CI and logs, and a
quiet output file can belong to a wait that is still in progress.
