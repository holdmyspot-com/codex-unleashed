# kill-launcher-with-codex

Ends MXC sandboxed commands when the Codex process that launched them dies.

**Failing condition.** With `[windows] sandbox = "mxc"`, terminating only the outer `codex.exe`
(`TerminateProcess`) leaves the MXC launcher and its command running until the command ends by itself.
Observed on Windows 11 arm64, build 26200.

**Why the fix covers it.** MXC holds the command in a kill-on-close job that belongs to the launcher,
and nothing ended the launcher when its parent died: `kill_on_drop` runs only while the parent is
alive. The launcher waits on its parent's process handle, which Windows signals however the parent
ends, and then exits. The exit closes the job, which ends every process of the command. Every code
path that launches MXC runs this launcher, so `codex sandbox` and commands inside a session are both
covered. A launcher that cannot watch its parent fails, which also ends the command.

**Test.** Package `codex-cli`, test binary `sandbox_mxc`,
`killing_codex_sandbox_ends_the_mxc_command`. It starts `codex sandbox` with a command that waits on
standard input, terminates `codex.exe` alone, and requires the command's output pipe to close within
10 seconds. It skips where native MXC is unavailable, which includes the Windows x64 runners, so it
runs on Windows arm64.

RED PROVEN on Windows arm64 (run 51805853821): with `mxc-sandbox/src/native.rs`, `src/lib.rs` and `Cargo.toml`
restored to their state without this patch, the test fails on both tries; with the patch it passes.
