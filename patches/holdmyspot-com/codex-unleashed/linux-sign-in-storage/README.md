# Sign-ins without zbus 4

- Applies to: the queue through `release-build-warnings/unreported-cargo-deny-exceptions.patch`, on upstream
  `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: none; the patch changes `codex-rs/keyring-store`, the `keyring` dependency of
  `codex-rs/rmcp-client` and the advisory ignore lists.
- Advisories: [RUSTSEC-2026-0740](https://rustsec.org/advisories/RUSTSEC-2026-0740),
  [RUSTSEC-2026-0741](https://rustsec.org/advisories/RUSTSEC-2026-0741).

## Intent

`keyring` 3.6 reaches the Secret Service on Linux through `zbus` 4, which has both advisories and no fixed 4.x release.
On Linux, FreeBSD and OpenBSD, `codex-keyring-store` reaches the Secret Service through `secret-service` 6 instead. It
searches for and writes items with the attributes that `keyring` 3.6.3 used, so that sign-ins saved earlier stay
visible. `keyring` keeps only its kernel keyring feature on Linux and no store of its own on FreeBSD and OpenBSD.

`keyring`'s `crypto-rust` feature goes too. It applies only to `keyring`'s Secret Service stores, none of which is
enabled, and it alone kept `zbus` 4 in `Cargo.lock`, which `cargo audit` reads. The ignore entries for the `zbus` 4
advisories are removed.

On FreeBSD and OpenBSD a replaced default credential builder, such as `keyring`'s mock, has no effect. CI builds no
FreeBSD or OpenBSD program, so that code is neither compiled nor tested.

## Verification

```
cargo nextest run -p codex-keyring-store
cargo deny check advisories
cargo audit
```

Neither dependency check may report `zbus` 4 or `zvariant` 4, and `Cargo.lock` with the whole queue applied holds no
`zbus` 4.

The `cargo-deny` job of `baseline-repo-checks.yml` reports both advisories on the queue without this patch and the lock
patch ([run 52771849844](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52771849844)), and passes on the
whole queue ([run 52771339720](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52771339720)).

## Needs a real desktop

The tests use a stand-in for the Secret Service. Reading a sign-in saved by an earlier release through a real Secret
Service needs a Linux desktop, which no CI runner provides.
