# Patch Queue Rule Routing

## Guidance

When adding, editing or rebasing a downstream patch under `patches/`, or writing its README entry, lazy load
`${CAT_PROJECT_ROOT}/.cat/rules/include/patch-queue/writing-patches.md`.

When moving the queue to another upstream commit, rebasing or editing a patch, checking whether a patch is still needed,
or removing or reordering a patch, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/patch-queue/porting-and-removal.md`.

When running a patch's test or reading its result to decide whether the patch is needed or proven, or writing a verdict,
commit-message claim or baseline entry about a patch or test, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/patch-queue/proofs.md`.

When adding, removing or re-versioning a Cargo dependency, editing `codex-rs/Cargo.lock`, `MODULE.bazel` or a
`*.MODULE.bazel` file, removing or reordering a patch that does, moving the queue to another upstream commit, or
dispatching a release or rehearsal, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/patch-queue/bazel-lock.md`.

When stating that something fails on upstream or on our build server, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/failures.md`.

When a failure happens on only some runs, before writing, keeping or removing a fix for it, or deciding whether it is
still there, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/intermittent-failures.md`.
