# Dispatching Runs

## Design Goals

- Verify changes to the repository's CI tooling locally before dispatching the workflow that uses it.
- Keep a full release rehearsal for confirming a candidate whose known failures already pass, not for diagnosing
	individual tests.
- Run only what proves a stated claim, and leave no run holding runners once its result cannot count.
- Keep on the remote, besides the default branch, only temporary branches that a run still needs.

## Guidance

Before running a workflow, write down the claim it must prove (for example "this hunk compiles on Windows arm64", "the
queue applies", "the formatter accepts this file", "no test fails on the frozen queue on any platform"). Then choose the
smallest run that proves exactly that claim and run only that: the apply-check for "applies", the format or lint job for
a format or lint fix, a test filter on the one platform a fixture fix is for, a stress run of the one test for a flaky
test. A run that does more than the claim needs is wasted runner time, and macOS queueing alone can take hours. Do not
dispatch a workflow without a named claim, and do not rerun jobs that the claim does not depend on. When a rerun
is needed, rerun only the failed jobs or the affected platform.

Iterate with targeted runs. Run the full suite on every platform (Linux, Windows x64 and arm64, macOS arm64 and x86_64,
package `--workspace`) once, when the queue is frozen, to prove "no test fails on this queue", because only a full run
shows how patches interact across platforms. After that, change the queue only to fix a failure, and prove each fix
with the targeted run of what it touched, then rerun the full suite on only the affected platform, not on all of them.
Do not restart the full suite for a formatting change, a comment, a re-anchor of an unchanged patch, or a README or
CHANGELOG edit; the apply-check proves those.

The full-suite run is the dry run of `upstream-auto-release.yml` (`dry_run=true`, `upstream_tag` set to the port's
release), dispatched on a candidate branch that holds the frozen queue. It applies the queue and runs every gate (the
nextest suites on all platforms, the lints and the release build) and publishes nothing, so do not also run the baseline
suites separately for the same claim. Run the baseline suites alone only to prove a narrower claim during iteration.

Treat a delegated change as unverified until its report lists the local checks it ran and their totals, such as the
tooling Maven suite with CI's profile, each changed script's test, actionlint and the blob-size check. Before pushing
or dispatching on a delegated change, confirm those results; if a check is missing, run it or send the work back.

Workflow inputs that control whether a run uses its caches default to using them. When dispatching a focused run,
state whether it starts cold or from cache and why: start cold only when cold behavior is what the run tests, such as
a build's peak memory or a clean-build cache entry, and pass the cache input explicitly either way.

Before pushing a new CI verification branch, run the repository's blob-size check against the current remote default
branch and the exact commit to be pushed. The check covers all newly reachable commits, including inherited versions
of files. If it fails, resolve the offending history before dispatching verification.

For a change that applies to multiple platforms, develop and run the focused check first on the platform that can
exercise the changed behavior with the shortest expected time to a result. Account for queue time, setup, build
cache state and test duration. Iterate there until the focused check passes, then roll the verified change out to
the other affected platforms and run their required checks, in parallel where runner capacity allows. If the failure
depends on an OS, architecture or runner condition, choose the fastest platform that reproduces it. Independent work
can continue while the first platform's check runs.

Before dispatching a full release rehearsal or any workflow that runs every test job:

- Confirm that every failure seen in the previous rehearsal now passes in a focused run, a failed-job rerun, or a local
	test run. Use a focused workflow that runs one package, test binary or test name; add one for a platform that lacks
	it instead of using a full rehearsal to test a single fix.
- For a draft rehearsal, pass `dry_run=true`.
- When a workflow copies scripts into a staging directory one by one, run each staged test script locally from a copy
	of that staging directory, so a script it calls that was not copied fails before dispatch.
- Before the first rehearsal of a new upstream release or patch set, surface every load-sensitive failure at once
	instead of one per rehearsal: run the full suite test-only from compiled archives two or three times per platform,
	in parallel, and fix what fails together. GitHub runs at most 5 macOS jobs at once, so on macOS run those repeats
	one after another, or split across no more jobs than the macOS runners left free by other runs.

Before dispatching or overlapping runs, count the macOS jobs each one needs. The account runs at most 5 at once, and
jobs beyond that queue behind each other, so an overlapped macOS run can delay the rehearsal it was meant to speed up.
Plan macOS work so that runs that must finish first get the runners first, and do not count queue time as parallelism.

When a rehearsal job fails for a reason outside the change, such as a runner or shell crash before the step prints
output, rerun only the failed jobs in that run, if the gate accepts a later attempt, instead of dispatching a new
rehearsal.

Do not wait on one run before starting work that only depends on it passing. Once a fix is pushed, dispatch the next
rehearsal while the fix's focused proof runs, and cancel the rehearsal if the proof fails. Investigate independent
failures in parallel, not one after another.

Before relying on a change to shared CI infrastructure, such as a cache, a registry client or a step that uses runner
disk, verify it at the scale of its largest consumer, not only in a focused run: run it once cold at full size, such as
the full-workspace build, logging free disk after each step, and confirm the headroom the later steps need.

Cancel, without asking, any CI run whose result can no longer count, such as a rehearsal that has already failed its
gate, a run testing a superseded commit or a fix that was dropped, or a probe whose question is already answered, so it
stops holding or waiting for runners. Keep a run whose remaining jobs still produce evidence you need, and wait for a
remote debug session's run as `watching.md` describes. Once a rehearsal fails its gate, keep it only while
its remaining jobs exercise something that no focused run can test sooner; otherwise cancel it and get that evidence
from focused runs.

Push to a branch other than the default branch, such as a verification, proof or scratch branch, only when the claim
cannot be proved without it, and delete a temporary branch you created once its run has answered its question. Do both
without asking. This includes subagents working on the session's behalf. Pushing to the default branch still follows
its own rules.

For a test-only macOS nextest rerun, pass the matching earlier run's ID through `archive_run_id`. For a test-only
Bazel follow-up on a retained worker, reuse its output base.

For a package-filtered nextest archive, trace each selected test's subprocess
fixtures to their Cargo binary targets and include the packages that build
them. Check `binaries-metadata.json` in the archive before interpreting failures
from a focused run. A missing helper makes that test run inconclusive.

Do not leave a remote run going that no longer serves a decision. When a result makes a dispatched run unnecessary,
such as a smaller prefix that already answers the question, a run superseded by a newer dispatch, or a run for a
branch or input you have abandoned, cancel it at once with `gh run cancel` and stop any background wait on it. Before
dispatching, list the runs you still have in progress and cancel those that the new dispatch makes redundant. Name the
runs you cancelled in the next report.

Reuse the built test archive and dispatch the variants of one question together. When a question needs several runs of an unchanged tree (an observed run and a control run, or a repeat to see whether a failure recurs), build the test archive once and pass its run id as `archive_run_id` to every later run, so each takes about 25 minutes instead of 45 to 110, and dispatch all the variants in one step. Put a debug key in at most one of them; the others are the control. A holding debug joiner runs one script that creates the readiness file, starts the sampler and stays running until the tests end, because a second script after the first lets the runner's shell log the session out as idle.

Before dispatching a release rehearsal, for all targets or only some, list every change since the last rehearsal that
passed to the CI infrastructure, such as a build or cache script, a memory wrapper, a lockfile regeneration, a tool
version or another build-environment setting. For each change, name the focused run that exercises it on every runner OS
it touches: one job per OS (a single build, a single voice build, a script self-test, or a test-only nextest run from an
earlier compiled archive), dispatched in parallel. Dispatch the rehearsal only when every listed run has passed or is
running, and cancel the rehearsal if one of them fails. A rehearsal must not be the first run of any change. Write the
list, with each run's id, as a comment in `dispatch.sh`.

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

Ask one run several questions. When two variants share a build (a red variant and a green variant of the same test),
dispatch them as one run with several selections, or as dispatches that share an archive, so the build runs once.

When a runner setting could reasonably go either way (a shared `/tmp`, a user, a login shell), run both variants in one
dispatch and keep the one that fails less. One port added a shared `/tmp`, reverted it and added it again across three
commits and three runs.
