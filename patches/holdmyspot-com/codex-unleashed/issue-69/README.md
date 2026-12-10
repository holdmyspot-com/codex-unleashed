# Integration test compiler environment

- Applies to: the queue through `rmcp-stdio/close-after-oversized-line.patch` (entry 104), on upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.
- Prerequisites: every earlier patch in the queue; it changes `defs.bzl` and `codex-rs/linux-sandbox/tests/suite/managed_proxy.rs`.
- Patch: `integration-compiler-environment.patch` (entry 108, owner-approved on 2026-11-25).
- Tracking: https://github.com/holdmyspot-com/codex-unleashed/issues/69

## Intent

`defs.bzl` passes `rustc_env_files` (the generated environment files that carry the bundled-bubblewrap SHA256) only to the library and binary targets. Integration test targets compile without it, while `managed_proxy.rs` branches on `CODEX_BWRAP_SHA256`; both `managed_proxy` tests failed on the Linux Bazel baseline of upstream's version on our build server at `rust-v0.167.0`, but on `rust-v0.174.0` they pass without the patch (run `48486357870`).

The patch passes `rustc_env_files` to the three integration test targets (the shard-count binary, the ordinary test and the Windows cross-test binary) and adds `bazel_tests_receive_bundled_bwrap_digest`, which fails a Bazel build of the integration tests that lacks the digest. Production sandbox permissions and digest verification are unchanged. The `defs.bzl` hunks are re-based on `rust-v0.171.0`'s integration test targets.

## Verification

Run the Linux Bazel test `//codex-rs/linux-sandbox:linux-sandbox-all-test` on a `rust-v0.171.0` queue, with and without the patch. The guard test `bazel_tests_receive_bundled_bwrap_digest` must fail without the `defs.bzl` change and pass with it; the existing managed-proxy tests pass without the patch on `rust-v0.174.0`.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `integration-compiler-environment.patch`: RED VIA NEW TEST (the patch's own test). The guard test `bazel_tests_receive_bundled_bwrap_digest` fails without the `defs.bzl` change (test-only control, run 48493701696) and passes with the patch (run 48486361609). Upstream's existing `managed_proxy` tests pass without the patch (run 48486357870), so the earlier claim that both fail on this base does not hold.
