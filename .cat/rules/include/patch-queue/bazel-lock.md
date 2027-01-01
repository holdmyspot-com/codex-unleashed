# Bazel Lock File

## Design Goals

- Dispatch a release or rehearsal only on a queue whose `MODULE.bazel.lock` matches its Cargo and Bazel module
	dependencies.

## Guidance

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
