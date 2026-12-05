# Memory-exhaustion protection audit

Job 144529981252 ("The hosted runner lost communication with the server") was a hosted runner lost to memory exhaustion: no
log, no diagnosis. This audit covers every job in every `.github/workflows/*.yml`, including reusable (`workflow_call`)
workflows and diagnostic or proof workflows. `.github/scripts/verify-oom-protection.py` regenerates the table below
(`--table`) and the `oom-protection-check` workflow fails when any job lacks the protection. Verified 83 of 83 jobs in 36 workflows.

## Before the change

Of 82 jobs, 9 only call a reusable workflow (`uses:`), so 73 jobs have steps. At the starting commit, 12 of the 73 had
sizing (`fit-build-resources.sh` or `fit-linux-build-memory.sh`) and 5 ran a step under `run-memory-limited.sh`, 3 of them
with sizing. All 12 sized jobs and all 5 wrapped jobs are among the 27 that compile, link, test or lint Rust or C/C++; 3 had both, so
15 of the 27 had no sizing and 22 had no wrapper. The unsized ones include the Linux test shards, every lint job except the three clippy jobs that were sized, the
focused-runtime jobs, the sandbox fixture, the argument-comment-lint package job, the release follow-up and the voice
runtime builds. All 73 jobs had no guard: a runner lost to memory left no sample in any log.

## Protection

1. **Guard, every job.** The `.github/actions/oom-guard` composite action runs `.github/scripts/oom-guard.sh start`. It copies
   the memory scripts to `$RUNNER_TEMP/oom-guard`, where a job's later steps run them after an upstream checkout has
   cleaned the workspace. On Linux it sets the runner's own processes to `oom_score_adj` -1000, so the kernel kills a
   build or test process, which fails the job with a log, instead of the runner, and it starts
   `stream-memory-samples.sh`, which writes memory, swap, the largest process, the load, the free disk space and the I/O and memory pressure into the live log every 30 seconds.
   On macOS and Windows it prints the memory total and pressure or commit limit at the start of the job. Jobs with no
   checkout of this repository get a sparse `.github` checkout first.
2. **Sizing, every job that compiles, links, tests or lints Rust or C/C++.** `fit-build-resources.sh apply <class> <dir>`
   caps `CARGO_BUILD_JOBS` to the runner's memory, adds swap (Linux) or a page file (Windows) and frees Linux disk, and it
   fails before Cargo starts, with the numbers, when the disk cannot fit the build. Class `release` covers release
   builds, `test` covers test-profile archive builds, and `check` covers lints and the test shards that only run an archive.
3. **Memory-limited wrapper, wherever the command can be wrapped.** `run-memory-limited.sh` limits the command and exits
   137 with an `::error::` line on memory exhaustion. The macOS and Windows test scripts (`macos-nextest.sh`,
   `run-windows-selected-test.sh`) and `build-upstream-release.sh` call it themselves.
4. **Check.** `verify-oom-protection.py` requires the guard before any heavy step in every job (a calling job is
   protected when the local workflow it calls is), and for each job that `HEAVY_JOBS` classifies as compiling or testing,
   a sizing step and either the wrapper or a recorded reason it cannot be wrapped. It also fails when a job whose
   commands look like a compile is not classified, when a classification has gone stale, and when a workflow calls a
   reusable workflow from another repository, which it cannot verify.

## What could not be fully protected

| Where | Unprotected part | Why | Protection that applies instead |
| --- | --- | --- | --- |
| `baseline-package-smoke.yml` `package`, `upstream-auto-release.yml` `compile` and `package-intel`, and the upstream-action steps of `package` | `build-codex-packages` and `build-cargo-package-binaries` | Upstream's composite actions run Cargo inside the action, so a command cannot be prefixed with `run-memory-limited.sh` | Sizing before the action (Linux package-smoke sizes with `fit-linux-build-memory.sh`), plus the guard's OOM score and live samples on Linux |
| `baseline-linux-focused-runtime.yml` `test` | The test build and run | The retained remote-session client builds and runs the test through its own shell, outside any command the workflow starts | Sizing, plus the guard |
| `upstream-auto-release.yml` `package` and `voice-intel` on Windows | The voice runtime build | The Windows build sets `SystemRoot` and the processor architecture, which the limiter's PowerShell host would inherit and which break it; the build therefore runs without the wrapper | Sizing with a page file |
| `baseline-windows-focused-runtime.yml` `test` | The test run | `run-windows-runtime-standard-user.ps1` runs the tests under a temporary local standard-user account through its own launcher, a separate process tree that the limiter does not wrap; the Cargo compile that precedes it runs under the wrapper | Sizing and the guard |
| macOS and Windows jobs | A live-log memory sampler | `stream-memory-samples.sh` reads Linux's `/proc`; a lost macOS or Windows runner leaves only the start-of-job snapshot | The wrapper's watchdog and the sizing's page file, for the heavy jobs |

Light jobs (releases, checkouts, reports, cache pruning, Java and Maven tooling, CodeQL with `build-mode: none`, runner
probes) compile no Rust or C/C++, so the guard is their whole protection: it keeps the runner out of the kernel's
out-of-memory choice and records memory in the live log of Linux jobs, which is where a lost runner leaves no other
evidence.

## Per-job table

Guard: the job runs the oom-guard action. Compiles or tests: `HEAVY_JOBS` classifies the job. Sizing: a
`fit-build-resources.sh apply` or `fit-linux-build-memory.sh` step. Wrapper: a step runs under `run-memory-limited.sh`,
directly or through a repository script that does.

| Workflow | Job | Guard | Compiles or tests | Sizing | Memory-limited wrapper | Verdict |
| --- | --- | --- | --- | --- | --- | --- |
| baseline-argument-comment-lint.yml | package | yes | yes | yes | yes | ok |
| baseline-linux-extra-tests.yml | test | yes | yes | yes | yes | ok |
| baseline-linux-focused-runtime.yml | test | yes | yes | yes | not possible: The retained remote-session client builds and runs the test through its own shell, outside any command this workflow starts; sizing caps Cargo's jobs and adds swap for it | ok |
| baseline-linux-tests.yml | archive | yes | yes | yes | yes | ok |
| baseline-linux-tests.yml | shard | yes | yes | yes | yes | ok |
| baseline-linux-tests.yml | results | yes | no | not needed | not needed | ok |
| baseline-macos-capacity.yml | inspect | yes | no | not needed | not needed | ok |
| baseline-macos-focused-runtime.yml | test | yes | yes | yes | yes | ok |
| baseline-macos-lints.yml | clippy | yes | yes | yes | yes | ok |
| baseline-macos-tests.yml | plan | yes | no | not needed | not needed | ok |
| baseline-macos-tests.yml | archive | yes | yes | yes | yes | ok |
| baseline-macos-tests.yml | shard | yes | yes | yes | yes | ok |
| baseline-macos-tests.yml | report | yes | no | not needed | not needed | ok |
| baseline-package-smoke.yml | package | yes | yes | yes | not possible: Upstream's composite action runs Cargo itself, so run-memory-limited.sh cannot wrap it; sizing caps Cargo's jobs and adds paging capacity before it runs | ok |
| baseline-platform-lints.yml | clippy | yes | yes | yes | yes | ok |
| baseline-platform-lints.yml | regenerate | yes | yes | yes | yes | ok |
| baseline-release-builds.yml | select | yes | no | not needed | not needed | ok |
| baseline-release-builds.yml | build | yes | yes | yes | yes | ok |
| baseline-release-builds.yml | smoke | yes | no | not needed | not needed | ok |
| baseline-release-builds.yml | continue | yes | no | not needed | not needed | ok |
| baseline-release-builds.yml | prune-caches | through .github/workflows/cache-retention.yml | - | - | - | ok |
| baseline-release-followup.yml | build | yes | yes | yes | yes | ok |
| baseline-repo-checks.yml | cargo-fmt | yes | no | not needed | not needed | ok |
| baseline-repo-checks.yml | cargo-shear | yes | no | not needed | not needed | ok |
| baseline-repo-checks.yml | verify-scripts | yes | no | not needed | not needed | ok |
| baseline-repo-checks.yml | formatting | yes | no | not needed | not needed | ok |
| baseline-repo-checks.yml | cargo-deny | yes | no | not needed | not needed | ok |
| baseline-repo-checks.yml | codespell | yes | no | not needed | not needed | ok |
| baseline-sandbox-fixture.yml | probe | yes | yes | yes | yes | ok |
| baseline-windows-focused-runtime.yml | test | yes | yes | yes | yes | ok |
| baseline-windows-lints.yml | clippy | yes | yes | yes | yes | ok |
| baseline-windows-tests.yml | plan | yes | no | not needed | not needed | ok |
| baseline-windows-tests.yml | archive | yes | yes | yes | yes | ok |
| baseline-windows-tests.yml | shard | yes | yes | yes | yes | ok |
| baseline-windows-tests.yml | report | yes | no | not needed | not needed | ok |
| blob-size-policy.yml | check | yes | no | not needed | not needed | ok |
| cache-package-transfer.yml | transfer | yes | no | not needed | not needed | ok |
| cache-package-transfer.yml | consume | yes | no | not needed | not needed | ok |
| cache-package-transfer.yml | cleanup | yes | no | not needed | not needed | ok |
| cache-registry-diagnostic.yml | inspect | yes | no | not needed | not needed | ok |
| cache-retention.yml | prune | yes | no | not needed | not needed | ok |
| cleanup-owned-cache-fixtures.yml | cleanup | yes | no | not needed | not needed | ok |
| codeql.yml | analyze | yes | no | not needed | not needed | ok |
| diagnose-cargo-fingerprints.yml | diagnose | yes | yes | yes | yes | ok |
| diagnose-helper-processes.yml | diagnose | yes | no | not needed | not needed | ok |
| migrate-private-cache.yml | migrate | yes | no | not needed | not needed | ok |
| oom-protection-check.yml | verify | yes | no | not needed | not needed | ok |
| release-checkpoint-tests.yml | select | yes | no | not needed | not needed | ok |
| release-checkpoint-tests.yml | verify | yes | no | not needed | not needed | ok |
| reproduce-release.yml | compile | yes | yes | yes | yes | ok |
| reproduce-release.yml | reproduce | yes | yes | yes | yes | ok |
| runner-debug-smoke.yml | select | yes | no | not needed | not needed | ok |
| runner-debug-smoke.yml | probe | yes | no | not needed | not needed | ok |
| runner-signal-probe.yml | probe | yes | no | not needed | not needed | ok |
| source-cache-runtime.yml | cleanup | through .github/workflows/cleanup-owned-cache-fixtures.yml | - | - | - | ok |
| source-cache-runtime.yml | select | yes | no | not needed | not needed | ok |
| source-cache-runtime.yml | verify | yes | no | not needed | not needed | ok |
| tooling-ci.yml | verify | yes | no | not needed | not needed | ok |
| update-badges.yml | update-badges | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | unit-tests | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | detect | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | draft-status | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | patch-check | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | platform-lints | through .github/workflows/baseline-platform-lints.yml | - | - | - | ok |
| upstream-auto-release.yml | macos-lints | through .github/workflows/baseline-macos-lints.yml | - | - | - | ok |
| upstream-auto-release.yml | windows-lints | through .github/workflows/baseline-windows-lints.yml | - | - | - | ok |
| upstream-auto-release.yml | linux-tests | through .github/workflows/baseline-linux-tests.yml | - | - | - | ok |
| upstream-auto-release.yml | windows-tests | through .github/workflows/baseline-windows-tests.yml | - | - | - | ok |
| upstream-auto-release.yml | macos-nextest | through .github/workflows/baseline-macos-tests.yml | - | - | - | ok |
| upstream-auto-release.yml | release-builds | through .github/workflows/baseline-release-builds.yml | - | - | - | ok |
| upstream-auto-release.yml | report | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | compile | yes | yes | yes | not possible: Upstream's composite action runs Cargo itself, so run-memory-limited.sh cannot wrap it; sizing caps Cargo's jobs and adds paging capacity before it runs | ok |
| upstream-auto-release.yml | package | yes | yes | yes | yes | ok |
| upstream-auto-release.yml | voice-intel | yes | yes | yes | yes | ok |
| upstream-auto-release.yml | package-intel | yes | yes | yes | not possible: Upstream's composite action runs Cargo itself, so run-memory-limited.sh cannot wrap it; sizing caps Cargo's jobs and adds paging capacity before it runs | ok |
| upstream-auto-release.yml | publish | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | verify-install | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | verify-release | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | complete-draft | yes | no | not needed | not needed | ok |
| upstream-auto-release.yml | mark-latest | yes | no | not needed | not needed | ok |
| verify-dry-run-install.yml | helper-tests | yes | no | not needed | not needed | ok |
| verify-dry-run-install.yml | prepare | yes | no | not needed | not needed | ok |
| verify-dry-run-install.yml | consume | yes | no | not needed | not needed | ok |
