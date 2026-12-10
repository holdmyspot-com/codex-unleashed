# Create the WinGet daemon fixture's CODEX_HOME directory

- Issue: none filed; this repairs the deferred CP1 Windows fixture failure recorded in [windows-native-runtime-results.json](../../../../docs/evidence/windows-native-runtime-results.json).
- Applies to: upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`. No downstream prerequisites.

## Intent

`winget_package_starts_and_reselects_daemon` sets `CODEX_HOME` to a path inside its temporary directory but never creates it. A set `CODEX_HOME` must name an existing directory, so every daemon command fails with `failed to resolve CODEX_HOME` on a non-elevated runner before the daemon behavior runs. Elevated runners return before the assertions. The patch creates the directory; the daemon behavior under test is unchanged.

## Verification

Red: upstream's version on our build server, runs `40758471648` (x86-64) and its ARM64 counterpart in the evidence file fail with that error as a standard user.

Green, from the patched upstream `codex-rs` directory on Windows as a non-elevated user:

```sh
cargo nextest run -p codex-cli --test app_server_daemon_windows -E 'test(=winget_package_starts_and_reselects_daemon)'
```

The test is expected to pass on x86-64 and ARM64.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `create-codex-home.patch`: HAS RED (older base, not re-run). Red recorded on an older base (winget run 40758471648, x64, and its ARM64 counterpart); not re-run on rust-v0.174.0.
