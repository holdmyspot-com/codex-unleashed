# CI Job and Cache Design

## Design Goals

- Return each run's answer within about 30 minutes of its jobs starting, by splitting work across runners up to the
	platform's concurrent runner limit.
- Spend runner time only on work whose inputs changed.
- Make a job that fails leave a cause that can be read.

## Guidance

Size every job so that it finishes within 30 minutes, including compiling, restoring caches and tests. When a run's
work would take longer on one runner, split it across more jobs, whether it is a full suite, a focused run or a stress
run: by package, by test target, or by repetition of the same tests (each job running a share of the repeat count).
Estimate the split from the step durations of a recent comparable run, and when a job exceeds 30 minutes, split its
work further in the next change to that workflow. Keep each job's fixed cost,
mainly compilation, small enough that splitting reduces the run's total time. A job whose work cannot be split, such as one compilation that produces
the artifact every test job uses, may take longer; split every job that can be split.

Order each CI job so that its cheap, independent checks, such as script and tooling unit tests, run before its
expensive build steps, or in a separate fast job that the expensive jobs depend on, so a defect they catch fails the
run in minutes. A workflow with many expensive jobs starts with one preflight job that runs these checks once, and the
expensive jobs depend on it; do not repeat a check that every job runs identically inside each expensive job.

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

Give every job in every workflow, including reusable, diagnostic and proof workflows, out-of-memory protection, so a
job that runs out of memory fails with a diagnosable error instead of losing the runner without a log. Size builds to
the runner with the repository's resource-fitting scripts and run each job's main commands under
`.github/scripts/run-memory-limited.sh` or the memory sampler. Add the protection when adding a job, and keep the
repository check that rejects a job without it passing.

When a script decides between behaviours from a probe command, base the decision on what the probe reports, not on its
exit status unless its documentation defines the status for that question, and check both outcomes on a real runner
before relying on it.

Keep the evidence of a failure that you cannot reproduce. When a step fails and its cause is not in the job log,
make the workflow upload the build logs as an artifact on failure (after a probe run proves the change), so the next
failure leaves its cause behind and does not need a debug connection.
