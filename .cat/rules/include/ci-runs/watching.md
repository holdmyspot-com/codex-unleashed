# Watching Runs

## Design Goals

- Start on each failure of a long run when it happens, not when the run ends.
- Report a run's progress and result from what its steps and tests show.

## Guidance

Watch a running dry run or build through its debug session, and start on every problem when you notice it. The job
logs are unavailable through the API until the job ends, so waiting for the run to finish delays each diagnosis by
the whole build. Dispatch every long dry run, draft rehearsal and diagnostic run with the debug and package public keys, and keep a
joiner running for every worker that waits for a client, so no worker times out waiting for the readiness file. Never
give a debug key to a live release or a scheduled run: a production release workflow must not open a debug connection,
and the release workflow must keep refusing the key inputs for a run that publishes. A
joiner that stops, such as at the end of a session, makes those workers fail, so restart it before it can matter.
While the run is going, read the job's step list from the API for the running step and its duration, and read the
live output files on the worker (a build's stdout and stderr logs, the test output, the process list) through the
session. When a step fails, a build stalls, or output shows an error, open the worker at once, diagnose the failure
there, and begin the fix. Do not wait for the remaining jobs. A failed job's worker stays available through the
session, so read the failing command's own logs there before the run ends. Keep the other jobs running when they still
serve a decision.

Do not wait for a long run to finish before working on its failures. While a dry run or any other multi-hour run is in
progress, poll the jobs and their steps (`gh api .../actions/runs/<id>/jobs`) from a background wait and start
diagnosing each failure as soon as its job fails: a job's log is available the moment that job completes, long before
the run does, and a failing shard usually finishes first. Read the failure, group it by cause, and start the live-runner
investigation or the targeted fix run for it in parallel with the rest of the dry run, instead of collecting failures
until the end. A job's log is not readable while the job runs (the log API answers 404 until the job completes), so to
watch a long build or test step as it happens, dispatch it with a debug connection (`public_key`) and read the step's
output on the runner. When a workflow that a dry run calls has no such input, add one that passes through from the
dry run's own inputs, so that the next dry run can be observed the same way.

Include the debug connection in every dispatch of a dry run, rehearsal, package run or any other run that takes more
than a few minutes, before the run starts: pass `debug_public_key` (gates) and `package_public_key` (package builds)
with a fresh key kept under `.cat/temp/`. A run's inputs are fixed at dispatch, and a rerun of failed jobs reuses
them, so a run dispatched without the key can never be watched, and neither can its reruns. Do not dispatch without the
key and plan to add it later, and do not describe a run as monitored when only a completion wait is polling it. A
`wait-until` check reports state, and the jobs API lists each step's status, but neither shows what a running step is
doing. Before saying a run is progressing, name the step it is in and how a client can read that step's output now; if
the run has no debug connection, say so and say that it cannot be read until the job ends. Release the connection when
the run, and every rerun of it, ends: send `EXIT`, shred the key and cancel any runner still held. Keep the private key
until then, because a rerun of failed jobs reuses the original public key and waits for the same client.

Joining a debug shard is not enough: the shard fails after ten minutes unless the client also creates
`client-ready` in the job's `$RUNNER_TEMP` (the Linux, Windows and macOS test jobs wait for that file; confirm the
path on the runner). Create it as soon as the session opens, and join every debug shard of the run (Linux, Windows x64,
Windows arm64), because each one that no client readies fails its job and the run's gate.

Poll GitHub only through `wait-until`, never with a loop of your own, and never at an interval shorter than 30 seconds
(its default); give `--interval` a longer value when the state changes slowly. Keep the number of requests small. Poll a
whole run with one check command: a single `gh api repos/<owner>/<repo>/actions/runs/<id>/jobs` call lists every job and
its steps, so one check per interval covers all the jobs, and one check command can read several runs at once. Give
`--interval` a value that matches how fast the state changes: 120 seconds or more for a build that takes about ninety
minutes, and the default 30 seconds only for a short run. Do not poll a job's log while it runs (the log API answers 404
until the job ends) and do not write `sleep` loops around a runner's log or a run's status; a `wait-until` check that
reads the state and exits 0, 1 or 75 replaces them, and its deadline stops a wait that would otherwise never end.

Judge a test run by its test results, never by job colors. Read each shard's nextest summary and the failing-test list,
because a green job can hide failing tests, and name the run link and the counts when recording a pass.
