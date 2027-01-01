# macOS Builds Are Disabled Until January 2027

## Design Goals

- Spend no runner time or waiting on macOS builds while GitHub cannot run them.

## Guidance

Do not dispatch, rerun or wait on macOS builds (Intel `x86_64-apple-darwin` or Apple silicon `aarch64-apple-darwin`:
nextest, lints, voice, compile, package, baselines) until GitHub resolves
<https://github.com/orgs/community/discussions/211885#discussioncomment-20363545>. Leave the macOS jobs out of dry
runs, rehearsals and proofs (use the workflows' target and package-target inputs, or `skip_gates` where the workflow
offers it), do not count their absence as a failure, and do not add macOS-only probes or stress runs. This overrides
the rule that Linux, Windows and macOS must all be proven: a release or merge needs Linux and Windows only while this
rule stands. Revisit it in January 2027: check the discussion, then either re-enable macOS builds and remove this
section, or record why it stays.

Checked 2027-01-01: the discussion was still open, users reported runners not being acquired on 2026-12-28 through
2026-12-31, and one commenter said more macOS machines are planned for January. The section stays.
