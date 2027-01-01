# Patch Test Results

## Design Goals

- Keep each measured result of a patch's test where later work finds it, and reuse it while the patch, the upstream
	version, the platform and the other patches editing the same files are unchanged.
- Write a verdict about a patch or a test only after a run proves it.

## Guidance

When you read the result of running a patch's test with the patch applied or left out, such as a removal check or a
failing-first proof, add one row to `patches/proofs.md`, creating the file when absent, and commit it before you report
the result. The row holds the patch's path, the SHA-256 of the patch file, the upstream tag, the platform, the test,
whether the patch was applied, the result (passed, failed or did not run), the repository commit the run used and the
run link.

Before running such a test, look for its row. Reuse it, whether it shows that the patch is still needed (the test
failed without it) or can be removed (the test passed without it), when the patch file's SHA-256, the upstream tag and
the platform match and, since the row's commit, no other patch that edits the same files has been added, changed or
removed. For a patch that fixes a failure that happens on only some runs, reuse a row only when its run used a forced
trigger, as `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/intermittent-failures.md` defines. Otherwise run the test
again. A removal that you make together with this one, of another patch that its own row shows removable, does not count
as such a change: the full test run that `${CAT_PROJECT_ROOT}/.cat/rules/include/patch-queue/porting-and-removal.md`
requires for a removal covers it.

Write a README verdict, a commit-message claim or a baseline entry after the run that proves it, never before. Claims
written first had to be corrected against four red-phase runs and one issue message, and baseline entries were recorded
and later removed once a patch fixed them.
