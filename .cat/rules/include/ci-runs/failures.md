# Diagnosing Failures

## Design Goals

- Say that something fails on upstream only when upstream's own build server shows it, so a patch's stated cause is
	measured, not guessed.
- Find the observed cause of every failure a run shows, and fix it at that cause.

## Guidance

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

Investigate the root cause of every failure that a run shows, whether or not our patches cause it. Comparing the patched
run with the patch-free control run (see the evidence-source rule above) answers one question only: whether the patches
cause the failure. That is the first step of the diagnosis, not the whole of it. A failure that also fails in the
control run is not explained by that fact, and it is not a baseline entry until its cause is known.

For each failing test or job, read its own failure output (the JUnit failure message and the log around it) and decide
which of these it is, with the evidence: a bug in the code under test, a mismatch between our runner or build
environment and what the test needs, a timing or load dependency, or a failure of the runner or its setup (a package
install that times out, a runner that never starts the job). Record the cause beside the failure in the README entry or
report. Do not describe a failure as "the same in the control" or "environmental" without the observation behind it.

When a failure reproduces only on a remote runner and its cause is still unknown after one failed run, such as a hang,
a stall, a crash, or a question about a process's state, dispatch the rerun with a retained debug session (the release
workflow's `public_key` input) and inspect the live worker. Do not dispatch another unattended run that only adds
logging. A dispatch takes over an hour; a live session answers each question in seconds and keeps the worker for the
next question.

Establish the cause with the fastest means available. When the cause is not visible in the retained logs after one
failed run, open a debug connection to a live runner (the `public_key` input of the focused-runtime, release-build and
auto-release workflows, as the paragraph on retained debug sessions above describes) and investigate there: run the failing test or step by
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

## Fixing load-sensitive and build failures

To find or verify the cause of a difference between two builds of a release, build only the program or component that
differed, twice, on one retained machine, and compare the two there. Run the whole release reproduction only after those
match. A workflow that compares builds compares each output as soon as it is built, so a difference fails the run then
instead of after the last output.

When a test fails under load or on a slow runner, including when it fails on pristine upstream as well, fix its
readiness logic rather than its timeout: replace a fixed sleep or a check that races the work with a wait on the
actual marker, event or state the test asserts. Keep a timeout on every such wait so that a broken test fails instead of
hanging, and set it well above the slowest observed passing time, several times that time, because it is only a
fallback. When the root cause is genuinely slow work rather
than a wait, and the test's result is correct but arrives late, such as a slow but correct process start, report the
slowness and consider raising that test's timeout, scoped to the affected tests, to several times the slowest observed
passing time. Prove the fix with a forced trigger, as
`${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/intermittent-failures.md` directs. While you
measure how long the real work takes under the failing gate's load (the same runner type, test parallelism and
co-scheduled targets), sample the runner's memory use and swap activity (for example `vm_stat` and `memory_pressure` on
macOS, `vmstat` on Linux) and keep the samples as evidence, because swapping stalls threads much as CPU starvation does.
Use synthetic load, such as CPU spinners, only as a separate diagnostic, and do not judge slowness under it as a product
defect without reporting it as such.

A fix for a failure that did not reproduce, in either the control or the fixed runs, is unproven. Keep it only when the
code shows the defect directly, such as a fixed sleep racing the work, and drop a change that only widens a timeout.

For a named test, the workflow's stress input can repeat only that test under load.

Nextest test jobs inherit upstream's `retries = 1` from `codex-rs/.config/nextest.toml`, so a test that passes on its
retry already passes the gate, and the log shows its `TRY 1` and `TRY 2` results. Do not add retries on top of
upstream's.

Bisect a failure across patches only when the comparison that the flaky-tests rule describes shows the test passing
without our patches.

Do not lower test parallelism to work around load-sensitive failures unless retries do not absorb them; lowered
parallelism lengthens every shard.
