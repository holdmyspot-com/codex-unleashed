# Composer shortcut overlay platform fixture

- Applies to: the queue through `issue-48/wsl-explicit-pid-procfs.patch`, on upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`.
- Prerequisites: none; the patch changes `codex-rs/tui/src/bottom_pane/chat_composer.rs` and its tests.
- Tracking: https://github.com/holdmyspot-com/codex-unleashed/issues/50

## Intent

The footer's `is_wsl` was read from the host, so the shortcut-overlay paste-hint tests and snapshots changed with the
host: WSL shows the Ctrl+Alt+V hint, other hosts Ctrl+V. The patch gives `ChatComposer` an `image_paste_shortcut`
function that the footer calls. Under test it returns the Ctrl+V hint whatever the host is. The test
`shortcut_overlay_paste_hint_uses_fixture_platform` covers both hints.

## Needs a real WSL host

The snapshot behaviour on a real WSL host needs a WSL host, which no CI runner provides. It was not run.

## Red phase

- `composer-platform-fixture.patch`: RED PROVEN for the new test on `rust-v0.174.0`. Run 48602123775 (red phase, `footer_state.rs`
  restored): `shortcut_overlay_paste_hint_uses_fixture_platform` failed on both tries (the `is_wsl = true` case expects
  the WSL hint); the patched tree passed. The real-WSL red (existing snapshots failing on a WSL host) was not run.
