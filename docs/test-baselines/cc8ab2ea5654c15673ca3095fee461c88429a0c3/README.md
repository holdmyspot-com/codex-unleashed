# Baselines for upstream rust-v0.180.0

These files record what fails when the workspace tests run on upstream commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`
without our patches. A failure listed here is not caused by our patches. It does not show that upstream's own CI also
fails that test.

| Files | Source run | Executed / failed |
| --- | --- | --- |
| `linux.json`, `linux-remote.json` | [52786698117](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52786698117) | 28133/7, 28133/91 |
| `windows-x86_64.json` | [52772048402](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52772048402) | 26475/6 |
| `windows-aarch64.json` | [52772057849](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52772057849) | 26475/11, 4 timed out |

There are no macOS files: macOS builds are turned off.
