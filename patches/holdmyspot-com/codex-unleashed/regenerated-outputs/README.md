# Regenerated outputs

- Applies to: upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: every other patch in the queue; these patches go last.
- Patches, in order: `regenerate-module-bazel-lock-1.patch` to `-4`, `regenerate-app-server-json-1.patch` to `-4`, `regenerate-app-server-exports-1.patch` and `-2`, `regenerate-bindings-and-config-schemas.patch`.

## Intent

The earlier patches change what upstream's generators read (`codex-rs/Cargo.lock`, `MODULE.bazel`, schemars and ts-rs output) without regenerating the files the generators write. These patches are the generators' output for the whole queue on `rust-v0.172.0`, so the committed schemas, bindings and lock file match the sources.

| Patches | Regenerated files |
| --- | --- |
| `regenerate-module-bazel-lock-1` to `-4` | `MODULE.bazel.lock` |
| `regenerate-app-server-json-1` to `-4` | the app-server JSON schemas under `codex-rs/app-server-protocol/schema/json` |
| `regenerate-app-server-exports-1`, `-2` | the precomputed export manifests under `codex-rs/app-server-protocol/schema/precomputed` |
| `regenerate-bindings-and-config-schemas` | the TypeScript bindings in `schema/typescript`, `codex-rs/core/config.schema.json`, the hooks model-request schema and the Python SDK `v2_all.py` |

The repository rejects a blob over 512000 bytes, and each patch is a blob, so the output is split into patches under 500000 bytes. `MODULE.bazel.lock` is split into consecutive groups of hunks of one file: apply the four patches in order, and the lock file is complete only after the fourth.

## Regenerating

Run the `baseline-platform-lints.yml` workflow with `generators="app-server-schema config-schema hooks-schema"` on the queue's tree with all patches before these applied, or run the same generator commands locally with the workspace version at `0.0.0`, as the workflow's generators job does. The schema and binding patches for `rust-v0.172.0` were generated locally (Rust 1.99.1, `uv`) on the tree of the first 108 patches; the later queue entries 120 to 122 change test code only. Split the diff by file group, and `MODULE.bazel.lock` by hunk, to keep each patch under the size limit. Replace these patches with the new ones and keep the order above. A change to any earlier patch that touches a generator input needs a new run. `regenerate-module-bazel-lock-1` to `-4` were regenerated remotely with the `bazel-lock` generator (`bazel mod deps --lockfile_mode=update`, Bazel 9.2.0) on the queue without these four patches, including `dependency-upgrades/advisory-fixes.patch` (run 47323045559). The voice runtime is built by Bazel, so a change to `codex-rs/Cargo.lock` or `MODULE.bazel` in an earlier patch needs a new run; otherwise Bazel rewrites the lock during the release's voice build and `release-voice-runtime/tracked-change-report.patch` fails that build. `baseline-platform-lints.yml` no longer offers the `bazel-lock` generator, because no other Bazel step runs in CI. To regenerate, restore its generator step from commit `3ea74ed032^` on a scratch branch, dispatch it there with `generators=bazel-lock` and every queue patch except these four, split the returned diff by hunk under the size limit, and delete the branch.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `regenerate-module-bazel-lock-1.patch`, `regenerate-module-bazel-lock-2.patch`, `regenerate-module-bazel-lock-3.patch`, `regenerate-module-bazel-lock-4.patch`, `regenerate-app-server-json-1.patch`, `regenerate-app-server-json-2.patch`, `regenerate-app-server-json-3.patch`, `regenerate-app-server-json-4.patch`, `regenerate-app-server-exports-1.patch`, `regenerate-app-server-exports-2.patch`, `regenerate-bindings-and-config-schemas.patch`: EXEMPT (generator output). A patch that only regenerates output is tested by the generator check that detects stale output.
