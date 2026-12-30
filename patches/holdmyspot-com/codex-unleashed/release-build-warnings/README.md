# Build warnings in Codex sources and build configuration

- Applies to: upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: none for patches 1 to 5, each of which applies alone and after the rest of the queue. Patch 6 requires the `dependency-upgrades` patches, whose lockfile changes make its entries stale.
- Patches, in queue order:
  1. `debug-only-release-items.patch`: release-build warnings from debug-only test hooks.
  2. `bubblewrap-netlink-initializers.patch`: `-Wmissing-field-initializers` in the vendored bubblewrap.
  3. `nextest-local-profile.patch`: nextest's unknown `profile.local.inherits` key.
  4. `rmcp-client-doc-links.patch`: rustdoc's bare-URL warnings in `codex-rmcp-client` (queued after `fatal-warnings`).
  5. `workspace-rustdoc.patch`: rustdoc's warnings in the other 22 workspace crates (queued after 4).
  6. `stale-cargo-deny-entries.patch`: cargo-deny's warnings about `deny.toml` entries that match no crate (queued after the dependency upgrades; see its section for the advisories and why it is needed).
  7. `app-server-argument-comment.patch`: the argument-comment lint's rejection of an anonymous `None` in `codex-app-server` (queued after the flaky-test patches).
  8. `clippy-findings.patch`: the `clippy::let_and_return` finding in `codex-core` that Rust 1.99.1's Clippy reports under `-D warnings`.
  9. `unreported-cargo-deny-exceptions.patch`: cargo-deny's `advisory-not-detected` errors for exceptions that name advisories it does not report (queued after the dependency upgrades).
  10. `useless-concat.patch`: Clippy's `useless_concat` findings in `codex-utils-cli` on `rust-v0.180.0` (queued after 8).
  11. `unused-test-imports.patch`: Clippy's `unused_imports` findings in `codex-core`'s session tests and, on Windows, in an `app-server` image test on `rust-v0.180.0`.

The inventory these come from, with the warnings left open and why, is [warning-inventory.md](../../../../docs/warning-inventory.md).

## debug-only-release-items.patch

## Intent

A release build of Codex compiles without warnings in `codex-app-server`. Debug builds keep every test hook unchanged.

Release builds compile out the debug-only test hooks. At the pinned base this leaves the following unused in release builds:

- the `PluginStartupTasks` import and the two managed-config environment-variable constants in `app-server/src/main.rs`;
- the `mut` on `loader_overrides` in `app-server/src/lib.rs`.

The patch gates those items on `debug_assertions` too. It also returns the overridden loader settings by value, so the parameter no longer needs `mut`.

### Feature configuration

#### Codex feature flag

None.

#### Project-specific `config.toml` property

None.

### Reproduction

`cargo build --release -p codex-app-server -p codex-cloud-tasks` at the base reports six warnings on every release target: two unused imports in `codex-cloud-tasks`, and in `codex-app-server` an unused import, two unused constants and an unneeded `mut` (release run `42427338720`).

### Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo build --release -p codex-app-server -p codex-cloud-tasks
cargo nextest run -p codex-app-server -p codex-cloud-tasks
just fmt-check
```

The release build reports no warnings from either package. The debug test suites still use the gated hooks.

## bubblewrap-netlink-initializers.patch

The `cc` crate builds the vendored bubblewrap with `-Wall -Wextra`. `vendor/bubblewrap/network.c` initializes `struct sockaddr_nl` as `{ AF_NETLINK, 0 }`, which names two of its four fields, so GCC reports `nl_pid` as missing at lines 53 and 142 (Linux nextest run `42410922258`). Upstream bubblewrap v0.13.1 has the same code. The patch names the one field it sets, `{ .nl_family = AF_NETLINK }`; C still zeroes the remaining fields, so the addresses are unchanged.

Verification: a Linux build of `codex-bwrap` reports no compiler warnings, and `cargo nextest run -p codex-linux-sandbox` passes.

## nextest-local-profile.patch

`.config/nextest.toml` declares `[profile.local]` with `inherits = "default"`. The `inherits` key arrived in nextest 0.9.115, so upstream's pinned 0.9.103 warns that it is an unknown key. Every custom profile already inherits from `default`, as the [nextest configuration docs](https://nexte.st/docs/configuration/) state, so the patch removes the key and keeps the profile that `just test` selects.

Verification: `NEXTEST_PROFILE=local cargo nextest run ...` with nextest 0.9.103 prints no configuration warning.

## rmcp-client-doc-links.patch

`cargo doc --no-deps` reports eight `rustdoc::bare_urls` warnings in `codex-rmcp-client`: plain URLs in the doc comments of `oauth.rs`, `oauth_callback.rs` and `rmcp_client.rs`, which rustdoc renders as text, not links. Under `fatal-warnings/deny-workspace-warnings.patch` (patch 22) they fail documentation with `error: this URL is not a hyperlink` (platform lint run `42537177622`). The patch wraps each URL in angle brackets, rustdoc's autolink form.

Verification: `RUSTDOCFLAGS=-Dwarnings cargo doc --workspace --no-deps` reports nothing for `codex-rmcp-client`.

## workspace-rustdoc.patch

With `--keep-going`, `RUSTDOCFLAGS=-Dwarnings cargo doc --workspace --no-deps` reports 68 more errors in 22 crates (platform lint run `42539814186`). The causes are:
- bare URLs (`rustdoc::bare_urls`);
- literal brackets such as `[UNSTABLE]` and `argv[1]`, read as intra-doc links (`rustdoc::broken_intra_doc_links`);
- placeholders such as `<u16>`, read as unclosed HTML tags (`rustdoc::invalid_html_tags`);
- intra-doc links to items the crate cannot name.

The patch edits only doc comments. URLs become autolinks, literal brackets are escaped, placeholders become code spans, and unresolvable links become code spans.

`codex-cli` reported 12 more of these errors once the run reached it (lint run `42543225907`). clap turns those doc comments into `--help` text, and its default formatting prints a Markdown escape literally. So the bracketed help moves into explicit `about`/`help` attributes with the text clap derived from the comment: the same words without the trailing period, and no long help. `--help` output is unchanged except that the metrics URL in `app-server --help` is now written as `<https://…>`.

`rust-v0.172.0` added `argv[0]` to a `codex-sandboxing` doc comment (`sandboxing/src/manager.rs`), which the draft rehearsal's rustdoc leg reported (run `46123272984`); the patch quotes it as code.

On `rust-v0.180.0` the rustdoc job reports `[gateway]` in a doc comment of `config/src/config_requirements.rs` as an unresolved link; the patch quotes it as code.

The app-server protocol, `config.schema.json` and the Python SDK copy these doc comments into generated files, so the patch includes their output from upstream's own generators (the platform lint workflow's `generators` input, run `42541908776`; the experimental precomputed exports, which the generator rewrites only with `--experimental`, come from run `42553580839`). Those descriptions now carry the Markdown escape `\[UNSTABLE\]`, which renders as `[UNSTABLE]`. No code parses the marker.

Verification: `RUSTDOCFLAGS=-Dwarnings cargo doc --workspace --no-deps --keep-going` passes, and the schema fixture tests pass unchanged.

## stale-cargo-deny-entries.patch

### What it does

The patch deletes seven entries from `codex-rs/deny.toml` that match nothing in the queue's `Cargo.lock`: three advisory exceptions, one allowed license, two ban wrappers and one allowed Git source. It changes no build input, and every check that still matches a crate is unchanged.

### Why it is needed

`deny.toml` excepts an advisory only for the crate versions that carry it, and each exception's reason names its removal condition. When no crate in the lockfile matches an exception, cargo-deny reports `warning[advisory-not-detected]: advisory was not encountered`; an unmatched license, ban wrapper or Git source gets the corresponding not-encountered warning. Cargo-deny does not fail on these warnings by default, but this queue treats a release-build warning as a defect (see [warning-inventory.md](../../../../docs/warning-inventory.md)), and a stale exception would silently excuse the advisory if a vulnerable version returned. The direct upgrades in `dependency-upgrades` make the entries stale, so the patch comes after them. Repository check run `43009570386` on the earlier queue reported the warnings.

| Entry | Why it matches nothing |
| --- | --- |
| Advisory exception `RUSTSEC-2026-0391` (`zstd`: a borrowed context carries data from an abandoned stream into the next stream) | The advisory covers `zstd` before 0.14.3 and 0.13.2 to 0.13.3; the lockfile holds 0.13.4 and 0.14.3 |
| Advisory exception `RUSTSEC-2026-0398` (`zstd-safe`: `Seekable::decompress` sets a `Vec` length beyond its capacity) | The lockfile holds `zstd-safe` 7.4.1 and 8.2.0, both patched |
| Advisory exception `RUSTSEC-2026-0403` (`zstd-safe`: uninitialized memory exposed when streaming decompression of a legacy frame fails) | The lockfile holds `zstd-safe` 7.4.1 and 8.2.0, both patched |
| Allowed license `OpenSSL` | No package in `cargo metadata` declares an OpenSSL term; `aws-lc-sys`, its only listed user, does not |
| `reqwest` wrapper `sentry` | `sentry` 0.49.5 no longer depends on `reqwest` directly |
| `reqwest` wrapper `webrtc-sys-build` and allowed Git source `juberti-oai/rust-sdks` | Already absent from the base lockfile |

`rust-v0.171.0` already removed the exceptions for `RUSTSEC-2026-0410` (`zstd-sys`) and `RUSTSEC-2026-0418` (`libz-sys`). The `async-trait` wrapper for `hickory-proto` stays, because the rama 0.4 port is dropped and upstream's rama 0.3 keeps `hickory-proto` 0.25.2, which depends on `async-trait`.

Verification: derived from the lockfile, the advisory database and each crate's published license; `cargo deny check` has not run on this queue yet. After applying the queue, run it in `codex-rs`; it must report none of the seven warnings.

## unreported-cargo-deny-exceptions.patch

The repository checks run cargo-deny with `--deny advisory-not-detected`, so an advisory exception that matches nothing fails them. cargo-deny 0.22.2, the version the check uses, reports an unmaintained crate only when a workspace crate depends on it directly (the default scope of its `unmaintained` setting). Ten exceptions in `codex-rs/deny.toml` name unmaintained crates that only other dependencies pull in, so they match nothing. The patch deletes them. `codex-rs/.cargo/audit.toml` keeps them, because `cargo audit` reports those advisories.

Verification: run the repository checks on the applied queue; cargo-deny must report no `advisory-not-detected` error.

## app-server-argument-comment.patch

`MessageProcessor::new` passes a bare `None` as the last argument of `ThreadManager::new` (`external_time_provider`). The argument-comment lint (`-D uncommented-anonymous-literal-argument`) rejects it, and because cargo skips the crates that depend on a failed unit, the lint then never reaches `codex-app-server`'s dependents. The patch names the argument as `/*external_time_provider*/ None`; it changes no behavior.

Verification: argument-comment-lint run `47291189895` reported the line at `app-server/src/message_processor.rs:423`.

## clippy-findings.patch

The platform lint runs `cargo clippy --tests -- -D warnings`. On `rust-v0.174.0` with Rust 1.99.1 it reports `clippy::let_and_return` at `core/src/rollout_budget.rs:145`: `let enforcement = self.enforce_posted_limit(&state); enforcement`. Upstream denies only the lints its workspace table names and leaves `let_and_return` at its default level, so the finding appears only under our `-D warnings`. The patch ends the block with the call. The result type `CodexResult<()>` borrows nothing from the `state` guard, and in edition 2024 the temporaries of a tail expression drop before the block's locals, so the guard is released as before and behavior is unchanged. The finding stopped Clippy at `codex-core`, which masked the crates after it; the patch fixes no other file. The next finding, five `clippy::unwrap_used` errors in `cli/tests/rollout_trace.rs`, came from `flaky-tests/rollout-trace.patch` and is fixed in that patch.

Verification: the platform lint's Clippy legs, as in the Red phase section.

## unused-test-imports.patch

On `rust-v0.180.0`, the Clippy jobs of the platform lint (`-D warnings`) report `unused_imports` for `crate::SleepFuture` and `crate::SleepRequest` in `core/src/session/tests.rs`: the module imports both and names neither. On Windows they also report `codex_app_server_protocol::TurnCompletedNotification` in `app-server/tests/suite/v2/imagegen_extension.rs`, whose only use is in a test compiled for other systems. The patch removes the first two imports and compiles the third only where that test is compiled, so behavior is unchanged.

## useless-concat.patch

On `rust-v0.180.0`, the Clippy jobs of the platform lint (`-D warnings`) report `unneeded use of concat! macro` five times in `utils/cli/src/legacy_fields.rs`: each of those `concat!` calls has a single string literal. The patch writes each literal directly, so the strings are the same.

Verification: the platform lint's Clippy jobs, as in the Red phase section.

## Rebase onto rust-v0.171.0

- `bazel-module-versions.patch` is dropped: `rust-v0.171.0` requires `platforms` 1.1.0 and `rules_cc` 0.2.25.
- `debug-only-release-items.patch` no longer changes `codex-cloud-tasks`: upstream's route-aware HTTP client pool removed the two imports that release builds left unused.
- `workspace-rustdoc.patch` no longer carries the precomputed app-server exports (`app-server-exports-stable.json.zst` and `-experimental.json.zst`); they are stale and need upstream's generator.
- `stale-cargo-deny-entries.patch`: see the table above.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `debug-only-release-items.patch`: RED PROVEN (local run on our machine). With the rest of the queue applied, `RUSTFLAGS=-Dwarnings cargo check --release -p codex-app-server` fails without this patch with `variable does not need to be mutable` (app-server/src/lib.rs `mut loader_overrides`) and passes with it.
- `bubblewrap-netlink-initializers.patch`: RED PROVEN (local run on our machine). Compiling `vendor/bubblewrap/network.c` with `gcc -Wall -Wextra -Werror` fails without this patch at lines 53 and 142 (`missing initializer for field 'nl_pid'`) and passes with it.
- `nextest-local-profile.patch`: RED PROVEN (local run on our machine). `cargo nextest list -P local` with nextest 0.9.103 prints `ignoring unknown configuration keys: profile.local.inherits` without this patch and nothing with it.
- `rmcp-client-doc-links.patch`: RED PROVEN (hosted run). Rustdoc leg of the platform lint on the 0.172.0 queue: without this patch run 48487454453 fails with eight `this URL is not a hyperlink` errors in codex-rmcp-client; with it run 48487431652 passes.
- `workspace-rustdoc.patch`: RED PROVEN (hosted run). Rustdoc leg of the platform lint on the 0.172.0 queue: with this patch's Rust edits undone run 48492388041 fails in 24 crates (bare URLs, `[UNSTABLE]` links, unclosed `<name>` tags); with the patch run 48487431652 passes.
- `stale-cargo-deny-entries.patch`: RED PROVEN (local cargo-deny run). cargo-deny 0.22.3 on the queue reports the seven not-encountered warnings for these entries without the patch and none of them with it (14 warnings of those kinds before, 10 after; the 10 left are other advisory exceptions).
- `debug-only-test-imports.patch`: RED PROVEN (local run on our machine). With the rest of the queue applied, `RUSTFLAGS=-Dwarnings cargo check --release --tests -p codex-analytics -p codex-cli` fails without this patch (five unused-import/dead-code errors in `analytics/src/client_tests.rs` and `cli/tests/update.rs`) and passes with it.
- `unreported-cargo-deny-exceptions.patch`: RED PROVEN (hosted run). Repository checks on the queue without this patch, run 52686860299, fail cargo-deny with `advisory-not-detected` for the ten entries. With it, run 52691414921 reports no `advisory-not-detected` error; that run's cargo-deny job still fails on RUSTSEC-2026-0740 (`zbus` 4.4.0) and RUSTSEC-2026-0741 (`zvariant` 4.2.0), which this patch does not address.
- `app-server-argument-comment.patch`: RED PROVEN (hosted run). Argument-comment lint on the queue: without this patch run 48482373918 fails at `app-server/src/message_processor.rs:425` (`external_time_provider`); with it run 48482355480 passes.
- `clippy-findings.patch`: RED PROVEN (hosted run, upstream's version plus the queue without the patch, on our build server). Platform lint on the 138-patch queue, run `48585954884`, fails both Clippy legs (x86_64 and aarch64 musl) with `clippy::let_and_return` at `core/src/rollout_budget.rs:145`; this is not upstream's own build server, so it does not show that upstream fails. With this patch alone, run `48592524904` passes `codex-core` and fails both legs only at the five `unwrap_used` errors of `flaky-tests/rollout-trace.patch`. With this patch and the amended `rollout-trace.patch`, run `48596625077` passes both Clippy legs.
- `useless-concat.patch`: RED PROVEN (hosted run, upstream's version plus the queue without the patch, on our build server). Platform lint run [52771864058](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52771864058) on the `rust-v0.180.0` queue fails both Clippy jobs (x86_64 and aarch64 musl) with five `unneeded use of concat! macro` errors in `utils/cli/src/legacy_fields.rs`.
- `unused-test-imports.patch`: RED PROVEN (hosted run, upstream's version plus the queue without the patch, on our build server). Platform lint run [52778895558](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52778895558), job `clippy - aarch64-unknown-linux-musl`, fails `codex-core`'s test build with the two `unused_imports` errors. Windows lint run [52778899841](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52778899841), job `Clippy - x86_64-pc-windows-msvc`, fails `codex-app-server`'s test build with the `TurnCompletedNotification` one.
