# Writing Patches

## Design Goals

- Give every patch a test that reproduces the problem it fixes, so each patch's continued need is decided by running
	that test, not by judgment.
- Fix a defect the way upstream would: at its cause, with the smallest change that makes the failing condition
	impossible, so that upstream adopting its own fix later replaces our patch instead of conflicting with it.
- Keep a patch from failing CI for a format, lint or compile error that a check before the commit would show.

## Guidance

Every patch must carry a test that fails on the upstream code without the patch and passes with the patch applied. A
patch that changes behavior, fixes a defect, or adds a feature needs a test of that behavior. A patch that only
regenerates output, such as a lock file, schema, or generated binding, is tested by the generator check that detects
stale output. Do not add or keep a patch without such a test. When a patch lacks one, write it before porting or
editing the patch, and show that it fails without the patch.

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
	race, drop the patch (see the removal check in `porting-and-removal.md`) instead of writing a second fix.
- Keep the change to the lines that fix the cause: no helper, constant or rewording that the fix does not need.

In the patch's README entry, state the exact failing condition, why the chosen wait covers all of it, and the stress
measurement (repetitions with and without the patch) that shows the failure and its absence.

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

## Before committing a patch

Run the formatter and the linter that CI uses (`cargo fmt`, `cargo clippy` with the same `-D warnings`, `ruff`) on a
patch's files before committing it. Four commits in one port existed only to fix format or lint failures that CI found.

When a patch adds a field to a struct, search the whole workspace for every place that builds that struct with an
explicit field list and compile each of those crates before committing the patch. Checking only the crates that the
patch edits missed such an initializer in a sample crate, and the rehearsal run failed on it after 40 minutes of CI.
