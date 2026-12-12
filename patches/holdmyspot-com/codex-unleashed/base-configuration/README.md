# Shared Codex Unleashed configuration table

- Applies to: upstream `openai/codex` tag `rust-v0.174.0`, commit `2d42293d1d32079068f1e4ed8aa70fdbf146ec01`. No downstream prerequisites.

## Intent

Codex Unleashed features need project settings. Each feature owns its typed fields in one optional `codex_unleashed` table instead of adding top-level `config.toml` keys. The table starts empty and rejects undeclared settings, like the rest of `config.toml`. The published `core/config.schema.json` includes the table, because upstream's `config_schema_matches_fixture` test compares the fixture with the generated schema.

## Verification

From the patched upstream checkout root:

```sh
cd codex-rs && cargo nextest run -p codex-config -p codex-core -E 'test(/codex_unleashed|config_schema_matches_fixture/)'
just fmt-check
```

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `codex-unleashed-configuration.patch`: RED PROVEN. Without the `codex_unleashed` table the two strict-schema tests fail; with it they pass (run 48482699659).
