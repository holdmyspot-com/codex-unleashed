# Deterministic release tar archives

- Applies to: upstream `openai/codex` tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`, after every patch listed before it in `patches/README.md`.
- Prerequisites: every earlier patch in `patches/README.md`.
- Patch: `deterministic-archives.patch`.

## Intent

Equivalent package trees must produce the same gzip and zstd tar bytes despite differences in filesystem owners, timestamps, directory modes, non-executable permission bits, or creation order. The symbols release archive uses the same gzip tar writer while preserving its `codex-symbols-<target>` root directory. ZIP output is unchanged and outside this patch's determinism guarantee.

## What changed

The package archive writer fixes gzip and tar metadata, sorts POSIX relative names, preserves file payloads, executable roles and symlink targets, and rejects unsupported special files. It uses the same normalized tar stream before the existing zstd compressor. The symbols archive caller now uses this writer instead of host `tar`.

## Verification

The focused tests compare gzip and zstd SHA-256 for separately staged equivalent trees, inspect extracted payloads and metadata, verify changed payloads change both archive digests, reject a FIFO, retain the Windows executable role, and exercise the symbols caller with equal payloads and different mtimes. These fixtures establish the archive assembly boundary only; they do not establish native build or published-release reproducibility.

## Shared package operations

- Applies after upstream tag `rust-v0.180.0`, commit `cc8ab2ea5654c15673ca3095fee461c88429a0c3`, and every patch listed before this one in `patches/README.md`, `deterministic-archives.patch` included.
- Patch: `shared-package-builder.patch`.

The Cargo package action and package assembly action use `.github/scripts/codex-package-operations.sh` for binary selection, profile setup, Cargo builds, symbol/PDB preparation, and both package variants. The standalone caller can invoke the same operations and receives the same fixed binary list, ordered Cargo arguments, platform branches, and package arguments. Rust setup, platform tool setup, Bazel builds, Python/uv setup, and smoke tests remain in their existing action steps.

Build and archive operations write separate result directories selected by the caller. The result format stores one-line metadata, fixed profile/export assignments, NUL-delimited command argument-vector records, and only the approved determining environment variables. Files inside a result directory are addressed relative to that explicitly supplied result-directory base. Historical command argument-vector records and environment observations preserve exact values for diagnostics; they are never path locators and must never be resolved or replayed as commands. Consumers construct fresh arguments through the shared operations. `completed` appears only after the operation and its records finish; a missing marker means the operation did not complete.

The records expose observed inputs at the operation boundary, including selected target/profile, inherited toolchain settings, source commit, final stripped bwrap digest, and actual command arguments. They do not prove that all dependency build-script-selected tools, SDKs, or prebuilt resources are captured. Native-input equivalence and clean binary reproduction require the later recorder work and are outside this patch's acceptance claim.

The focused Bash suite runs the real dispatcher with fixture executables and paths containing spaces. It checks selection and profile output, build/archive argument and environment forwarding, command order, final stripped-helper digest, failure status, and incomplete-result behavior. Fixture checks establish shell wiring only; they do not build native binaries or validate archive contents.

Verification after applying the patch:

```sh
bash -n .github/scripts/codex-package-operations.sh
bash -n .github/scripts/test-codex-package-operations.sh
bash .github/scripts/test-codex-package-operations.sh
shellcheck .github/scripts/codex-package-operations.sh .github/scripts/test-codex-package-operations.sh
CODEX_REPO_ROOT="$PWD" python3 -m unittest discover -s scripts/codex_package -p 'test_*.py'
git diff --check
```

## Archive command

`archive-command.patch` is queue entry 60 and requires entries 1–62. It exposes the existing package archive writer to release tooling through a module command. Archive creation uses the same gzip and zstd compression arguments and normalized tar bytes as direct calls to `write_archive`.

From the patched upstream checkout, write a package archive:

```sh
CODEX_REPO_ROOT="$PWD" PYTHONPATH="$PWD/scripts" python3 -m codex_package.archive write \
  --package-dir staging/codex-package-x86_64-unknown-linux-gnu \
  --archive-output archives/codex-package-x86_64-unknown-linux-gnu.tar.gz
```

Use a `.tar.zst` output path to select zstd compression. An existing output is rejected unless `--force` is supplied; that option replaces the archive using the writer's existing replacement behavior. Successful writes produce no terminal output.

To obtain the writer's selected zstd executable and fixed arguments for archive inspection:

```sh
CODEX_REPO_ROOT="$PWD" PYTHONPATH="$PWD/scripts" python3 -m codex_package.archive resolve-zstd
```

The resolver writes one JSON argument array followed by a newline. Both commands exit 0 on success, 2 for invalid invocation, or 1 when the archive writer or resolver fails; failure diagnostics go to stderr.

The portable module tests compare direct and command-created gzip/zstd bytes, verify resolver output, reject invalid invocations without creating an archive, and exercise failure status and forced replacement. Run them with:

```sh
CODEX_REPO_ROOT="$PWD" python3 scripts/codex_package/test_archive.py ArchiveModuleCommandTest
```

## Code-mode symbol validation

`code-mode-symbol-validation.patch` is queue entry 67 and requires entries 1–69 on upstream
tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`.

Before stripping `codex-code-mode-host` on Linux or macOS, the symbols archive command requires exactly one defined,
exact demangled `codex_code_mode_host::main` symbol. A failed symbol-tool invocation stops packaging with its failure
status. On macOS, the dSYM must also contain exactly one regular, nonempty DWARF file. Rejected symbols or DWARF
members stop packaging before stripping. The Windows PDB path and packaging of other binaries retain their existing
behavior.

After applying the queue, run the focused shell-boundary fixtures and static checks from the patched upstream root:

```sh
python3 .github/scripts/test-code-mode-symbol-validation.py
bash -n .github/scripts/archive-release-symbols-and-strip-binaries.sh
shellcheck .github/scripts/archive-release-symbols-and-strip-binaries.sh
git diff --check
```

The eight fixture tests cover tool invocation, validation decisions, failure propagation, and validation before
stripping. Native Linux and macOS release checks must separately validate real symbol-tool output and the resulting
symbol archives.

## Dev Drive volume classification

`dev-drive-volume-predicate.patch` is queue entry 76 and requires entries 1–78.
The setup command classifies non-ReFS volumes as ordinary volumes. For ReFS, it opens the filesystem root
and queries the Dev Volume flag through the Windows API; query failures stop setup. Trust status is separate
from volume classification. The compiled helper must resolve to exactly one expected type.

The command is safe to run again in one job. When `CI_BUILD_ROOT` names a bare drive letter whose volume passes
the Dev Drive test, or when the owned `codex-dev-drive.vhdx` is already attached and one of its partitions passes it,
the command exports that same build root and removes or recreates nothing. An attached owned VHD without a Dev Drive
volume stops setup, because Windows refuses to remove an attached VHD file. A `CI_BUILD_ROOT` value that is not a bare
drive letter, names no present volume or names a volume that is not a Dev Drive is not reused.

The 29 controlled cases cover classification, query failures, helper type selection, the BFS boundary and reuse of a
provisioned Dev Drive.
The native Windows check additionally exercised real volume creation, BFS allowlisting and remounting,
the exact attached BFS instance, and publication of one build-root entry while preserving the existing D: volume.

## MSVC environment reuse

`msvc-environment-reuse.patch` is queue entry 83 and requires entries 1–84.
The Windows package job configures the Visual Studio developer environment in `prepare-bazel-ci`, in the MSVC setup
step, and again when the Cargo package build repeats its setup. Every `VsDevCmd.bat` run prepends the same tool
directories, about 2,100 characters, to `PATH`, and the next run passes that `PATH` to `cmd.exe`, which rejects a line
longer than 8,191 characters. The third run failed with "The input line is too long" and never exported
`VCToolsInstallDir`.

The setup script now skips `VsDevCmd.bat` when `VCToolsInstallDir` is set and its `bin\Host<host>\<target>` directory
is already on `PATH`. The comparison ignores case, slash style and trailing separators. It still derives the linker,
builds the ARM64 wrapper when needed, and writes the linker variables, but it exports nothing else. A different host or
target, an unset `VCToolsInstallDir` or a missing directory runs `VsDevCmd.bat` as before.

The eight controlled cases in `.github/scripts/test-setup-msvc-env.ps1` model the 8,191-character limit with a fake
`VsDevCmd.bat` and are written to run under PowerShell on Linux or macOS. On the hosted ubuntu and macOS images they
all fail, with and without the patch, with "Cannot find drive. A drive with the name 'C' does not exist." (runs 48482744826,
48487834714), and on Windows the script skips itself (run 48486805628), so no hosted runner shows them passing. They
cover a first run, reuse, case and separator variants, three runs in one job, another target, another host, an unset tools
directory and a missing directory.

## Package build memory limiter

`package-build-limiter.patch` is queue entry 137 and requires entries 1–152.
The package action builds with `cargo build` inside `codex-package-operations.sh`, so a workflow step cannot wrap
the build in `.github/scripts/run-memory-limited.sh`, and a job that ran out of memory lost its runner without a log
(job 145255754290). When `CODEX_PACKAGE_BUILD_LIMITER` names a Bash script, `run_recorded` runs each `cargo` command
as the arguments of that script. The command record under `commands/` keeps the `cargo` argument vector without the
script, so the reproducer sees the same commands as before. Other tools, such as `strip` and `sha256sum`, and every
operation without the variable run as before.

The shell fixtures in `.github/scripts/test-codex-package-operations.sh` add one case: with a stand-in limiter, both
Cargo builds run through it, no other tool does, the record omits it, and a failing build keeps its exit status.

## Embedded file times

`embedded-file-times.patch` is queue entry 171. `age` embeds its translation files with rust-embed, which records each
file's modification and creation time in release builds. The creation time is when the build machine unpacked the crate,
so a rebuild of a published release differed in those bytes (run 51932420976). `codex-secrets`, the only workspace crate
that depends on `age`, turns on rust-embed's `deterministic-timestamps` feature, which records zero for both.

The test `embedded_files_record_no_build_machine_times` embeds the crate's own sources. Debug builds of rust-embed read
files at run time, so `codex-secrets` also turns on `debug-embed` for its tests, which makes them hold what a release
binary holds.

RED PROVEN. With `features = ["deterministic-timestamps"]` removed, `cargo test --profile ci-test -p codex-secrets
embedded_files` fails on our build server; with the patch it passes (run 51946880030, Linux x86_64).

`windows-link-stamps.patch` is queue entry 175. The Windows linkers stamp each program and library with the time of the
link and, with it, a debug ID, so a rebuild of a published release differed in those bytes (run 52270817837). `/Brepro`
derives both from the content. It does not by itself make two builds identical: the Rust compiler writes `symbols.o`
into a temporary folder with a random name, the PDB records that path, and the debug ID is derived from the PDB. Two clean
builds of the test program differed in 20 bytes of the program and 24 of the PDB, all from that name (run 52293160308).
The programs that Cargo builds get it from the MSVC `rustflags` in `codex-rs/.cargo/config.toml`, the programs that
Bazel builds, such as `codex-voice-host.exe`, from `WINDOWS_RUSTC_LINK_FLAGS` in `defs.bzl`, and the voice libraries,
which `link.exe` links, from the `_LINK_` variable that `third_party/voice/build_native.py` sets. Without the `defs.bzl`
flag, two Bazel builds of one commit differed in the voice program's link time and debug ID (run 52395467758), and
`bazel test //codex-rs/utils/cargo-bin:all` on a Windows x64 runner failed this patch's test; with it, the test passed
(run 52400513764, commands run over its debug session).

Tests: `windows_programs_are_linked_reproducibly` reads its own test program and requires the debug entry that marks a
content-derived stamp, and `test_windows_linker_derives_binary_stamps_from_content` checks the voice build's linker
setting. Both fail without the change: the first with the linker setting removed on a Windows x86_64 runner (run
52293160308), the second in a local run (`KeyError: '_LINK_'`).

## Windows linker temporary paths

- Patch: `windows-link-temporary-paths.patch` (queue entry 178).

Upstream's `setup-msvc-env` action already linked ARM64 programs through a small forwarding wrapper. Every MSVC link
with an `lld` linker now goes through it. The wrapper copies rustc's temporary folder to a folder beside the output whose
name is derived from the output's path, and passes the linker the copied paths, also inside response files. It removes
the copy after the link. `link.exe`, which the action selects only when no `lld` linker is installed, stays unwrapped,
so builds that use it still differ.

`.github/scripts/test-msvc-link-wrapper.ps1` runs the action, then builds a program, a DLL and a program whose linker
command goes through a response file, each twice, and compares the files. `-Target <triple>` and
`-WorkDirectory <empty folder>` are optional. It needs Windows with Visual Studio and Rust. Of the workflows, only the
patch removal check runs it.

RED PROVEN. On the Windows x86_64 and ARM64 runners of run 52306415619, all three cases differed with the upstream
action and were identical with the patch. `test-setup-msvc-env.ps1` passed all 8 cases with the patch on that run's Linux
x86_64 runner. No release build made with this patch has been compared yet.

## Zig header paths

- Patch: `zig-header-paths.patch` (queue entry 176).

The x86_64 Linux debug files of `0.174.0+7` and of its rebuild (run 52283782968) differ only in the debug line
tables, which name Zig's headers below a folder that the setup action names at random on each run. The compiler scripts
of `install-musl-build-tools.sh` record Zig's library folder as `/zig/lib`. A local compile of one C file with Zig
0.14.0 and 0.17.1, each unpacked into two folders, produced different objects without this mapping and identical
objects with it.

The compiled-output cache is keyed on `CFLAGS` and `CXXFLAGS`, not on the compiler scripts. The flags therefore map the
tool folder too, which keeps a release from reusing C objects compiled before this change.

`bash .github/scripts/test-install-musl-build-tools.sh` fails without the change (`CC records the folder Zig was
installed in`) and passes with it (local run). No rebuild of a release made with this patch has been compared yet.

## Workspace lockfile versions

Earlier queues carried `workspace_package_versions.patch`, which changed 171 `version = "0.0.0"` lines in `codex-rs/Cargo.lock` to `0.167.0`. It fixed one release version and broke the test and lint workflows, which rewrite `workspace.package.version` to `0.0.0` before applying the queue. The patch is retired, and the release workflow performs the same edit after the last patch with `codex-tooling align-workspace-lock --source-root ROOT`, taking the version from `codex-rs/Cargo.toml`, and commits it with fixed author, message and dates so that the recorded source commit and tree are reproducible. It makes no commit when the lockfile already matches. For 0.167.0 the resulting lockfile is byte-identical to the one the retired patch produced. See [package identity](../../../../docs/package-identity.md).

## Rebase onto rust-v0.171.0

- `shared-package-builder.patch`: `rust-v0.171.0` adds the `codex-windows-sandbox-service` Windows binary, so `.github/scripts/codex-package-operations.sh` selects it and `test-codex-package-operations.sh` expects it in both Windows packages; that test passes. The musl link flags stay upstream's `CODEX_MUSL_RELEASE_LINK_FLAGS`.
- `aws-lc-c-standard.patch` (queue entry 71): upstream moved to `aws-lc` 5.1.0.bcr.3 and `rules_rs` 0.2.3. The `single_version_override` now targets bcr.3, and `patches/aws_lc_c_standard.patch` is regenerated against the bcr.3 overlay `BUILD.bazel`, which still selects C11 explicitly. `patches/BUILD.bazel` no longer exports the zstd-sys patch that upstream deleted. A local Bazel 9.3.3 run of `//tools/aws-lc-standard:standard_tests` passes all three tests with the patch and fails `crypto_standard_test` and `ssl_standard_test` without the `single_version_override`; it has not run under hosted Bazel.
- No native build or test has run on the rebased queue.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `deterministic-archives.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `python3 scripts/codex_package/test_archive.py` fails (4 of 7 fail: test_metadata_differences_do_not_change_archive_sha256, test_special_files_are_rejected, test_windows_executables_keep_their_role_without_host_execute_bits, test_symbols_script_normalizes_equal_payloads_with_different_source_mtimes (digests differ without the patch)); with the patch it passes (probe run 48482744826, job 148934091144).
- `shared-package-builder.patch`: RED PROVEN (the suite fails by absence of the script). Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-package-operations.sh` fails (dispatcher .github/scripts/codex-package-operations.sh is absent, so the suite fails by absence); with the patch it passes (probe run 48482744826, job 148934090919).
- `archive-command.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `python3 scripts/codex_package/test_archive.py ArchiveModuleCommandTest` fails (4 failures and 1 error: the module command does not exist (invalid invocation, resolver, writer failure and forced replacement cases)); with the patch it passes (probe run 48482744826, job 148934091109).
- `code-mode-symbol-validation.patch`: RED PROVEN. Red phase: with the validation step withheld, `python3 .github/scripts/test-code-mode-symbol-validation.py` fails 17 assertions across its 8 tests (Linux entrypoint and nm handling, macOS DWARF members); with the patch all 8 pass (probe run 48487834714, job 148951075525).
- `dev-drive-bfs.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `pwsh -NoProfile -File .github/scripts/test-setup-dev-drive-bfs.ps1` fails ('Installed BFS setup did not complete checks in order; indexes=-1,-1,-1,-1,-1' (no BFS check is run before publishing the new drive)); with the patch it passes (probe run 48482744826, job 148934090965).
- `aws-lc-c-standard.patch`: RED PROVEN (local Bazel run, no hosted Bazel run). Red phase: `bazel test //tools/aws-lc-standard:standard_tests` fails crypto_standard_test and ssl_standard_test ("Each C action selects C11 exactly once", got /std:c17 and /std:c11) when the MODULE.bazel `single_version_override` for aws-lc is withheld, and passes all three tests with it (local run, Bazel 9.3.3).
- `python-format.patch`: EXEMPT. Formatting only; no behavior to test.
- `symbol-test-format.patch`: EXEMPT. Formatting only; no behavior to test.
- `dev-drive-volume-predicate.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `pwsh -NoProfile -File .github/scripts/test-setup-dev-drive-bfs.ps1` fails ('existing ordinary D: provisions owned VHD CI_BUILD_ROOT line expected CI_BUILD_ROOT=R: but received CI_BUILD_ROOT=D:'); with the patch it passes (probe run 48482744826, job 148934090940).
- `msvc-environment-reuse.patch`: RED PROVEN (local PowerShell 7.4.2 in `mcr.microsoft.com/powershell`, 2026-12-24). `pwsh -NoProfile -File .github/scripts/test-setup-msvc-env.ps1` passes all 8 cases with the patch. With the upstream `setup-msvc-env.ps1` it fails 3: a configured environment runs `VsDevCmd.bat` again, so does a case and separator variant, and three runs in one job do not export `VCToolsInstallDir`, the failure the patch fixes. Earlier hosted runs (48482744826, 48487834714) failed all 8 cases with and without the patch, because the test joined paths on a drive `C` that Linux and macOS lack; the test now creates that drive.
- `reuse-prepared-musl-package-tools.patch`: EXEMPT (CI action configuration). No hosted job fails without it (GitHub only warns about the unexpected input). A static check, `check-prepared-musl.py`, fails on the queue through entry 86 with five errors (input undeclared in both actions, both install steps still run, no verify step) and passes on the queue with the patch; the check is not carried in the queue.
- `reuse-verified-package-executables.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-package-operations.sh` fails ('Unknown option: --restored-final-outputs' (exit 2)); with the patch it passes (probe run 48482744826, job 148934090787).
- `package-build-limiter.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-package-operations.sh` fails (limiter log is never written: expected 'cargo build --target x86_64-unknown-linux-musl --release --timings --bin bwrap | cargo build ... --bin codex --bin codex-app-server', actual empty); with the patch it passes (probe run 48482744826, job 148934090927).

## Windows voice program without a PDB

- Patch: `windows-voice-host-pdb.patch` (queue entry 179).

Bazel builds `codex-voice-host.exe` with the Rust compiler's linker, so it has the `symbols.o` problem described for
`windows-link-stamps.patch`, and the wrapper that `windows-link-temporary-paths.patch` adds covers Cargo builds only.
With `/Brepro` alone, two voice builds of one commit still differed in 20 bytes of the Windows x86_64 and ARM64 program:
its link stamps and debug ID (run 52402295678). The patch passes `/DEBUG:NONE` to the linker on MSVC, so the linker
writes no PDB to derive those bytes from. No PDB of this program is published.

`-Cstrip=symbols` does not do this: rustc 1.99.1 passes `/DEBUG` to an MSVC linker whatever the strip setting is, and
the program still differed (run 52409356791).

The pinned `rules_rust` declares a PDB output for every MSVC program and would fail the build for the missing file, so
the patch also adds `rules_rust_msvc_binary_without_pdb.patch`, which declares none for a target that passes
`/DEBUG:NONE`.

Test: `.github/workflows/voice-reproducibility.yml` builds the voice runtime twice per target; comparing the two
artifacts fails without the patch (run 52402295678). On a Windows x86_64 runner of run 52410270785, two relinks of the
program with `/DEBUG:NONE` were identical and two without it differed. With the patch, the two builds matched in all 28 files of each Linux
and Windows target (run 52415823839).
