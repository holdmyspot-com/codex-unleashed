# Dependency upgrades (CP7)

- Applies to: upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: every earlier patch in the queue, through `rust-toolchain/rust-1.99.patch` (patch 25). (On `rust-v0.174.0` `advisory-fixes.patch` is dropped, because upstream already contains its changes.)
- Patches, in order: `compatible-updates.patch`, `latest-releases-1.patch`, `latest-releases-2.patch`, `serde-saphyr.patch`, `release-adaptations.patch`, `transitive-updates.patch`, `etherparse-advisory.patch`, `zbus-advisory.patch`, `tiny-http-advisory.patch`, `eventsource-stream-bom.patch`, `zbus-6.10-advisory.patch` and `zbus-deadlock-advisory.patch` near and at the end of the queue. `advisory-fixes.patch` is dropped on `rust-v0.174.0`; the description below applies to the earlier queues.

## Intent

Codex builds against the latest stable release of each direct dependency. A transitive dependency moves only where an upgraded direct dependency requires it; the rest of the lockfile stays as upstream left it (owner decisions in [plan.md](../../../../plan.md), "CP7 progress"). Each dependency that stays older is listed below with the constraint that holds it.

## Patches

### compatible-updates.patch

Moves each direct dependency to its newest semver-compatible release with `cargo update -p <package>` per direct package, which changes 360 lockfile entries where a whole-lockfile `cargo update` changes 614. It also updates the tonic annotation version and regenerates `MODULE.bazel.lock`.

tonic 0.14.9 reports a response that ends without a final status as an error. `codex-rs/cloud-client/src/turns.rs`
retires the connection on that error, as it does for a response without a trailer.

The same error would fail a read that sends `grpc-status: 0` only in its headers, because the client removes that
header so that tonic checks the trailers. The client returns the removed OK when no trailer status replaces it. The
cloud preview and loaded-thread tests failed without this on the [patched Linux run](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52782442277)
and passed with it on a [Linux runner](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52809812067).

It also moves `sqlx`, `sqlx-macros` and `sqlx-sqlite` from `=0.9.0` to `=0.9.1`, the crates.io release of 2026-11-18, and removes upstream's `[patch.crates-io]` git override of `sqlx-core` and `sqlx-sqlite` (transact-rs/sqlx rev `10462fa441`) with its `deny.toml` `allow-git` entry. Upstream `rust-v0.174.0` already pins `libsqlite3-sys 0.39.1` (RUSTSEC-2026-0459 fixed) through that override. sqlx 0.9.1 allows `libsqlite3-sys` `>=0.30.1,<0.41.0`, so the release replaces the override and the lockfile keeps `libsqlite3-sys 0.39.1`. `cargo tree -i libsqlite3-sys` shows 0.39.1, no `transact-rs` entry remains in `Cargo.lock`, and `cargo check -p codex-state` passes; `cargo deny` and `cargo audit` were not run, and no full build or test has run. The SQLite constructor deny list in `codex-rs/clippy.toml` was re-audited against 0.9.1 by diffing the 0.9.0 and 0.9.1 sources of `sqlx`, `sqlx-core`, `sqlx-sqlite`, `sqlx-macros` and `sqlx-macros-core` from the cargo registry: `Pool::connect*`, `PoolOptions::connect*`, `Connection::connect*`, `ConnectOptions::connect` and `MigrateDatabase::create_database` are unchanged (`pool/mod.rs` changes only doc comments), and the new public items are `SqliteConnectOptions::thread_stack_size`, `get_thread_stack_size`, `unrecognized_sql_files` and `UrlHost`, none of which creates a pool or a connection. `compatible-updates.patch` changes the comment to 'Audited against workspace sqlx 0.9.1'.

The lock entry for `serde_json` goes to `1.0.157`, the release that fixes RUSTSEC-2026-0649, RUSTSEC-2026-0650 (both patched from 1.0.157) and RUSTSEC-2026-0659 (patched from 1.0.156), published 2026-12-06 and 2026-12-07. Upstream's `rust-v0.174.0` lock holds `serde_json 1.0.149`, which these advisories also cover, so the fix is a lock-only change that needs no `deny.toml` exception. The `serde_json_1.0.157` entry in `MODULE.bazel.lock` follows in `regenerated-outputs/regenerate-module-bazel-lock-3.patch`.

### latest-releases-1.patch and latest-releases-2.patch

The patch is split in two to stay under the repository's 512000-byte blob limit: part 1 carries `Cargo.lock`, the manifests and the source adaptations, and part 2 carries the generated schemas and bindings. The tree after part 1 alone has stale generated outputs and need not pass the schema checks.

Raises the direct requirements to their latest stable major releases under Rust 1.99.1 and adapts Codex to them:
- rand 0.10, digest 0.11, hmac 0.13, p256 0.14, reqwest 0.13, tokio 1.54 (`AsyncFd::register`), ctor 1, vt100 0.18, tree-sitter 0.27, whoami 2, base64 0.23, zbus 6, ed25519-dalek 3 (which now needs the `alloc` feature), webrtc and rtc 0.21, landlock, sentry 0.49 and opentelemetry_sdk 0.33;
- serde_yaml, deprecated, is replaced with serde_norway, and the RUSTSEC-2024-0449 exception is removed; `serde-saphyr.patch` then replaces serde_norway;
- schemars 0.8 → 1 and ts-rs 11 → 12 (owner decision).

  These migrations change generated schema and TypeScript output, not wire data. schemars keeps draft-07 output and the published 0.8 names for generic types, single-value enums and schema shapes that generated clients depend on. schemars 1 identifies schemas by type, so the hosted image-generation and web-search items get names apart from the extension's types. ts-rs 12's map types drop the optional `?` for non-enum keys.

test-case 3.4 names each generated case `test_case_<n>_<name>`, where 3.3 named it `<name>`, keeping a leading underscore when the name began with one. The test IDs therefore change; the Java `compare-test-baseline` command matches IDs without that prefix, so baselines recorded on upstream's version on our build server still match.

The upgrade moves 148 direct dependencies, which forces 177 transitive packages to new versions, adds 24 and removes 14. None of the 177 can return to its old version: each reverted alone fails cargo's resolver with a "required by package" constraint from an upgraded package.

### Regenerated outputs

There is no separate regenerated-outputs patch. Each patch carries the files its own change regenerates, produced with upstream's generators on the queue up to that patch (`baseline-platform-lints.yml` with `generators="app-server-schema config-schema hooks-schema bazel-lock"`, runs `42934098328` to `42934201124` and `42935939271`). `latest-releases-2.patch` holds the app-server JSON schemas and TypeScript bindings, the Python SDK models and the `config.schema.json` changes that schemars 1 and ts-rs 12 cause, and `MODULE.bazel.lock` followed in whichever patch changed the lockfile. On `rust-v0.171.0` these generated files are stale: the rebase regenerated `Cargo.lock` with lockfile-only Cargo commands but none of the generated outputs, so `MODULE.bazel.lock` is stale from `rust-toolchain/rust-1.99.patch` onward, and the app-server schemas, TypeScript bindings, Python SDK models and the hooks model-request schema do not reflect `latest-releases-1.patch`; the patches in [../regenerated-outputs](../regenerated-outputs/README.md), at the end of the queue, regenerate them.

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

Adapts the Bazel build to the direct upgrades and changes nothing else. A transitive dependency moves only where an upgraded direct dependency requires it, so `Cargo.lock` stays as `release-adaptations.patch` leaves it. Three hunks are forced:
- cc is 1.11.1 (the direct upgrade in `compatible-updates.patch`), so the MXC annotation in `MODULE.bazel` names `@crates//:cc-1.11.1` (Bazel Clippy run `42737946018` failed on the old label).
- `compatible-updates.patch` also moves libc to 0.2.191 and pkg-config to 0.3.34, so the openssl-sys build that replaces the generated one, `third_party/openssl/openssl_sys.BUILD.bazel`, names `cc-1.11.1`, `libc-0.2.191` and `pkg-config-0.3.34`. The crate hub has no packages for the old versions, so Bazel analysis of every target that depends on openssl-sys failed (Bazel Clippy run `45292055552`).
- zbus 6.2.1 (the direct upgrade in `latest-releases-1.patch`) turns on the zruntime `event`, `broadcast` and `lock` features through its default features, but the Bazel crate resolver builds zruntime 0.2.2 without them, so a Linux-only `annotation_select` adds the features zbus's defaults request (native Bazel test run `42749909191`).

Owner decision 2026-11-22: a whole-lockfile `cargo update`, which an earlier version of this patch carried, is not part of the queue. Its security fixes (openssl 0.10.82, libz-sys 1.1.32, event-listener 5.4.2, quick-xml 0.41 through plist 1.10.3 and wayland-scanner 0.31.11) are not taken; "Audits" below lists what stays open. What followed from the sweep is dropped with it: the `-sys` version labels for GStreamer and the removed glib-sys, gobject-sys and gio-sys entries in `MODULE.bazel`, the `prost-types` label in `bazel/toolchains/prost/BUILD.bazel`, the `std` feature that `codex-utils-pty` requested from winapi (the locked serial2 0.2.33 still turns it on), the `deny.toml` exception changes, and the three `MODULE.bazel.lock` patches (`transitive-updates-bazel-lock-1.patch` to `-3.patch`), which the sweep made necessary. `stale-cargo-deny-entries.patch` removes the `deny.toml` entries that the direct upgrades made stale.

### advisory-fixes.patch

Raises four locked crates to the releases that fix the RustSec advisories published after `transitive-updates.patch`, with `cargo update -p <crate> --precise <version>` for each, and ignores the one advisory that no release fixes:

| Crate | From | To | Advisory |
|---|---|---|---|
| url | 2.5.8 | 2.5.9 | RUSTSEC-2026-0592 (`Url::origin()` stack overflow); also moves form_urlencoded 1.2.2 to 1.2.3 |
| cookie | 0.18.1 | 0.18.3 | RUSTSEC-2026-0594 (repeated private-cookie nonces after fork) |
| etherparse | 0.21.0 | 0.21.1 | RUSTSEC-2026-0596 (IPv6 extension header out-of-bounds read); `codex-linux-sandbox` pins `=0.21.0`, so its requirement moves to `=0.21.1` |
| curve25519-dalek | 5.0.0 | 5.1.0 | RUSTSEC-2026-0620 (AVX-512 scalar multiplication), the copy `ed25519-dalek 3.0.0` uses |

The bumps are semver-compatible. `MODULE.bazel.lock` is not regenerated, since Bazel no longer runs in CI. The patch keeps the placeholder workspace versions (`0.0.0`) in `Cargo.lock`.

Ignored, with a removal condition in `codex-rs/deny.toml` and `codex-rs/.cargo/audit.toml` (owner decision, 2026-12-04: scoped ignores):
- `RUSTSEC-2026-0620` for `curve25519-dalek 4.1.3`: no 4.x release contains the fix. It comes from `x25519-dalek 2.0.1` (used by `age 0.12.1` and `clatter 2.3.0`) and `crypto_box 0.9.1` (used by `codex-agent-identity`). The fix needs `x25519-dalek 3.0.0` and `crypto_box 0.10`, a pre-release, which `age` and `clatter` do not yet allow.
- `RUSTSEC-2026-0543` (`chrono` unmaintained, all versions): upstream's `deny.toml` already ignores it, and the entry stays. `chrono 0.4.45` is a direct dependency of about 30 workspace crates and also comes from rmcp, mxc-sdk, oauth2, schemars, sqlx-core and sqlx-sqlite; moving off it means replacing it with `time` or `jiff` throughout.

### etherparse-advisory.patch

Moves `etherparse` from 0.21.1 to 0.21.2 in the `codex-linux-sandbox` manifest, `Cargo.lock` and `MODULE.bazel.lock`. RUSTSEC-2026-0720 and RUSTSEC-2026-0721 cover 0.21.1 and are patched from 0.21.2, which crates.io published on 2026-12-23. Upstream `rust-v0.174.0` locks 0.21.1. The test is the `cargo-deny` job of `baseline-repo-checks.yml`: without the patch it fails on both advisories (job `159140906247` of run `51494917073`).

The patch changes only the `etherparse` lock entries. It was written by hand from the crates.io index entry, because `cargo update` also rewrites the version of every workspace crate in upstream's lockfile.

### package-tool-versions.patch

Moves upstream's packaging actions from Python 3.12 to 3.15, uv 0.13.5 to 0.14.0 and Zig 0.14.0 to 0.17.1. The release workflow installs Zig 0.17.1 itself, but the package action installed Zig 0.14.0 again for the compile, so `0.174.0+7`'s Linux programs were compiled with 0.14.0. The smoke tests locked `zstandard 0.25.0`, which has no Python 3.15 wheel, so the lock moves to 0.26.0.

`.github/scripts/test-package-smoke-dependencies.sh` installs the locked smoke test dependencies on Python 3.15 without building zstd from source. It failed with the 0.25.0 lock (`can't be installed because it is marked as --no-build but has no binary distribution`) and passed with 0.26.0, run locally with Python 3.15.2. The Python, uv and Zig version pins have no test of their own; only a release rehearsal shows that the packages build with them.

## Held back

| Dependency | Kept at | Constraint |
|---|---|---|
| unicode-width | 0.2.2 | 0.2.3 counts the halfwidth sound marks U+FF9E and U+FF9F as one cell, where 0.2.2 counted zero. ratatui-core 0.1.2, its latest release, adds one cell for each of them to make up for 0.2.2, so under 0.2.3 it counts them twice and "ｶﾞ" takes three cells instead of two (11 TUI test failures). vt100 0.18.1 requires `^0.2.2`. The pin in `Cargo.toml` names the reason; drop it when ratatui stops compensating. |
| rama-* (`codex-network-proxy`) | 0.3.0-alpha.4 | 0.4.0 removes `ProxyTarget`, `StreamForwardService` and `PeekStream` and redesigns the SOCKS5 server, URI, DNS, TLS configuration and extension APIs. The port is a separate work item after CP7 (owner decision). |
| sse-stream (`codex-rmcp-client`) | 0.2.6 | rmcp's streamable HTTP client takes sse-stream 0.2 types; every rmcp release through 3.9.0 requires `^0.2.4`. |
| tokio-tungstenite, tungstenite | 0.28, 0.27 | Patched to upstream's `openai-oss-forks` releases, which add proxy and deflate support. |
| keyring | 3.6 | keyring 4 moves the library to keyring-core and per-platform store crates. Its v1 shim drops the Linux keyutils layer of `linux-native-async-persistent` and has no mock credential, which about 50 test uses rely on. |
| secret-service | 4 | `keyring-store` downcasts keyring 3.6's errors to `secret_service::Error`; a second release would silently stop matching. Moves with keyring. |

## Audits

- `RUSTSEC-2026-0385` (`ctutils`): resolved by `ctutils 0.4.8`.
- A later audit against advisory-db `d9cb059f32` (2026-11-09) finds further open advisories in transitive dependencies; "CP8 reconciliation" in [restart-scope.md](../../../../docs/plans/restart-scope.md) lists them with their fixes.
- These stay open on the queue's lockfile: `hickory-proto 0.25.2` (RUSTSEC-2026-0118 and -0119, through rama 0.3; the rama 0.4 port fixes it), `quick-xml 0.39.4` through plist and wayland-scanner (RUSTSEC-2026-0194 and -0195, which `deny.toml` excepts), `libz-sys 1.1.29` (RUSTSEC-2026-0418, which `deny.toml` excepts) and crypto-bigint below. The `deny.toml` acceptance for chrono's RUSTSEC-2026-0543 is not in the queue, so `cargo deny check` reports it until the owner accepts it again.
- `RUSTSEC-2026-0387` (`crypto-bigint 0.5.5`): open. Its only path is `elliptic-curve 0.13` → `p256 0.13`, which `age 0.12.1` (scrypt recipients only, so no P-256 arithmetic runs) and `aws-config 1.13.0` with `credentials-login` (which signs AWS login proofs with P-256) reach at their latest releases. aws-config 1.13.1 uses `p256 0.14`, so only `age` remains, and through it no P-256 arithmetic runs. It stays open, not suppressed, until `age` moves to `p256 0.14`.

## Verification

The run IDs below ran on the queue before `transitive-updates.patch` was trimmed and before the `MODULE.bazel.lock` patches were removed; repeat them on the trimmed queue.

```sh
cd codex-rs
cargo metadata --locked --format-version 1 > /dev/null
cargo nextest run --workspace
cargo clippy --workspace --tests -- -D warnings
```

The platform, macOS and Windows lint workflows and the Linux test workflow run on the full queue. On the Linux test run before the last fixes (`42692670763`, 23,184 tests), the only failures that remained beyond those fixes also fail on upstream's version on our build server (run `42692670763`):
- `host_roots::tests::repo_ancestry_without_project_marker_does_not_walk_parents`;
- `root_metadata_symlinks_cannot_reopen_approved_denials`;
- `sandbox_blocks_curl`;
- `sandbox_feature_matches_linked_v8`.

`sandbox_with_network_proxy_blocks_direct_loopback_access` timed out because the workflow's job-wide curl retry configuration retried the refused connection the test expects; the Linux test workflow no longer applies that configuration to the test steps, and focused run `42746049933` passes it.

`local_compaction_retries_preserve_instructions_and_tool_metadata::metadata_enabled` runs close to its 60-second limit on upstream's version on our build server as well and times out on loaded runners (34-patch run `42712983966`). See [upstream-failure-comparison.md](../../../../docs/upstream-failure-comparison.md).

## Rebase onto rust-v0.167.0

`latest-releases-1.patch`, `latest-releases-2.patch`, `serde-saphyr.patch`, `transitive-updates.patch` and the regenerated-outputs patch (now folded into the patches above) needed conflict resolution; `compatible-updates.patch` applied after its lockfile was regenerated. Beyond the conflicts, the rebase needed these source changes: `latest-releases-1.patch` adds `register_with_interest` in `exec-server/src/server/missing_watch.rs` for tokio 1.54's `AsyncFd`, and `release-adaptations.patch` adapts tokio-util's `Bytes::from` and the OpenTelemetry data in the exec-server harness tests. `AsyncFd::new` is deprecated at this base, so the queue does not compile between `compatible-updates.patch` and `latest-releases-1.patch`.

## Rebase onto rust-v0.171.0

Every patch's `Cargo.lock` was regenerated with lockfile-only commands (`cargo update -p NAME --precise VERSION`), and `cargo update --workspace --locked` passes after each one. No native build has run.
- `compatible-updates.patch`: bumps that `rust-v0.171.0` already reaches are gone. image, moxcms and tiff stay where upstream has them, because upstream pins `image =0.25.9` in `utils/image` (openai/codex#61341).
- `latest-releases-1.patch`: rmcp stays at upstream's `=3.6.0`. reqwest 0.13's HTTP client uses the features `gzip`, `json`, `rustls`, `stream` and `zstd`. The Windows sandbox's random password is ported to rand 0.10's `SysRng`, and schemars 1 is ported in the new upstream code in `protocol` (`items` and `display.rs`), `features` (`feature_configs.rs`) and history notes (a `x-keep-null` marker with `remove_null_variants`). On `rust-v0.180.0` it also adapts `MountSnapshot::from_plan` in `linux-sandbox/src/helper_mounts.rs`, which serialized into the hasher: sha2 0.11 hashers do not implement `std::io::Write`, so the patch serializes to bytes and hashes them (without this, the Linux build fails, platform lint run [52771864058](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52771864058)). The patch no longer carries the generated schemas, bindings and SDK models.
- `serde-saphyr.patch`: upstream's lockfile already reaches newer serde-saphyr, granit-parser and annotate-snippets releases.
- `release-adaptations.patch`: the `web_search` `literature_search_and_open` and `thread_sample` `sample_inherits_parent_context` snapshots keep upstream's tool hashes, which need regenerating.
- `transitive-updates.patch`: upstream openai/codex#59219 builds zstd-sys from Bazel's `@zstd` and deleted `patches/zstd-sys_windows_msvc_include_dirs.patch`, so that hunk is gone. The zruntime annotation uses `annotation_select`, the `rules_rs` 0.2.3 API, as upstream openai/codex#60507 did.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `compatible-updates.patch`: RED PROVEN for the serde_json lock entry. Red phase: the `cargo-deny` job of the repository checks fails on upstream's version plus the queue with `serde_json 1.0.154` at `codex-rs/Cargo.lock:1080` (RUSTSEC-2026-0649, -0650 and -0659) on our build server (run 48584826379, job 149288187883); the same job passes with `serde_json 1.0.157` (final run recorded in `CHANGELOG.md`). The rest of the patch is a dependency and lock bump; its generated outputs are covered by the stale-output check.
- `latest-releases-1.patch`: EXEMPT. Dependency and lock bump; the generated outputs are covered by the stale-output check.
- `latest-releases-2.patch`: EXEMPT. Generated output, covered by the stale-output check.
- `serde-saphyr.patch`: RED RECORDED ON AN OLDER BASE (not re-run on rust-v0.174.0). serde_yaml 0.9.34 and serde_norway 0.9.42 fail the dependency lint leg with nine `dangerous_implicit_autorefs` errors under Rust 1.99 (run 42537177622, job 128903960450, upstream's version plus earlier queue patches on our build server). Not re-run on rust-v0.174.0: a queue without this patch does not apply because `release-adaptations.patch` edits the `Cargo.lock` lines it rewrites.
- `release-adaptations.patch`: HAS RED (older base, not re-run). Failures 42759554553 and 42765976756 are recorded in this directory's README for the older base; not re-run on rust-v0.174.0.
- `transitive-updates.patch`: EXEMPT. Bazel label adaptation to the dependency bumps; the Bazel failures it fixes are recorded in this directory's README.

### zbus-advisory.patch

Moves the `codex-tui` manifest's `zbus` from 6.6.0 to 6.9.0 in `Cargo.toml`, `Cargo.lock` and `MODULE.bazel.lock`, which adds `zocket` and `zoter` from the same publisher. RUSTSEC-2026-0724 covers every `zbus` before 6.9.0. The test is the `cargo-deny` job of `baseline-repo-checks.yml`: without the patch it reports the advisory on 6.6.0 and on 4.4.0, and with it the job passes. `keyring` 3.6 requires `zbus` 4.4.0, for which no fixed release is listed, so the patch also ignores the advisory in `deny.toml` and `audit.toml` (owner decision, 2026-12-27). Remove the exception when `keyring` no longer requires `zbus` 4; while it stands, it also hides this advisory for any other `zbus`. `MODULE.bazel.lock` is not updated.

On `rust-v0.180.0`, `linux-sign-in-storage/secret-service-6.patch` removes `zbus` 4 and that exception, and the lock file
moves of the dependency patches are in `regenerated-outputs/regenerate-cargo-lock.patch`.


### tiny-http-advisory.patch

Moves `tiny_http` from 0.12.0 to 0.12.2 in `Cargo.lock` and adds the 0.12.2 entry to `MODULE.bazel.lock`. RUSTSEC-2026-0729 and RUSTSEC-2026-0730 cover 0.12.0 and are fixed from 0.12.2, which crates.io published on 2026-12-28. Upstream `rust-v0.174.0` locks 0.12.0. `MODULE.bazel.lock` keeps its `tiny_http_0.12.0` entry beside the new one: the `wasm_bindgen` tool lockfile inside Bazel's `rules_rs` still lists 0.12.0, so without the entry Bazel writes it back and the voice build fails its unchanged-checkout check (run `52533139504`). That tool is not part of the published programs. The test is the `cargo-deny` job of `baseline-repo-checks.yml`: without the patch it fails on both advisories (job `162512142198` of run `52526896284`).

### zbus-6.10-advisory.patch

Moves `zbus` from 6.9.0 to 6.10.0 in `Cargo.lock` and `MODULE.bazel.lock`, with the `zbus_macros`, `zbus_utils`, `zruntime` and `zocket` releases it needs. RUSTSEC-2026-0740 covers 6.9.0 and is fixed from 6.10.0. The same advisory covers the `zbus` 4.4.0 that `keyring` 3.6 requires, which this patch does not change. Bazel wrote the `MODULE.bazel.lock` entries (run `52690834119`, `baseline-platform-lints.yml` with `generators=bazel-lock`). The test is the `cargo-deny` job of `baseline-repo-checks.yml`: without the patch it reports the advisory on 6.9.0 (run `52686860299`), and with it the job no longer reports 6.9.0 or 6.10.0 (run `52691414921`). The job still fails in that run, on the advisories for `zbus` 4.4.0 and `zvariant` 4.2.0. `linux-sign-in-storage` removes those versions.

### zbus-deadlock-advisory.patch

Moves `zbus` from 6.11.1 to 6.12.0 in `Cargo.lock` and `MODULE.bazel.lock`, with the `zbus_macros` and `zbus_utils` releases it needs, and raises the `codex-tui` requirement to 6.12.0. RUSTSEC-2026-0752 covers 6.11.1 and is fixed from 6.12.0. The test is the `cargo-deny` job of `baseline-repo-checks.yml`, which reports the advisory without the patch ([rehearsal](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53094043217)) and passes with it ([run](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53095473735)). Bazel wrote the `MODULE.bazel.lock` entries ([run](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53095471320)).

### eventsource-stream-bom.patch

`eventsource-stream` 0.2.3 panics on a server-sent event stream that starts with a byte order mark (RUSTSEC-2026-0733), and crates.io lists no fixed release. Codex reads model responses with it. The patch points `[patch.crates-io]` at the one commit that [jpopesculian/eventsource-stream#10](https://github.com/jpopesculian/eventsource-stream/pull/10) adds to 0.2.3, pinned by revision, and allows that repository in `deny.toml`. Remove it once a release contains the fix. The test is `byte_order_mark_before_the_first_event_is_skipped` in `codex-api`.
