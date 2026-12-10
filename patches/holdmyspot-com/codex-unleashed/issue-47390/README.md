# Expanded diff previews in the fullscreen transcript

- Issue: [openai/codex#47390](https://github.com/openai/codex/issues/47390)
- Applies to: upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.
- Prerequisite: [base-configuration/codex-unleashed-configuration.patch](../base-configuration/codex-unleashed-configuration.patch).

## Intent

The rich fullscreen transcript collapses each patch to a summary that the reader must expand by hand. With `codex_unleashed.expanded_diff_previews = true` and the `unleashed_expanded_diff_previews` feature enabled, patch cells show their full diff instead. The setting defaults to `false` and the feature to enabled, so both must allow it. Failed-apply diagnostics keep their existing disclosure, and detailed and raw modes are unchanged. `thread-manager-sample` builds a complete `Config`, so it sets the new field to `false`.

## Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-config -p codex-core -p codex-tui \
  -E 'test(/codex_unleashed|expanded_diff_previews|config_schema_matches_fixture|transcript_view::layout/)'
just fmt-check
```

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `expanded-diff-previews.patch`: RED PROVEN (compile level: the new tests do not compile without the production change). The new tests fail to compile on upstream's version plus the queue without the production change (missing `unleashed_expanded_diff_previews` field) and pass with it (run 48482722779).
