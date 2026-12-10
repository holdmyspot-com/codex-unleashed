# Keep protected paths in place inside writable MXC roots

## Configure protected workspaces

- Give commands with different file permissions separate writable working directories and separate temporary
  directories. Align permissions on shared trees when commands need to work in the same location.
- Keep protected paths and their containing directories in place while sandboxed commands are running. Stop the
  affected commands before moving a protected tree, then update their policies for the new paths before relaunching.
- Plan for commands to write inside explicitly writable child directories. Creating entries directly in a guarded
  parent can fail even when writes inside its writable children succeed.

MXC applies these restrictions to the sandboxed command. An unrestricted host process can still move protected
paths while the command runs.

- Applies to: upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`. The
  patch changes only `codex-rs/mxc-sandbox/src/policy.rs` and `policy_tests.rs`, which no earlier queue entry changes,
  so it applies after any prefix of the queue. See the [patch queue](../../../README.md) for its current position.

## Intent

The Windows MXC launcher grants every writable root recursively. When a read-only or denied path (for example `.git`
or `.codex`) lies inside a writable root, a sandboxed command could still rename or delete a directory that contains
the protected path and so replace it. `build_request` now finds each existing protected path inside a writable root
and replaces the grant on each ancestor directory between the root and the protected path with a read-only guard of
that directory plus a writable grant for each child that is neither protected nor itself an ancestor. It repeats this
for the ancestor children. The protected path stays where it is and its siblings stay writable.

- A guarded directory that cannot be listed fails the launch with `PolicyError::EnumerateGuardedDirectory`, which
  names the directory.
- Directories that are unreadable and lie above a writable root stay ungranted, as before.
- A protected path that does not exist yet guards nothing. This is an accepted limitation: such a path is created by
  the next launch's own preparation step, and until then its existing ancestors can be renamed.
- The guard also covers a writable root that is the direct parent of a protected path. New entries directly in a
  guarded directory are blocked by the read-only guard. The user accepted this consequence.

## Verification

The new and updated unit tests are in `codex-rs/mxc-sandbox/src/policy_tests.rs`:

```sh
cargo test -p codex-mxc-sandbox
```

On the pinned `mxc-sdk` revision `b21120168d70befe12356411423266bfef168446` on a hosted `windows-11-arm` runner (run
`44324069858`), the new tests with `policy.rs` from upstream's version on our build server pass 19 and fail 6 (three updated existing expectations
and three new tests), and with this patch all 26 pass. The same session drove the product launcher through 1,059
sandboxed operations. Without the patch, the operations disagreed with the expected results, including successful
renames of ancestors of protected paths. With the patch, no operation differed from its expected result. The other
platforms' unit tests, including the Unix-only broken-link case, have not been run. This receipt covers the pinned
SDK and the earlier tested source composition on Windows 11 ARM64. Native x64 and full Codex launch verification
remain open.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `guard-protected-ancestors.patch`: RED PROVEN (compile level). With the patch's production change removed and its tests kept, the mxc-sandbox tests fail to compile on upstream's version on our build server (run 48483126478: unresolved `partition_guarded_directory` and `PolicyError::EnumerateGuardedDirectory`); with the patch all 27 mxc-sandbox tests pass (run 48483129874).
