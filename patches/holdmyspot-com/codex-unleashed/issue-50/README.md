# Composer shortcut overlay platform fixture

- Applies to: the queue through `issue-48/wsl-explicit-pid-procfs.patch`, on upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`.
- Prerequisites: none; the patch changes `codex-rs/tui/src/bottom_pane/chat_composer.rs`, its `footer_state.rs` and tests.
- Tracking: https://github.com/holdmyspot-com/codex-unleashed/issues/50

## Intent

The footer's `is_wsl` was read from the host, so the shortcut-overlay paste-hint tests and snapshots changed with the
host: WSL shows the Ctrl+Alt+V hint, other hosts Ctrl+V. The patch adds a `#[cfg(test)] is_wsl` field to
`ChatComposer` (default false) that the footer uses under test, plus the test
`shortcut_overlay_paste_hint_uses_fixture_platform`.

## Needs a real WSL host

The snapshot behaviour on a real WSL host needs a WSL host, which no CI runner provides. It was not run.

## Red phase

- `composer-platform-fixture.patch`: RED PROVEN for the new test. Run 48602123775 (red phase, `footer_state.rs`
  restored): `shortcut_overlay_paste_hint_uses_fixture_platform` failed on both tries (the `is_wsl = true` case expects
  the WSL hint); the patched tree passed. The real-WSL red (existing snapshots failing on a WSL host) was not run.
