# CI Verification Efficiency

## Design Goals

- Verify changes to the repository's CI tooling locally before dispatching the workflow that uses it.
- Keep a full release rehearsal for confirming a candidate whose known failures already pass, not for diagnosing
	individual tests.
- Return each run's answer within about 30 minutes of its jobs starting, by splitting work across runners up to the
	platform's concurrent runner limit.

## Guidance

Size every job so that it finishes within 30 minutes, including compiling, restoring caches and tests. When a run's
work would take longer on one runner, split it across more jobs, whether it is a full suite, a focused run or a stress
run: by package, by test target, or by repetition of the same tests (each job running a share of the repeat count).
Estimate the split from the step durations of a recent comparable run, and when a job exceeds 30 minutes, split its
work further in the next change to that workflow. Keep each job's fixed cost,
mainly compilation, small enough that splitting reduces the run's total time. A job whose work cannot be split, such as one compilation that produces
the artifact every test job uses, may take longer; split every job that can be split.

Before pushing a change that CI will verify, run locally every check that CI would run on it and that does not need
a native build: the full test suite of each changed tooling module with the build profile and properties CI uses,
each changed script's test, and the workflow and shell linters. Compiling is not a substitute for running the tests;
a test fixture that the change invalidates fails only when its tests run. Run those checks in the environment CI gives them, not the local
sandbox's: the same environment variables, such as `TMPDIR` and `JAVA_TOOL_OPTIONS`, the same working directory and the
same network access. A test that passes only because of a local setting is not checked.

Order each CI job so that its cheap, independent checks, such as script and tooling unit tests, run before its
expensive build steps, or in a separate fast job that the expensive jobs depend on, so a defect they catch fails the
run in minutes. A workflow with many expensive jobs starts with one preflight job that runs these checks once, and the
expensive jobs depend on it; do not repeat a check that every job runs identically inside each expensive job.

Treat a delegated change as unverified until its report lists the local checks it ran and their totals, such as the
tooling Maven suite with CI's profile, each changed script's test, actionlint and the blob-size check. Before pushing
or dispatching on a delegated change, confirm those results; if a check is missing, run it or send the work back.

Before any full release rehearsal, prove each new or changed piece of CI infrastructure, such as a cache script, a
memory wrapper, a lockfile regeneration or a build-environment change, in a focused run on every runner OS it touches:
one job per OS that exercises the change (a single build, a single voice build, a script self-test, or a test-only
nextest run from an earlier compiled archive), dispatched in parallel. A full rehearsal must not be the first run of
any change.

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
remote debug session's run as the remote-runner rule describes. Once a rehearsal fails its gate, keep it only while
its remaining jobs exercise something that no focused run can test sooner; otherwise cancel it and get that evidence
from focused runs.

Push to verification, proof and scratch branches (any branch other than the default branch) and delete temporary
branches you created once their run has answered its question, without asking. This includes subagents working on
the session's behalf. Pushing to the default branch still follows its own rules.

Run each kind of CI operation once per set of inputs. When several jobs or workflows need the same output, such as
the same executables, archive or setup, produce it in one job and hand it to the others, or save it to a cache the
first time and restore it everywhere after. Before adding a job, check whether another job already produces what it
needs. On a runner pool with a concurrency limit, such as macOS, also order jobs so that the longest dependency chain
gets runners first.

Label every saved compiled-state cache entry with how it was built: `clean` when the build started from empty build
outputs, `incremental` when it started from restored state. An incremental build may restore an entry of either label
for its exact inputs, preferring the `incremental` entry when both exist, and saves its result labeled `incremental`,
never over a `clean` entry. A clean build may restore only `clean` entries. Both labels are bound to the
upstream release version they were built for and follow the same retention as release caches, expiring after three
stable releases. Record each restore's
label in the job's evidence.

Treat compilation after an exact compiled-state cache hit as a defect until evidence shows otherwise: with identical
inputs the build should compile nothing, and after a change it should recompile only the changed crates and the crates
that depend on them. Before explaining a long build as an unavoidable rebuild, or claiming that the cache cannot help,
find out which crates recompiled and why, for example with `CARGO_LOG=cargo::core::compiler::fingerprint=info`. Common
causes are source timestamps reset by a fresh checkout, a key that covers more inputs than the cached outputs depend
on, and environment or flag changes. Every job that restores compiled state also restores or normalises source
freshness, as the release-build workflow's content-checked freshness step does.

Cache every portion of a build whose inputs did not change, not only the dependencies. Key each cached layer on only the
inputs its outputs depend on, so that a change to one patch or crate leaves the cached outputs of every unaffected
crate, executable and later step reusable instead of invalidating the whole workspace layer. When a job spends
significant time on work whose inputs match an earlier run, such as compiling or linking an executable that no changed
crate feeds, treat the missing cache as a defect and add or narrow one; do not accept the time as inherent to the build.
When reporting a build's duration,
state whether it started cold, from a partial restore or from an exact hit, and how many crates it compiled. Count compiled crates with a pattern that matches Cargo's colored output, or
set `CARGO_TERM_COLOR=never` first, and confirm the count against the cargo `Finished` time: a count of zero beside a
build that took minutes means the count is wrong. A compile count is not the whole check: before calling any run fast
or a cache fix proven, list every step's duration and the timestamps inside the slow ones, and compare each with the
work it had to do. A step that had nothing to do but took more than a few seconds, a fixed delay repeated per command,
or a self-test or download that repeats unchanged work is a defect to fix under the paragraph below, in the same turn
it is found.

Skip work that only reproduces what a job already restored. After an exact cache hit, do not checkpoint, save or upload
the restored state again, and do not re-run any step whose outputs were part of the hit.

When an audit, a run or a delegated report shows a defect that these rules say to fix, such as uncached repeated work,
a rebuild after an exact cache hit or an unexplained runner loss, start fixing it at once, in parallel with the work it
does not block. Do not list it as an open item, a risk or a proposal and move on, and do not wait for the user to ask.
If fixing it would disturb a run that must not change, such as a rehearsal of a release commit, do the fix on a
separate branch and say when it will land. Report a defect as left unfixed only with the evidence that it cannot be
fixed now and what fixing it would take.

Before caching a slow CI setup step, trace which outputs downstream steps consume
and which side effects the step provides. If a focused job only needs Cargo to
align workspace versions, verify the existing lockfile first and run the original
Cargo synchronization and verification when alignment is needed. Compare lockfile
diffs on identical inputs before rolling out the shortcut. Preserve any release
gate that consumes the full dependency graph. When restoring Cargo's download
cache, verify that a producer publishes the corresponding key before relying on
the restore, and record the actual hit or miss.

For tests that need a ready app-server, build SQLite fixtures from an empty test
home, close the pools before snapshotting, and give each test its own writable
copy. Tie reuse to the schema, SQLite and SQLx versions, and fixture configuration.
Keep separate fresh-home coverage for cold opens and migrations. Measure queue
wait and execution separately before changing slow migration code.

For a test-only macOS nextest rerun, pass the matching earlier run's ID through `archive_run_id`. For a test-only
Bazel follow-up on a retained worker, reuse its output base.

For a package-filtered nextest archive, trace each selected test's subprocess
fixtures to their Cargo binary targets and include the packages that build
them. Check `binaries-metadata.json` in the archive before interpreting failures
from a focused run. A missing helper makes that test run inconclusive.

Give every job in every workflow, including reusable, diagnostic and proof workflows, out-of-memory protection, so a
job that runs out of memory fails with a diagnosable error instead of losing the runner without a log. Size builds to
the runner with the repository's resource-fitting scripts and run each job's main commands under
`.github/scripts/run-memory-limited.sh` or the memory sampler. Add the protection when adding a job, and keep the
repository check that rejects a job without it passing.

When a test fails under load or on a slow runner, including when it fails on pristine upstream as well, fix its
readiness logic rather than its timeout: replace a fixed sleep or a check that races the work with a wait on the
actual marker, event or state the test asserts. Keep a timeout on every such wait so that a broken test fails instead of
hanging, and set it well above the slowest observed passing time, several times that time, because it is only a
fallback. When the root cause is genuinely slow work rather
than a wait, and the test's result is correct but arrives late, such as a slow but correct process start, report the
slowness and consider raising that test's timeout, scoped to the affected tests, to several times the slowest observed
passing time. Prove the fix under the load the failing gate actually produces:
the same runner type, test parallelism and co-scheduled targets, without synthetic load such as CPU spinners, repeated
often enough that the test failed within that repeat count before the fix. During those runs, sample the runner's
memory use and swap activity (for example `vm_stat` and `memory_pressure` on macOS, `vmstat` on Linux) and keep the
samples as evidence, because swapping stalls threads much as CPU starvation does. Use synthetic load only as a
separate diagnostic, and do not judge slowness under it as a product defect without reporting it as such.

A change to the test environment that every test shares, such as TEMP, HOME, PATH, the working drive or test
parallelism, is a fix for the whole suite, not for the failing test. Before making it, confirm its premise on each
runner type it affects, for example the drive's file system or Dev Drive status, rather than generalizing from one
runner. Keep paths in the shape the tests already use (same drive, no new separators or characters such as hyphens or
spaces). While debugging, iterate with focused runs of the failing tests plus a sample of the tests most exposed to
the change, such as those that create files, spawn processes or open pipes and sockets under a changed TEMP. Before
relying on the change, compare one full-suite run on each affected platform, and only those platforms, with the
baseline. Make that run test-only by reusing a compiled archive from an earlier run, or let a full run that is already
scheduled, such as the next release rehearsal, serve as it.

When a script decides between behaviours from a probe command, base the decision on what the probe reports, not on its
exit status unless its documentation defines the status for that question, and check both outcomes on a real runner
before relying on it.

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
