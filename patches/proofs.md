# Patch test results

One row for each result of a patch's test, with the patch applied or left out.

| Patch | Patch SHA-256 | Upstream tag | Platform | Test | Patch applied | Result | Repository commit | Run |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| exec-output-pipes/close-output-on-exit.patch | ac4a4803d64eeab787c4ef44da55800d56414969329802caeea06adc376e4768 | rust-v0.180.0 | x86_64-pc-windows-msvc | suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs | no (test added without the fix) | failed | 657b284c74 | [53094527644](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53094527644) |
| exec-output-pipes/close-output-on-exit.patch | ac4a4803d64eeab787c4ef44da55800d56414969329802caeea06adc376e4768 | rust-v0.180.0 | aarch64-pc-windows-msvc | suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs | no (test added without the fix) | failed | 8acf245a8e | [53110031420](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53110031420) |
| exec-output-pipes/close-output-on-exit.patch | ac4a4803d64eeab787c4ef44da55800d56414969329802caeea06adc376e4768 | rust-v0.180.0 | aarch64-pc-windows-msvc | suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs | yes | passed | 8acf245a8e | [53110031420](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53110031420) |
| exec-output-pipes/close-output-on-exit.patch | ac4a4803d64eeab787c4ef44da55800d56414969329802caeea06adc376e4768 | rust-v0.180.0 | x86_64-pc-windows-msvc | suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs | no (test added without the fix) | failed | 8acf245a8e | [53111157603](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53111157603) |
| exec-output-pipes/close-output-on-exit.patch | ac4a4803d64eeab787c4ef44da55800d56414969329802caeea06adc376e4768 | rust-v0.180.0 | x86_64-pc-windows-msvc | suite::plugin_sync::output_closes_while_the_plugin_sync_git_still_runs | yes | passed | 8acf245a8e | [53111157603](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/53111157603) |
