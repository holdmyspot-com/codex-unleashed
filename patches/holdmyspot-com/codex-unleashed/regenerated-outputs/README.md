# Regenerated outputs

- Applies to: upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: every other patch in the queue; these patches go last.
- Patches, in order: `regenerate-cargo-lock.patch`, `regenerate-module-bazel-lock-1.patch` to `-4`, `regenerate-app-server-json-1.patch` to `-5`, `regenerate-app-server-exports-1.patch` and `-2`, `regenerate-bindings-and-config-schemas.patch`.

## Intent

The earlier patches change what Cargo and upstream's generators read without changing the files that they write. These
patches hold that output for the whole queue, so that the committed lock files, schemas and bindings match the sources.

| Patches | Regenerated files |
| --- | --- |
| `regenerate-cargo-lock` | `codex-rs/Cargo.lock` |
| `regenerate-module-bazel-lock-1` to `-4` | `MODULE.bazel.lock` |
| `regenerate-app-server-json-1` to `-5` | the app-server JSON schemas under `codex-rs/app-server-protocol/schema/json` |
| `regenerate-app-server-exports-1`, `-2` | the precomputed export manifests under `codex-rs/app-server-protocol/schema/precomputed` |
| `regenerate-bindings-and-config-schemas` | the TypeScript bindings in `schema/typescript`, `codex-rs/core/config.schema.json`, the hooks schemas and the Python SDK `v2_all.py` |

## Regenerating

For `Cargo.lock`, on the queue's tree without these patches, with the workspace version in `codex-rs/Cargo.toml` set to `0.0.0` as the
committed lock file lists it, run `cargo update --workspace` in `codex-rs`, then
`cargo update -p <package> --precise <version>` for each version move that a dependency patch records. Keep upstream's
`unicode-width = "=0.2.2"` pin. Commit only `Cargo.lock`.

For the other files, run the `baseline-platform-lints.yml` workflow with
`generators="app-server-schema config-schema hooks-schema bazel-lock"` on the queue through
`regenerate-cargo-lock.patch`, and commit the `regenerated.diff` in its `regenerated` artifact. These patches come from
[run 52771334498](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52771334498). Split the diff by file
group, and `MODULE.bazel.lock` by hunk; its parts are complete only together. `regenerate-app-server-exports-1.patch`
omits the binary patch's reverse data, which `git am` does not need and which would exceed the size limit, so the patch
cannot be reverse-applied. A change to any earlier patch that touches a manifest or a generator input needs a new run.

The repository rejects a blob over 512000 bytes, and each patch is a blob, so keep each patch under 500000 bytes.

## Red phase

- Every patch here: EXEMPT (generator output). A patch that only regenerates output is tested by the
  generator check that detects stale output.
