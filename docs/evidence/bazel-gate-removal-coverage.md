# Bazel test gate removal: coverage comparison

Decision (owner, 2026-12-03): no Bazel test job is a release gate. Nextest, which tests the Cargo-built binaries this
fork ships, remains the test gate on every platform.

## What the release workflow called

`upstream-auto-release.yml` called one Bazel test workflow: `macos-tests` -> `baseline-macos-bazel-tests.yml`. It called
no Linux or Windows Bazel test workflow (`baseline-bazel-tests.yml` and `baseline-windows-bazel-tests.yml` are manual
dispatches only) and no Bazel Clippy job (`bazel-clippy-job.yml`, `baseline-bazel-lints.yml`). There is therefore no
Bazel Clippy gate to keep; Bazel Clippy stays a separate, manually dispatched lint run and is not a release gate.

## Method

Static comparison at the pinned upstream commit `086ccc833bc9cf01024ad2dd6af7dbd421b6bf9a` (`.github/upstream-commit`),
reading every `BUILD.bazel` and `.bzl` file and each crate's `Cargo.toml`. No patch in the queue adds a Bazel test
target (checked by searching patched `BUILD.bazel`/`.bzl` files for test rules).

The macOS Bazel job ran `//...` split by package, with `--test_tag_filters=-argument-comment-lint` and excluding
`//third_party/v8:all` and `//codex-rs/v8-poc:v8-poc-unit-tests`. The macOS nextest job runs
`cargo nextest archive --workspace` with the `ci-test` profile and no package or test exclusions.

## Findings

| Bazel test target family | macOS Bazel | Nextest counterpart |
|---|---|---|
| `<crate>-unit-tests`, `<bin>-bin-unit-tests` for 171 `codex_rust_crate` packages | runs | Same crate's lib and bin unit tests; every package is a workspace member or a workspace path dependency (the 166 members plus 5 path-dependency crates) |
| `<crate>-<name>-test` for each `tests/*.rs` | runs | Cargo integration test binaries. `exec` and `plugin-host` set `autotests = false` and list their targets; the one Bazel target without a Cargo target, `exec-event_processor_with_json_output-test`, is a module of `exec`'s `all` test (`tests/all.rs`), so nextest runs the same cases |
| `cli-app_server_daemon_package-test` | runs (`[[test]] app_server_daemon_package` in Cargo) | Same test; `.config/nextest.toml` has overrides for it |
| `-argument-comment-lint` tagged tests | excluded by tag | Covered by `baseline-argument-comment-lint.yml`, as upstream does |
| `v8-poc-unit-tests` | excluded | Not run by Bazel either |
| `exec-server-{current-version,stable-release,historical-release}-test` | not run: Linux x86_64 only | none (see below) |
| `*-wine-exec-test`, `wine-test-support-unit-tests`, `core/tests/remote_env_windows:smoke-test` | not run: Linux only | none (see below) |
| `*-windows-cross` tests | not run: Windows gnullvm only | The Windows nextest jobs run the same sources natively |
| `codex-help-bench` | `manual` tag, not run | none; a benchmark, not a test |

Result: **no test that the macOS Bazel gate ran is missing from nextest.** Nothing was moved or added to the nextest
jobs.

## Bazel-only tests that no gate ran

These exist only under Bazel (their sources are in `bazel/rules/testing`, not in the Cargo workspace, and they need a
Linux x86_64 host) and ran only in manual Linux Bazel runs, so removing the macOS job does not remove them from the gate:

- `//codex-rs/exec-server:exec-server-current-version-test`, `...-stable-release-test`, `...-historical-release-test`
  (exec-server compatibility against the current build and the latest and a historical stable release of Codex);
- `//bazel/rules/testing/wine:wine-test-support-unit-tests`;
- `//codex-rs/core/tests/remote_env_windows:smoke-test`;
- the `*-wine-exec-test` variants of integration tests that set `run_tests_with_wine_exec`.

Adding them to nextest is not a mechanical move: they need Wine at a pinned version and downloaded release archives,
and a Linux-only nextest lane. That is a product-policy choice for the owner (new CI scope), so it is not made here.

## Follow-up (2026-12-03)

Open item B is resolved by removing Bazel from CI. The Linux x86_64 tests that only Bazel ran moved to `.github/workflows/baseline-linux-extra-tests.yml` (nextest), and the argument-comment lint runs through `cargo dylint` in `baseline-argument-comment-lint.yml`.
