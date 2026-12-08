# Release builds use 8 codegen units

Release builds set `CARGO_PROFILE_RELEASE_CODEGEN_UNITS=8`. Upstream's release profile uses 4.
The variable sits next to `CARGO_PROFILE_RELEASE_SPLIT_DEBUGINFO` in `upstream-auto-release.yml`,
`baseline-release-builds.yml`, `baseline-release-followup.yml` and `diagnose-cargo-fingerprints.yml`.

## Why

A cold Linux release build took about two hours. `codegen-units` sets how many pieces rustc splits each crate
into for code generation. More pieces compile in parallel and use more memory. Fewer pieces give the optimizer
more code at once, which can make the binary slightly faster or smaller. Upstream chose 4. Changing it changes
the compiled output, so the owner approved the change on 2026-12-08, accepting that the binaries no longer match
upstream's byte for byte.

## Benchmark

Workflow `measure-codegen-units.yml` (branch `measure/codegen-units`, since deleted; its results are recorded
here). Each job built the patched upstream tree cold for `x86_64-unknown-linux-musl` on its own GitHub-hosted
Linux runner (4 CPUs, 16 GB, 12 GB swap) with 2 Cargo jobs, overriding only
`CARGO_PROFILE_RELEASE_CODEGEN_UNITS`. One job per setting. Times are the whole job, including about
10 minutes of setup.

| codegen-units | Run 1 (`48116513331`) | Run 2 (`48149696600`) |
|---|---|---|
| 1 | 6,450 s (107.5 min) | 6,030 s (100.5 min) |
| 2 | 6,453 s (107.6 min) | 6,292 s (104.9 min) |
| 4 (upstream) | 7,287 s (121.5 min) | 6,922 s (115.4 min) |
| **8** | **5,907 s (98.5 min)** | **5,787 s (96.5 min)** |
| 16 | 6,244 s (104.1 min) | 6,035 s (100.6 min) |

- 8 was fastest in both runs and 4 slowest in both. 8 saved 1,380 s (19%) in run 1 and 1,135 s (16%) in run 2
  against 4.
- 1, 2 and 16 landed between 8 and 4, within a few minutes of each other. Run-to-run noise looks like several
  minutes, so only the gap between 8 and 4 is established.
- Every setting finished with 2 Cargo jobs. The lowest free memory was about 1.2-1.7 GB of 16 GB.

## Not measured

- macOS and Windows builds, which now use 8 too. Check the time and memory of the first release.
- The size and speed of the resulting binaries.
- Whether the saving holds once the compiled-state cache is warm.
