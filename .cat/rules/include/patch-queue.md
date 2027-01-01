# Patch Queue

## Design Goals

- Keep every downstream patch limited to changes that upstream does not already provide, so the queue carries no
	duplicate of upstream's fix or of the test upstream added with it.
- Give every patch a test that reproduces the problem it fixes, so each patch's continued need is decided by running
	that test, not by judgment.
- Fix a defect the way upstream would: at its cause, with the smallest change that makes the failing condition
	impossible, so that upstream adopting its own fix later replaces our patch instead of conflicting with it.
- Say that something fails on upstream only when upstream's own build server shows it, so a patch's stated cause is
	measured, not guessed.
- Dispatch a release or rehearsal only on a queue whose `MODULE.bazel.lock` matches its Cargo and Bazel module
	dependencies.
- Keep each measured result of a patch's test where later work finds it, and reuse it only while what it was measured on
	is unchanged.

## Guidance

Every patch must carry a test that fails on the upstream code without the patch and passes with the patch applied. A
patch that changes behavior, fixes a defect, or adds a feature needs a test of that behavior. A patch that only
regenerates output, such as a lock file, schema, or generated binding, is tested by the generator check that detects
stale output. Do not add or keep a patch without such a test. When a patch lacks one, write it before porting or
editing the patch, and show that it fails without the patch.

Every time the queue is ported to a new upstream version, after the patches apply, check whether any patch can be
removed. For each patch, run its reproducing test against the new upstream version with that patch left out of the
queue (the remaining patches stay applied). If the test passes, upstream now provides the change: remove the patch as
described below. If it fails, the patch is still needed and stays. Do not decide that a patch is still needed or no
longer needed from reading the code or the upstream changelog. Run the test, on remote CI workers only, and record
each result, with the run link, in the port's commit messages. A patch with no reproducing test cannot be shown
removable, so write the test first.

When rebasing or editing a downstream patch, or when the removal check above shows that upstream already provides the
patch's fix or functionality, remove that fix or functionality together with the tests that cover it. Do not keep a patch, or part of one, that only adds a
regression test for behavior upstream now provides: assume upstream added its own test when it made the fix. If every
change in a patch is covered by upstream, remove the patch from the queue, delete its file and, when no other patch
shares it, its directory's README, and record the removal in `CHANGELOG.md` under the `## Upstream rust-vX.Y.Z` heading
of the upstream release the queue is based on (sections run newest release first, so a new section goes at the top),
naming the upstream release that provides the change. A test stays only while the patch still carries the code it tests.

When a patch fixes a flaky or timing-dependent test, or any other defect upstream could also hit, fix it the way
upstream would, not with a workaround:

- Find the exact condition that fails and make the code wait for or establish that condition, in full. A wait must
	cover the whole state the next step needs (all the expected bytes, the final event, the completed operation), not
	the first sign of it. A test that proceeds after the first byte arrives, or after a signal that only implies the
	state, still races.
- Wait on the state itself, observed directly from the system under test, not on a side channel such as a signal
	file, a sleep, or a message from another process that only suggests the state has been reached. Remove a side
	channel the direct wait makes unnecessary.
- Do not raise a timeout, add a retry, add a sleep or skip the test to hide a race. Raise a bound only when a
	measurement shows that work that is already waiting on its event needs longer, and record the measurement.
- Before writing the patch, read how upstream fixed similar races in the same files, at the newest upstream tag and
	in its history, and reuse its helper, naming and style. If upstream's newer tag already contains a fix for the same
	race, drop the patch (see the removal check above) instead of writing a second fix.
- Keep the change to the lines that fix the cause: no helper, constant or rewording that the fix does not need.

Evidence sources for a failure claim:

- "Fails on upstream" means the failure appears in execution logs from upstream's own build server (the upstream
	repository's CI runs), with no patch of ours and no runner of ours involved. Such a log shows whether the problem
	is in the code or in the environment: a test that fails there as well fails in upstream's code, and one that passes
	there but fails on our build server is an environment problem. Never write or record "fails on upstream" from any
	other run.
- "Upstream's version on our build server" means a build of the upstream tag with none of our patches, run on our
	build server (the control run). It shows whether the problem is code related: failing there means the code fails
	without our patches, and passing there while failing with our patches means our patches cause it. It is not
	evidence that upstream fails, because our environment may be the cause. Use both sources together to find the
	root cause before choosing a fix.
- Name which source each claim rests on, with the run link, in commit messages, README entries and reports. When
	upstream's logs for the test are unavailable, say "fails on upstream's version on our build server" and make no
	claim about upstream itself.

In the patch's README entry, state the exact failing condition, why the chosen wait covers all of it, and the stress
measurement (repetitions with and without the patch) that shows the failure and its absence.

## Record each patch test result

When you read the result of running a patch's test with the patch applied or left out, such as a removal check or a
failing-first proof, add one row to `patches/proofs.md`, creating the file when absent, and commit it before you report
the result. The row holds the patch's path, the SHA-256 of the patch file, the upstream tag, the platform, the test,
whether the patch was applied, the result (passed, failed or did not run), the repository commit the run used and the
run link.

Before running such a test, look for its row. Reuse a row that shows the patch is still needed (the test failed without
it) when the patch file's SHA-256, the upstream tag and the platform match and, since the row's commit, no other patch
that edits the same files has changed. Act on a row that would remove a patch (the test passed without it) only when
nothing under `patches/` except `proofs.md` and documentation has changed since the row's commit. Otherwise run the test
again.

## Keep the Bazel lock file in step with Cargo dependencies

`MODULE.bazel.lock` records what Bazel resolves from `MODULE.bazel`, the files it includes and `codex-rs/Cargo.lock`.
Regenerate it after any of these changes: a patch that adds, removes or re-versions a Cargo dependency or edits
`codex-rs/Cargo.lock`, `MODULE.bazel` or a `*.MODULE.bazel` file; the removal or reordering of such a patch; and a
move of the queue to another upstream commit, even when every patch applies unchanged.

1. Bring `codex-rs/Cargo.lock` up to date first, as `patches/holdmyspot-com/codex-unleashed/regenerated-outputs/README.md`
	describes. The generator reads that file and does not update it, so a stale one hides a stale Bazel lock.
2. Commit and push. The workflow reads the patch files and `.github/upstream-commit` from the ref it runs on, so that
	file must name the commit that the release will build.
3. Dispatch `baseline-platform-lints.yml` with `generators=bazel-lock` and `patches` set to every patch that
	`patches/README.md` lists, in its order.
4. Download the run's `regenerated` artifact. The lock matches only when the run succeeded and the artifact holds an
	empty `regenerated.diff`. A failed run can record an empty or partial diff, or none.
5. When a successful run records a difference, add it as the next `regenerate-module-bazel-lock-N.patch` after the last
	one, listed there in `patches/README.md`, and keep each patch under 500000 bytes. Do not edit the dependency patch
	for it.
6. When the run fails because a `regenerate-module-bazel-lock-*` patch does not apply, dispatch it without all of those
	patches and replace them with the recorded diff, split by hunk.
7. After step 5 or 6, repeat from step 2. Dispatch a release or rehearsal, or report the change as done, only after
	step 4 shows that the lock matches.

## Diagnosing every failure

Investigate the root cause of every failure that a run shows, whether or not our patches cause it. Comparing the patched
run with the patch-free control run (see the evidence-source rule above) answers one question only: whether the patches
cause the failure. That is the first step of the diagnosis, not the whole of it. A failure that also fails in the
control run is not explained by that fact, and it is not a baseline entry until its cause is known.

For each failing test or job, read its own failure output (the JUnit failure message and the log around it) and decide
which of these it is, with the evidence: a bug in the code under test, a mismatch between our runner or build
environment and what the test needs, a timing or load dependency, or a failure of the runner or its setup (a package
install that times out, a runner that never starts the job). Record the cause beside the failure in the README entry or
report. Do not describe a failure as "the same in the control" or "environmental" without the observation behind it.

Establish the cause with the fastest means available. When the cause is not visible in the retained logs after one
failed run, open a debug connection to a live runner (the `public_key` input of the focused-runtime, release-build and
auto-release workflows, as the remote-runner rule describes) and investigate there: run the failing test or step by
hand, inspect the process, files and tool versions, and try a fix on the runner before committing it. Do not dispatch
another unattended run that only adds logging. A live runner answers each question in seconds; a rerun takes hours.
Release the runner as soon as the cause is known.

Start diagnosing a failure at once, without asking (the rule on following project rules applies). A failure without a
known cause is still open, so a baseline entry marked "cause not found" is never an alternative to diagnosing it. Look
for the cheapest run that observes the failure first, such as a workflow's `filter`, `lanes` and `stress_count` inputs,
which run one test in a single shard, before concluding that only a full dry run can show it.

Do not write a patch before the cause is observed. A cause worked out by reading or computing is a hypothesis; confirm
it on a live runner or in a run's own output (the actual path, value or error) first. When the cause is the runner or
its build environment, fix the environment (the workflow, the runner setup or the tool versions) and leave the product
and its tests unchanged. Patch the product or a test only when the observation shows that the code is wrong in any
environment, and say so in the patch's README entry.

Measure a fix for a slow or timed-out test before adopting it. Compare the gate's wall-clock time and the runner's disk
use with and without the fix, on the frozen queue and with the compiled-state cache as it will be in use, because a build
cost is paid once per cache key and test shards run in parallel. A fix that adds more build time than it saves in test
time, and does not repair a failing gate, is not a fix at the cause. Where the cause is a slow runner or a build setting
and the fix costs more than it saves, prefer the cheaper environment fix: a faster runner, or optimizing only the
dependencies the profile shows to be hot. A longer nextest limit is allowed only when the measurement shows the test is
slow because of load on the runner and not because of the code. Put it in our own nextest configuration for the named
test, never in a patch to upstream's file, and record the measured time and the reason in the README.

## Finding every failure up front

Do not discover failures one run at a time. Before changing anything for a failing lane or platform, list all of its
failing tests with the error text of each from the run's logs, group them by observed cause, and plan the fixes for all
groups together. Fixing one group while the others stay unlisted hides the rest: the fixes interact, and the next full
run then shows failures that your change caused or exposed.

Prove an environment or workflow change on the whole set it can affect, never on a filter chosen to show that it works.
That set is every test that failed before the change, plus every test that passed before it in the same lane. For a
change to a lane's environment (a mount, a user, a container, a runner image) run the whole lane, on a live runner when
one is open, and compare the failing-test list with the list from before the change. A fix that clears some failures
and creates others is not a fix; record the net change in both directions.

Flaky and load-dependent failures show in only some runs, so one run cannot list them. When the queue is frozen, dispatch
the full-suite dry run two or three times at once on the same candidate and take the union of the failures; a test that
fails in some runs and passes in others is the flaky set to diagnose. Read every test's failure in all runs before
deciding which to fix.

Take baselines from the final environment, after its fixes and measured settings are in, not from an earlier
configuration: a baseline from a different build setting or lane environment makes the next run show new failures.

## Proving a queue with the least work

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

## macOS builds are disabled until January 2027

Do not dispatch, rerun or wait on macOS builds (Intel `x86_64-apple-darwin` or Apple silicon `aarch64-apple-darwin`:
nextest, lints, voice, compile, package, baselines) until GitHub resolves
<https://github.com/orgs/community/discussions/211885#discussioncomment-20363545>. Leave the macOS jobs out of dry
runs, rehearsals and proofs (use the workflows' target and package-target inputs, or `skip_gates` where the workflow
offers it), do not count their absence as a failure, and do not add macOS-only probes or stress runs. This overrides
the rule that Linux, Windows and macOS must all be proven: a release or merge needs Linux and Windows only while this
rule stands. Revisit it in January 2027: check the discussion, then either re-enable macOS builds and remove this
section, or record why it stays.

## Scope a patch's behavior to the situation that needs it

A feature flag is not scoping. A patch that is gated by a flag that is on by default still changes what every
existing component sees, so each upstream test and caller that assumed the old behavior has to be edited to turn the
flag off. Scope the behavior to the situation that needs it, so that components outside that situation never reach
it: key it on something the new use case sets explicitly (a spawn mode, a request field, a caller identity), not on
a global flag that every flow shares.

Before writing a patch, list the existing tests and callers that exercise the code it changes. If the patch needs
edits to more than a few of them only to keep their old behavior, stop and look for a narrower trigger. When no
narrower trigger exists and the contract change is unavoidable, say why in the patch's README and keep the edits to
upstream tests minimal. Review an existing patch the same way when a rebase or a failure shows that it forces edits
across upstream tests.

## Settle formatting, claims and competing settings before a run

Run the formatter and the linter that CI uses (`cargo fmt`, `cargo clippy` with the same `-D warnings`, `ruff`) on a
patch's files before committing it. Four commits in one port existed only to fix format or lint failures that CI found.

Write a README verdict, a commit-message claim or a baseline entry after the run that proves it, never before. Claims
written first had to be corrected against four red-phase runs and one issue message, and baseline entries were recorded
and later removed once a patch fixed them.

When a runner setting could reasonably go either way (a shared `/tmp`, a user, a login shell), run both variants in one
dispatch and keep the one that fails less. One port added a shared `/tmp`, reverted it and added it again across three
commits and three runs.

When a patch adds a field to a struct, search the whole workspace for every place that builds that struct with an
explicit field list and compile each of those crates before committing the patch. Checking only the crates that the
patch edits missed such an initializer in a sample crate, and the rehearsal run failed on it after 40 minutes of CI.
