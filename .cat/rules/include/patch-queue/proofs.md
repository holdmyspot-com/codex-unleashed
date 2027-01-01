# Patch Test Results

## Design Goals

- Keep each measured result of a patch's test where later work finds it, and reuse it only while what it was measured
	on is unchanged.
- Write a verdict about a patch or a test only after a run proves it.

## Guidance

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

Write a README verdict, a commit-message claim or a baseline entry after the run that proves it, never before. Claims
written first had to be corrected against four red-phase runs and one issue message, and baseline entries were recorded
and later removed once a patch fixed them.
