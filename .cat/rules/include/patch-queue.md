# Patch Queue

## Design Goals

- Keep every downstream patch limited to changes that upstream does not already provide, so the queue carries no
	duplicate of upstream's fix or of the test upstream added with it.
- Give every patch a test that reproduces the problem it fixes, so each patch's continued need is decided by running
	that test, not by judgment.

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
