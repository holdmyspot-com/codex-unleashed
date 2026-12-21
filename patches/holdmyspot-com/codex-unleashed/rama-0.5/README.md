# rama 0.5

`network-proxy.patch` moves `codex-network-proxy` from rama `0.3.0-alpha.4` to rama `0.5.0` (released 2026-12-13). rama 0.5 uses hickory 0.26.3 and `time` 0.3.55, so the lockfile no longer holds `hickory-proto` 0.25.2 (RUSTSEC-2026-0118 and -0119) and the 17 hickory advisory exceptions in `deny.toml` are removed.

## What changes

- `codex-network-proxy`: the proxy, SOCKS5 server, DNS, TLS and request-context code use the 0.5 APIs (`ProxyTarget`, `StreamForwardService` and `PeekStream` are gone; a new `request_context.rs` carries what `ProxyTarget` carried). Behavior is unchanged.
- rama 0.5 requires rustls 0.23.49 or newer (the lockfile had 0.23.46). That release deprecates `ClientConfig::builder()` and `ServerConfig::builder()`, and the workspace denies warnings, so every call site in `codex-http-client`, `codex-websocket-client`, `codex-api`, `codex-model-provider`, `codex-aws-auth`, `codex-exec-server` and the `codex-core` tests now calls `builder_with_provider()` with the provider it already used (the process default, falling back to aws-lc-rs; tests use aws-lc-rs). `codex-tcp-tunnel` also changes from `rustls::crypto::ring::default_provider()` (deprecated in 0.23.49) to the aws-lc-rs provider the workspace already enables. `BuildCustomCaTransportError` gained `ConfigureRustlsProtocolVersions` because the protocol-version call is now fallible.

## Tests

The patch leaves the workspace crates' versions in `Cargo.lock` at `0.0.0`, as upstream's lockfile has them; the release build aligns them afterwards.

The patch changes no behavior, so the existing suites are its tests; they do not compile on upstream's code with the 0.5 dependencies, and upstream's tests pass with it.

Local run on the tree with patches 1-159 (Linux, 2026-12-21): `cargo clippy --all-targets -D warnings` on the seven edited crates and on `codex-tcp-tunnel` passed; `cargo test` passed with `codex-network-proxy` 372 + 3, `codex-http-client` 128 + 10, `codex-websocket-client` 18 (0 failed). Not run locally: `codex-core` (cannot build here) and `cargo deny` (not installed); the macOS-only `build_unix_connector` was not compile-checked.
