# Linux sign-ins without zbus 4

- Applies to: the queue through `release-build-warnings/unreported-cargo-deny-exceptions.patch`, on upstream
  `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: none; the patch changes `codex-rs/keyring-store` and the Linux keyring feature of
  `codex-rs/rmcp-client`.
- Advisories: [RUSTSEC-2026-0740](https://rustsec.org/advisories/RUSTSEC-2026-0740),
  [RUSTSEC-2026-0741](https://rustsec.org/advisories/RUSTSEC-2026-0741).

## Intent

`keyring` 3.6 reaches the Linux Secret Service through `zbus` 4, which has both advisories and no fixed 4.x release.
`codex-keyring-store` reaches the Secret Service through `secret-service` 6 instead. It searches for and writes items
with the attributes that `keyring` 3.6.3 used, so that sign-ins saved earlier stay visible. `keyring` keeps only its
kernel keyring feature on Linux.

## Verification

```
cargo nextest run -p codex-keyring-store
cargo tree -i zbus@4.4.0 --target x86_64-unknown-linux-gnu
```

The second command must find no package.

## Needs a real desktop

The tests use a stand-in for the Secret Service. Reading a sign-in saved by an earlier release through a real Secret
Service needs a Linux desktop, which no CI runner provides.
