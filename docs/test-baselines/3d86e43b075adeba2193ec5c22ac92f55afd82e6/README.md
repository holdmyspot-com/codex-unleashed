# Baselines for upstream rust-v0.172.0

| Files | Source run | Executed / failed |
| --- | --- | --- |
| `linux.json`, `linux-remote.json` | 45931817310 (unpatched, write_baseline) | 25392/7, 25392/157 |
| `windows-x86_64.json` | 45949560085 (unpatched) | 23981/7, 3 timed out |
| `windows-aarch64.json` | [46617987093](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/46617987093) (unpatched, 11 shards) | 23981/14, 9 timed out |
| `windows-bazel-gnullvm-shard-1.json` | 45949570933 (unpatched) | 83/5 |
| `windows-bazel-gnullvm-shard-2.json` | 45949570933 (unpatched) | 85/0 |
| `windows-bazel-gnullvm-shard-3.json` | 45949570933 (unpatched) | 99/13 |
| `windows-bazel-gnullvm-shard-4.json` | 45949570933 (unpatched) | 98/0 |
| `linux-bazel-shard{1,2,3}.json` | 45987467362 (unpatched, write_baseline, three shards) | 114/0, 67/2, 197/6 |
| `windows-bazel-msvc-shard-1.json` | 45987100495 (unpatched, two MSVC shards) | 154/27 |
| `windows-bazel-msvc-shard-2.json` | 45987100495 (unpatched, two MSVC shards) | 151/0 |
