# Remote Runners

When about to dispatch, claim, connect to, or run commands on a remote runner over SSH or Upterm, including a retained
CI worker under test or diagnosis, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/common/remote-runner-ssh.md`.

When a failure reproduces only on a remote runner and its cause is still unknown after one failed run, such as a hang,
a stall, a crash, or a question about a process's state, dispatch the rerun with a retained debug session (the release
workflow's `public_key` input) and inspect the live worker. Do not dispatch another unattended run that only adds
logging. A dispatch takes over an hour; a live session answers each question in seconds and keeps the worker for the
next question.

Do not leave a remote run going that no longer serves a decision. When a result makes a dispatched run unnecessary,
such as a smaller prefix that already answers the question, a run superseded by a newer dispatch, or a run for a
branch or input you have abandoned, cancel it at once with `gh run cancel` and stop any background wait on it. Before
dispatching, list the runs you still have in progress and cancel those that the new dispatch makes redundant. Name the
runs you cancelled in the next report.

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

Reuse the built test archive and dispatch the variants of one question together. When a question needs several runs of an unchanged tree (an observed run and a control run, or a repeat to see whether a failure recurs), build the test archive once and pass its run id as `archive_run_id` to every later run, so each takes about 25 minutes instead of 45 to 110, and dispatch all the variants in one step. Put a debug key in at most one of them; the others are the control. A holding debug joiner runs one script that creates the readiness file, starts the sampler and stays running until the tests end, because a second script after the first lets the runner's shell log the session out as idle.

Check a dispatch before you send it, and check the world before you blame the code. A run that fails for a wrong input
costs as much as one that tests something. Before every dispatch of a workflow:
- build the patch list from `patches/README.md`, never by hand;
- check each `package` name against `cargo metadata`, and confirm the selected tests do not need a binary from a
  package you left out (a test that looks up `codex` needs `codex-cli`);
- pass a debug key only with a joiner started for it, and never to a live or scheduled release;
- use a fresh dispatch, not a rerun of failed jobs, when the earlier attempt did not produce the restart inputs the
  rerun reads;
- reuse the archive (`archive_run_id`) whenever the tree is unchanged.
Put the checks in one script (`dispatch.sh` under the temp directory) and dispatch through it, so each dispatch gets
them. When a run fails before any test ran, look for another workflow or job that ran in the same minutes before you
read logs: a failure to reach github.com or another host (a `curl` or `git` connect error) is an outage, not a finding.
Wait a few minutes and dispatch again, once.

Prove on this machine whatever it can run, and send only the rest to CI. A Linux failure that reproduces here is faster
to diagnose here, with the real binary and the debugger, than through any CI loop. Use CI for what only CI can show:
Windows, the runner image, the full release workflows.

Ask one run several questions. When two variants share a build (a red variant and a green variant of the same test),
dispatch them as one run with several selections, or as dispatches that share an archive, so the build runs once.

Keep the evidence of a failure that you cannot reproduce. When a step fails and its cause is not in the job log,
make the workflow upload the build logs as an artifact on failure (after a probe run proves the change), so the next
failure leaves its cause behind and does not need a debug connection.
