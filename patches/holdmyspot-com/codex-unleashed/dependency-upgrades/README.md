# Dependency upgrades (CP7)

- Applies to: upstream `openai/codex` tag `rust-v0.167.0`, commit `086ccc833bc9cf01024ad2dd6af7dbd421b6bf9a`.
- Prerequisites: every earlier patch in the queue, through `rust-toolchain/rust-1.99.patch` (patch 28). `advisory-fixes.patch` is queued last (patch 70) and requires the whole queue before it, because it edits lockfile entries that `transitive-updates.patch` last wrote.
- Patches, in order: `compatible-updates.patch`, `latest-releases.patch`, `serde-saphyr.patch`, `release-adaptations.patch`, `transitive-updates.patch`, then `advisory-fixes.patch` (queue position 70).

## Intent

Codex builds against the latest stable release of each direct dependency. A transitive dependency moves only where an upgraded direct dependency requires it; the rest of the lockfile stays as upstream left it (owner decisions in [plan.md](../../../../plan.md), "CP7 progress"). Each dependency that stays older is listed below with the constraint that holds it.

## Patches

### compatible-updates.patch

Moves each direct dependency to its newest semver-compatible release with `cargo update -p <package>` per direct package, which changes 360 lockfile entries where a whole-lockfile `cargo update` changes 614. It also updates the tonic annotation version and regenerates `MODULE.bazel.lock`.

### latest-releases.patch

Raises the direct requirements to their latest stable major releases under Rust 1.99.1 and adapts Codex to them:
- rand 0.10, digest 0.11, hmac 0.13, p256 0.14, reqwest 0.13, tokio 1.54 (`AsyncFd::register`), ctor 1, vt100 0.18, tree-sitter 0.27, whoami 2, base64 0.23, zbus 6, ed25519-dalek 3 (which now needs the `alloc` feature), webrtc and rtc 0.21, landlock, sentry 0.49 and opentelemetry_sdk 0.33;
- serde_yaml, deprecated, is replaced with serde_norway, and the RUSTSEC-2024-0449 exception is removed; `serde-saphyr.patch` then replaces serde_norway;
- schemars 0.8 → 1 and ts-rs 11 → 12 (owner decision).

  These migrations change generated schema and TypeScript output, not wire data. schemars keeps draft-07 output and the published 0.8 names for generic types, single-value enums and schema shapes that generated clients depend on. schemars 1 identifies schemas by type, so the hosted image-generation and web-search items get names apart from the extension's types. ts-rs 12's map types drop the optional `?` for non-enum keys.

test-case 3.4 names each generated case `test_case_<n>_<name>`, where 3.3 named it `<name>`, keeping a leading underscore when the name began with one. The test IDs therefore change; `.github/scripts/compare-test-baseline.py` matches IDs without that prefix, so baselines recorded on unpatched upstream still match.

The upgrade moves 148 direct dependencies, which forces 177 transitive packages to new versions, adds 24 and removes 14. None of the 177 can return to its old version: each reverted alone fails cargo's resolver with a "required by package" constraint from an upgraded package.

### Regenerated outputs

There is no separate regenerated-outputs patch. Each patch carries the files its own change regenerates, produced with upstream's generators on the queue up to that patch (`baseline-platform-lints.yml` with `generators="app-server-schema config-schema hooks-schema bazel-lock"`, runs `42934098328` to `42934201124` and `42935939271`). `latest-releases.patch` holds the app-server JSON schemas and TypeScript bindings, the Python SDK models and the `config.schema.json` changes that schemars 1 and ts-rs 12 cause, and `MODULE.bazel.lock` follows in whichever patch changes the lockfile: `compatible-updates.patch`, `latest-releases.patch`, `serde-saphyr.patch`, `release-adaptations.patch` and `transitive-updates.patch`.

The web.run tool schema changes only in form under schemars 1: `minimum` is written `0` instead of `0.0`, and `required` lists fields in declaration order instead of alphabetical order (schema dump runs `42673538018` against `42673542514`). `release-adaptations.patch` accepts the new thread-sample hashes.

### serde-saphyr.patch

serde_norway 0.9.42 carries the same nine `dangerous_implicit_autorefs` errors as serde_yaml 0.9.34. serde_yaml_ng keeps the same libyaml binding and noyalib is pre-1.0, so the YAML readers in skills, core-plugins and external-agent-migration move to [serde-saphyr](https://github.com/bourumir-wyngs/serde-saphyr) 2.1.1. It is pure Rust and forbids unsafe code. One helper in `codex-skills` keeps serde_yaml's YAML 1.2 rules: only `true` and `false` are booleans, and numbers written like `0755` or `1_000` stay strings. The four new transitive crates are MIT or Apache-2.0.

### release-adaptations.patch

Fixes what the new releases change at run time or in test expectations:
- rtc 0.21's interceptor API in the capture worker test, and tokio-util 0.7.20's `Bytes` requirement in the plugin process fixture.
- jsonwebtoken 11 needs an explicit crypto backend, so it uses `aws_lc_rs`, which the workspace already builds.
- pulldown-cmark 0.13 renders task lists differently, so the task-list snapshot is updated. Its two empty items end in a space, which `git am` reports as whitespace errors; the renderer writes them.
- opentelemetry-proto 0.33 writes 64-bit integers as JSON strings, so the OTLP loopback and worktree tests read `asInt` as a string.
- opentelemetry_sdk 0.33 logs its own export errors as events. The log database drops events whose names end in `ExportError`, so a failing export does not write rows that it would then export again.
- opentelemetry-otlp 0.33 retries failed exports by default (four attempts with backoff), where 0.31 sent each export once. On Windows a refused loopback connection takes about two seconds per attempt, so `metrics_exporters_respect_analytics_preferences` exceeded its telemetry shutdown budget (Windows run `43120032253`). Every OTLP exporter now disables retries through `otlp::export_retry_policy`, which keeps upstream's single attempt. The runtime OTLP HTTP client also returns the response instead of turning every error status into an error, so the exporter sees the real status.
- With tracing-opentelemetry 0.34, the noise-relay harness test layer reads a span's OpenTelemetry context inside a layer callback, where `tracing::dispatcher::get_default` returns the no-op dispatcher. The layer now keeps a weak handle to the dispatcher it is registered with and reads the span's context through it (`first_encrypted_request_frame_exposes_only_its_trace_context`, Linux run `43114171410`).
- reqwest 0.13 checks a custom CA bundle through the platform verifier with the bundle's roots added (`tls_certs_merge`). On Windows that verifier builds the chain by name. `production_catalog_uses_runtime_auth_and_preserves_provider_isolation` gave its test CA and leaf rcgen's default subject, so the leaf looked self-signed and failed with "The signature of the certificate cannot be verified" (Windows run `43120032253`; diagnostic run `43138143175` showed the same certificates pass the bundle-only webpki verifier). The test now gives the CA and the leaf distinct subjects.
- schemars 1 writes a single-value enum as `const` instead of a one-element `enum`, so `provider_error_schema_matches_wire_fields` matches each variant by its `const` discriminator.
- Two test servers, in app-server-transport and exec-server, wrote their response before the request arrived. hyper rejects a response on an idle connection, and reqwest 0.13 reports it as a send failure instead of the body timeout the tests check, so both now read the request first.
- The thread-sample tests accept schemars 1's web.run schema hashes.
- assert_cmd 2.2 panics when its deprecated `Command::cargo_bin` cannot find a binary; 2.1 returned an error. `codex_utils_cargo_bin::cargo_bin` callers use that error to fall back to another binary, so test suites run without a `CARGO_BIN_EXE_*` variable (Bazel, `cargo nextest -p codex-core`) panicked: Linux test run `42765976756` failed 2547 tests, and native Bazel test run `42759554553` failed three. The helper now looks for the binary next to the test executable itself, as assert_cmd did, and returns `NotFound`, so it no longer depends on assert_cmd.
- unicode-width stays at `=0.2.2` (see below).

### transitive-updates.patch

Runs `cargo update`, so every transitive dependency moves to the highest release its dependents allow (owner decision, 2026-11-09). This takes the security fixes in openssl 0.10.82, libz-sys 1.1.32, event-listener 5.4.2, quick-xml (through plist 1.10.3 and wayland-scanner 0.31.11) and aws-config 1.13.1, which moves to p256 0.14. rama-error, rama-macros and rama-utils stay at `0.3.0-alpha.4`: cargo lets `^0.3.0-alpha.4` select the 0.3.0 releases, but rama-error 0.3.0 removes `OpaqueError`, which rama-core 0.3.0-alpha.4 imports (platform lint run `42712058990`). The rama 0.4 port replaces all of them. serial2 0.2.39 no longer turns on winapi's `std` feature, without which winapi defines its own `c_void` and the ConPTY code in `codex-utils-pty` fails to compile against `std::ffi::c_void` (Windows lint run `42712979197`), so `codex-utils-pty` now requests `std` itself. The Bazel labels that name a crate version follow the update: `@crates//:cc-1.11.1` in the MXC annotation in `MODULE.bazel` and `@crates//:prost-types-0.14.4` in `bazel/toolchains/prost/BUILD.bazel` (Bazel Clippy run `42737946018` failed on the old labels). zstd-sys 2.1.2 now leaves `-fvisibility=hidden` off for MSVC targets itself, so upstream's Bazel crate patch `patches/zstd-sys_windows_msvc_include_dirs.patch` keeps only the MSVC include directories, rebased onto the 2.1.2 `build.rs` (native Bazel test run `42745094672` failed to apply the old patch). The `MODULE.bazel` annotations that give the GStreamer `-sys` build scripts their `pkg-config` environment name each crate version, so they follow gstreamer-sys, gstreamer-base-sys, gstreamer-app-sys and gstreamer-audio-sys to 0.25.4, and the glib-sys 0.22.8, gobject-sys 0.22.6 and gio-sys 0.22.8 entries, which the lockfile no longer contains, are removed beside upstream's 0.22.9 entries (native Bazel test run `42749909191` could not find GStreamer 1.28 through `pkg-config`). The Bazel crate resolver builds zruntime 0.2.2 without the `event`, `broadcast` and `lock` features that zbus 6.2.1 turns on, so a Linux-only annotation adds the features zbus's default features request (same run). `deny.toml` drops the exceptions for advisories the upgrades fixed (yaml-rust RUSTSEC-2024-0320, quick-xml RUSTSEC-2026-0194 and -0195, zstd RUSTSEC-2026-0391 and -0398), which cargo-deny reports as `advisory-not-detected`, and adds the owner-accepted libsqlite3-sys RUSTSEC-2026-0459 with its reason, so upstream's `cargo deny check` passes on the patched tree (repo-checks run `42761462170`). `MODULE.bazel.lock` is regenerated to match.

### advisory-fixes.patch

Raises three locked crates to the releases that fix the RustSec advisories published after `transitive-updates.patch`, with `cargo update -p <crate> --precise <version>` for each, and changes only `codex-rs/Cargo.lock`:

| Crate | From | To | Advisory |
|---|---|---|---|
| url | 2.5.8 | 2.5.9 | RUSTSEC-2026-0592 (`Url::origin()` stack overflow); also moves form_urlencoded 1.2.2 to 1.2.3 |
| cookie | 0.18.2 | 0.18.3 | RUSTSEC-2026-0594 (repeated private-cookie nonces after fork) |
| curve25519-dalek | 5.0.0 | 5.1.0 | RUSTSEC-2026-0620 (AVX-512 scalar multiplication), the copy `ed25519-dalek 3.0.0` uses |

All three are semver-compatible, so no `Cargo.toml` changes. `MODULE.bazel.lock` is not regenerated, since Bazel no longer runs in CI. A `cargo update` run on the patched tree also moved the placeholder workspace versions and unrelated crates (syn, getrandom); the patch keeps only the four package entries above.

Still open after this patch, because no release fixes them within the current requirements:
- `RUSTSEC-2026-0620` for `curve25519-dalek 4.1.3`: no 4.x release contains the fix. It comes from `x25519-dalek 2.0.1` (used by `age 0.12.1` and `clatter 2.3.0`) and `crypto_box 0.9.1` (used by `codex-agent-identity`). The fix needs `x25519-dalek 3.0.0` and `crypto_box 0.10`, a pre-release, which `age` and `clatter` do not yet allow.
- `RUSTSEC-2026-0543` (`chrono` unmaintained, all versions): `chrono 0.4.45` is a direct dependency of about 30 workspace crates and also comes from rmcp, mxc-sdk, oauth2, schemars, sqlx-core and sqlx-sqlite. Moving off it means replacing it with `time` or `jiff` throughout.

## Held back

| Dependency | Kept at | Constraint |
|---|---|---|
| unicode-width | 0.2.2 | 0.2.3 counts the halfwidth sound marks U+FF9E and U+FF9F as one cell, where 0.2.2 counted zero. ratatui-core 0.1.2, its latest release, adds one cell for each of them to make up for 0.2.2, so under 0.2.3 it counts them twice and "ｶﾞ" takes three cells instead of two (11 TUI test failures). vt100 0.18.1 requires `^0.2.2`. The pin in `Cargo.toml` names the reason; drop it when ratatui stops compensating. |
| rama-* (`codex-network-proxy`) | 0.3.0-alpha.4 | 0.4.0 removes `ProxyTarget`, `StreamForwardService` and `PeekStream` and redesigns the SOCKS5 server, URI, DNS, TLS configuration and extension APIs. The port is a separate work item after CP7 (owner decision). |
| libsqlite3-sys | 0.37 | sqlx-sqlite 0.9.0, the latest, requires `<0.38`. sqlx `main` lifts the limit (transact-rs/sqlx#4502) but has not released it (#4516). Overriding it would need a copy of sqlx-sqlite, which patches never contain, so RUSTSEC-2026-0459 is accepted until a release allows 0.39. |
| sse-stream (`codex-rmcp-client`) | 0.2.6 | rmcp's streamable HTTP client takes sse-stream 0.2 types; every rmcp release through 3.9.0 requires `^0.2.4`. |
| tokio-tungstenite, tungstenite | 0.28, 0.27 | Patched to upstream's `openai-oss-forks` releases, which add proxy and deflate support. |
| keyring | 3.6 | keyring 4 moves the library to keyring-core and per-platform store crates. Its v1 shim drops the Linux keyutils layer of `linux-native-async-persistent` and has no mock credential, which about 50 test uses rely on. |
| secret-service | 4 | `keyring-store` downcasts keyring 3.6's errors to `secret_service::Error`; a second release would silently stop matching. Moves with keyring. |

## Audits

- `RUSTSEC-2026-0385` (`ctutils`): resolved by `ctutils 0.4.8`.
- A later audit against advisory-db `d9cb059f32` (2026-11-09) finds further open advisories in transitive dependencies; "CP8 reconciliation" in [restart-scope.md](../../../../docs/plans/restart-scope.md) lists them with their fixes.
- After `transitive-updates.patch`, these stay open: `hickory-proto 0.25.2` (RUSTSEC-2026-0118 and -0119, through rama 0.3; the rama 0.4 port fixes it), `libsqlite3-sys 0.37` (RUSTSEC-2026-0459, accepted; see Held back) and crypto-bigint below.
- `RUSTSEC-2026-0387` (`crypto-bigint 0.5.5`): open. Its only path is `elliptic-curve 0.13` → `p256 0.13`, which `age 0.12.1` (scrypt recipients only, so no P-256 arithmetic runs) and `aws-config 1.13.0` with `credentials-login` (which signs AWS login proofs with P-256) reach at their latest releases. aws-config 1.13.1 moves to `p256 0.14`, so after `transitive-updates.patch` only `age` remains, and through it no P-256 arithmetic runs. It stays open, not suppressed, until `age` moves to `p256 0.14`.

## Verification

```sh
cd codex-rs
cargo metadata --locked --format-version 1 > /dev/null
cargo nextest run --workspace
cargo clippy --workspace --tests -- -D warnings
```

The platform, macOS and Windows lint workflows and the Linux test workflow run on the full queue. On the Linux test run before the last fixes (`42692670763`, 23,184 tests), the only failures that remained beyond those fixes also fail on unpatched upstream:
- `host_roots::tests::repo_ancestry_without_project_marker_does_not_walk_parents`;
- `root_metadata_symlinks_cannot_reopen_approved_denials`;
- `sandbox_blocks_curl`;
- `sandbox_feature_matches_linked_v8`.

`sandbox_with_network_proxy_blocks_direct_loopback_access` timed out because the workflow's job-wide curl retry configuration retried the refused connection the test expects; the Linux test workflow no longer applies that configuration to the test steps, and focused run `42746049933` passes it.

`local_compaction_retries_preserve_instructions_and_tool_metadata::metadata_enabled` runs close to its 60-second limit on unpatched upstream as well and times out on loaded runners (34-patch run `42712983966`). See [upstream-failure-comparison.md](../../../../docs/upstream-failure-comparison.md).

## Rebase onto rust-v0.167.0

`latest-releases.patch`, `serde-saphyr.patch`, `transitive-updates.patch` and the regenerated-outputs patch (now folded into the patches above) needed conflict resolution; `compatible-updates.patch` applied after its lockfile was regenerated. Beyond the conflicts, the rebase needed these source changes: `latest-releases.patch` adds `register_with_interest` in `exec-server/src/server/missing_watch.rs` for tokio 1.54's `AsyncFd`, and `release-adaptations.patch` adapts tokio-util's `Bytes::from` and the OpenTelemetry data in the exec-server harness tests. `AsyncFd::new` is deprecated at this base, so the queue does not compile between `compatible-updates.patch` and `latest-releases.patch`.
