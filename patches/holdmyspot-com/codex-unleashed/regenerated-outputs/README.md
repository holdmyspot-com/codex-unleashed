# Regenerated outputs

- Applies to: upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: every other patch in the queue; these patches go last.
- Patches: `regenerate-cargo-lock.patch`.

## Intent

The earlier patches change manifests without changing `codex-rs/Cargo.lock`. `regenerate-cargo-lock.patch` is Cargo's
resolution for the whole queue, so that the committed lock file matches the manifests.

## Regenerating

On the queue's tree without these patches, with the workspace version in `codex-rs/Cargo.toml` set to `0.0.0` as the
committed lock file lists it, run `cargo update --workspace` in `codex-rs`, then
`cargo update -p <package> --precise <version>` for each version move that a dependency patch records. Keep upstream's
`unicode-width = "=0.2.2"` pin. Commit only `Cargo.lock`. A change to any earlier patch that touches a manifest needs a new run.

The repository rejects a blob over 512000 bytes, and each patch is a blob, so keep each patch under 500000 bytes.

## Red phase

- `regenerate-cargo-lock.patch`: EXEMPT (generator output). A patch that only regenerates output is tested by the
  generator check that detects stale output.
