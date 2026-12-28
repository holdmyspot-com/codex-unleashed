# Voice runtime packaging

Apply these patches to upstream `openai/codex` tag `rust-v0.172.0`, commit `3d86e43b075adeba2193ec5c22ac92f55afd82e6`, after queue entries 1–64, in the order listed in the parent [README.md](../../../README.md).

`producer.patch` adds `.github/scripts/codex-voice-runtime.sh` and its focused fixture test to the selected upstream source. The producer builds the helper, native runtime, and both runtime test binaries for one supported application target, stages and seals the runtime through upstream voice tooling, then writes a completed result directory with identity and hash evidence.

The producer accepts only a fresh result directory and requires the patched source commit and runner target explicitly. Windows builds also require the verified native voice tool repository and host environment prepared by the release workflow. On failure, incomplete release and verification outputs are removed while evidence remains available for diagnosis.

Run the focused shell checks from the patched upstream checkout:

```sh
bash -n .github/scripts/codex-voice-runtime.sh
bash -n .github/scripts/test-codex-voice-runtime.sh
bash .github/scripts/test-codex-voice-runtime.sh
shellcheck .github/scripts/codex-voice-runtime.sh .github/scripts/test-codex-voice-runtime.sh
```

The fixture test validates command construction and failure cleanup with controlled tool boundaries; it does not establish native runtime acceptance. The six-target native acceptance matrix remains a separate release gate.

`package-integration.patch` extends the existing shared package dispatcher and composite action. The `voice-release-dir`, `voice-build-commit` and `tooling-launcher` inputs must be either all absent or all supplied. With all supplied, the dispatcher stages voice into the primary canonical package before writing its gzip and zstd archives. The app-server package retains its ordinary resource set. With all absent, generic package callers retain ordinary packaging. A partial triple fails before building; a failed voice stage or archive write removes only newly emitted primary archives and leaves evidence. Preexisting primary archive outputs are rejected and preserved.

The voice route requires the Java tooling launcher's `voice-runtime stage` operation. Native production also requires both verification-only runtime test binaries, including `voice-host-installed_package_runtime-test-bin`; these binaries are retained as verification artifacts and are not shipped in product archives. Registration of these packaging patches does not establish that those dependent implementations or the six-target native gates are complete.

`voice-non-rtp-ingress.patch` preserves decoded non-RTP packets on the application read queue, forwarding each once and in order with its packet metadata. The focused regression also checks that RTP conversion and outbound handling remain intact.

`voice-capture-timestamp.patch` carries the encoded frame's capture time into the emitted sample while preserving its payload and duration. Its focused regression checks all three fields; native platform acceptance remains a separate gate.

`query-stdout.patch` makes the voice producer's Bazel executable queries return only the executable path on standard output. Runner and build diagnostics go to standard error, both streams remain in the console log, and query failures retain their exit status and failure summary. The runner waits for both log writers before reading failure evidence. Other runner invocations retain their combined output.

Run the focused query and producer checks from the patched upstream checkout:

```sh
python3 .github/scripts/test_run_bazel_with_buildbuddy.py
bash .github/scripts/test-codex-voice-runtime.sh
bash -n .github/scripts/run-bazel-ci.sh .github/scripts/codex-voice-runtime.sh .github/scripts/test-codex-voice-runtime.sh
shellcheck .github/scripts/run-bazel-ci.sh .github/scripts/codex-voice-runtime.sh .github/scripts/test-codex-voice-runtime.sh
```

These checks exercise the runner's stream routing and status propagation with a controlled child process. Real native production, staging, archive creation, and relocated runtime verification remain required release gates.

Run the composed dispatcher checks after applying both patches:

```sh
bash -n .github/scripts/codex-package-operations.sh
bash -n .github/scripts/test-codex-package-operations.sh
bash .github/scripts/test-codex-package-operations.sh
shellcheck .github/scripts/codex-package-operations.sh .github/scripts/test-codex-package-operations.sh
```

`loader-path.patch` follows `query-stdout.patch` and runs the producer helper identity check with its own staged libraries: `runtime/lib` on Linux and macOS, or `runtime/bin` on Windows. Inherited loader search directories do not supply third-party libraries for this check. The bounded identity output, exact build-commit check and failure cleanup remain required.

Run the producer fixture suite, Bash syntax check and ShellCheck commands above after applying this patch. These controlled fixtures do not establish native platform acceptance; the real producer and relocated package checks remain release gates.

## Native build CMake initial cache

`native-voice-cmake-initial-cache.patch` (owner decision) passes the generic native settings (toolchain, offline discovery, installation and platform settings) to CMake through an initial cache file instead of command-line options, which removes the `Manually-specified variables were not used by the project` configure warnings. It keeps exact literal values and records the settings in the build provenance. On Windows targets path-valued settings are written with forward slashes, as `-D` converts them: with backslashes, `opus.pc` carried a backslash prefix and the `gst-plugins-base` build failed with `Cannot open include file: 'opus.h'` (Windows lints run 48693724954, x64 and arm64; the same queue without this patch built it, run 48650407342). The unit test `test_cmake_initial_cache_converts_windows_paths_to_forward_slashes` covers the conversion. This changes how upstream's `build_native.py` hands settings to CMake.

## Tracked-change report

`tracked-change-report.patch` is queue entry 152 and follows every other patch. The release workflow requires a clean checkout after the producer. Bazel rewrites `MODULE.bazel.lock` when it does not match `codex-rs/Cargo.lock`, which happened when `dependency-upgrades/advisory-fixes.patch` (156) changed `Cargo.lock` after the `regenerated-outputs` lock patches, and the workflow then exited with status 1 and no message (rehearsal 47299493408). After its queries, the producer now fails when any tracked file differs from `HEAD`, names each path and saves the diff as `evidence/tracked-changes.diff`. It does not restore the file: a stale lock is fixed by regenerating `MODULE.bazel.lock` in the `regenerated-outputs` patches.

Run the producer fixture suite, Bash syntax check and ShellCheck commands above after applying this patch; ShellCheck reports the existing SC2054 warning for the Windows `--extra_toolchains` argument.

## Rebase onto rust-v0.171.0

`query-stdout.patch`: upstream replaced `run_bazel_with_buildbuddy.py` with `run_bazel.py` and removed the BuildBuddy echo lines. The FIFO split that keeps the query path on stdout is ported to `run-bazel-ci.sh` as it is now, and its test moves to `.github/scripts/test_run_bazel.py` without the BuildBuddy assertions. `test_run_bazel` (8 tests) and `test-codex-voice-runtime.sh` pass.

## Red phase

Each patch's red phase result follows. A control is upstream's version, or upstream's version plus the queue without the patch's change, built and run on our build server; no control below comes from upstream's own build server logs, so none shows that upstream itself fails. Run numbers are GitHub Actions runs of this repository unless they are marked local.

- `producer.patch`: RED PROVEN (the suite fails by absence of the script). Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-voice-runtime.sh` fails (producer script .github/scripts/codex-voice-runtime.sh is absent: 'FAIL: producer rejected valid target x86_64-unknown-linux-musl'); with the patch it passes (probe run 48482744826, job 148934090780).
- `package-integration.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-package-operations.sh` fails (expected 'Voice options must be supplied together: --voice-release-dir, --voice-build-commit, --tooling-launcher', actual 'Unknown option: --voice-release-dir'); with the patch it passes (probe run 48482744826, job 148934091025).
- `installed-package-test.patch`: NO RED POSSIBLE. The patch only adds `installed_package_runtime.rs`, an `#[ignore]` test that needs a physical installed package, and changes no production code, so there is no run that fails without it; the producer fixtures (`producer.patch`) cover its wiring. A red phase needs a package built with the voice runtime and a runtime file removed; not run.
- `opus-fortification.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `python3 -m unittest discover -s third_party/voice -p test_build_native.py` fails (test_opus_uses_declared_toolchain_fortification_once fails for -D_FORTIFY_SOURCE=1, =2, bare and empty: '0 != 1' (no -DOPUS_FORTIFY_SOURCE=OFF passed)); with the patch it passes (probe run 48482744826, job 148934090752).
- `producer-targets.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-voice-runtime.sh` fails ('FAIL: producer rejected valid target x86_64-unknown-linux-musl' (target mapping and Windows CRT helper are absent)); with the patch it passes (probe run 48482744826, job 148934091056).
- `ingress-ordering.patch`: RED PROVEN (compile level: the patch's own test does not compile without the production change). Red phase: with transport.rs restored to its state before this patch, `ingress_precedes_optional_jitter_without_duplicate_rtp` does not compile (no INGRESS_SLOT, no Transport::interceptor_registry); with the patch it passes (run 48482498674, jobs 148933289472 and 148947716743).
- `voice-non-rtp-ingress.patch`: RED PROVEN. Red phase: with incoming.rs restored to its state before this patch, `non_rtp_packets_forward_once_in_order_without_changing_rtp_or_outbound_behavior` fails (`Option::unwrap()` on `None`: the non-RTP packet is not forwarded); with the patch it passes (run 48486726726, jobs 148947352764 and 148956387486).
- `voice-capture-timestamp.patch`: RED PROVEN (compile level: the patch's own test does not compile without the production change). Red phase: with audio_track.rs restored to its state before this patch, `captured_audio_sample_preserves_capture_time` does not compile (no `EncodedAudio::into_sample`); with the patch it passes (run 48486730666, jobs 148947365686 and 148961227598).
- `query-stdout.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-voice-runtime.sh` fails ('FAIL: voice executable query did not select machine-readable runner output'); with the patch it passes (probe run 48482744826, job 148934090468).
- `loader-path.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-voice-runtime.sh` fails ('FAIL: Linux staged helper loader directory for x86_64-unknown-linux-musl: expected .../result/release/runtime/lib, got <another directory>'); with the patch it passes (probe run 48482744826, job 148934090991).
- `tracked-change-report.patch`: RED PROVEN. Red phase: with this patch's non-test files restored to their state before it, `bash .github/scripts/test-codex-voice-runtime.sh` fails ('FAIL: rewritten-module-lock unexpectedly succeeded' (the dirty-tree report is absent)); with the patch it passes (probe run 48482744826, job 148934090828).
- `native-voice-cmake-initial-cache.patch`: RED PROVEN. Red phase on upstream's version on our build server plus the queue (run 48588471583): the new CMake literal-cache test fails with `ValueError: '-C' is not in list`. With the patch the 20 `build_native` unit tests pass, and the real Linux x86_64 build logs contain no `Manually-specified variables were not used by the project` warnings. Upstream's version on our build server (control run 48586258509) shows those warnings in the ninja, opus, pcre2 and zlib configure logs; the build succeeds and no gate fails.
- `download-retry.patch`: RED PROVEN locally. The native voice build runs a second time when its first attempt failed on an external archive download (Bazel prints `Error downloading [<url>]`; dry run 49987999003 failed this way on both Linux targets fetching the musl source archive with a connect timeout, and passed on rerun). The first attempt's logs stay as `build-attempt-1.*.log`; any other failure, and a second failure, stops the build as before. Red phase: with the producer restored to its state before this patch, `bash .github/scripts/test-codex-voice-runtime.sh` fails ('FAIL: attempts when the download failed twice: expected '2', got '1''); with it the script passes. A rehearsal run has not yet exercised it in CI.
- `mirror-fallback.patch`: RED PROVEN locally. The voice build passes Bazel `--downloader_config=.github/voice-downloader.cfg`, which tries `musl.libc.org` first and `distfiles.macports.org` after it for the musl source archive; Bazel checks either download against the pinned checksum. In run 51803251402 both attempts of the retry timed out connecting to `musl.libc.org`. Red phase: with the producer restored, `bash .github/scripts/test-codex-voice-runtime.sh` fails ('FAIL: Bazel argument was missing or split: --downloader_config=.github/voice-downloader.cfg'); with it the script passes. In [run 51810339437](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/51810339437) the Linux x86_64 voice builds ran with `musl.libc.org` blocked: each logged `Connection refused` for its archive URL and succeeded.

## Windows build tool inputs

`windows-tool-inputs.patch` leaves the Cygwin setup logs (`cygwin/var/log/`) and the pkgconf installer database (`pkgconf-image/pkgconf.msi`) out of the Windows voice build's tool inputs. Those files differ on every runner, so the GStreamer build step never got the same cache key twice and a shared Bazel cache never reused it (BuildBuddy trial run 51874988715 reused it with them left out). Run its test from the patched upstream checkout; it fails without the patch:

```sh
python3 .github/scripts/test_voice_windows_tools.py
```

## Native build folder

`native-build-directory.patch` names the folder that the voice native build works in after the build settings, instead of giving it a random name. The compiled libraries keep that path, so two builds of the same source differed. On Linux it is unused text, left behind when the build's library search path is shortened on installation: the published 0.174.0+6 libraries hold `/tmp/voice-native-w_4_mt5c`. On Windows the libraries hold the source file paths under the folder: the published 0.174.0+7 ARM64 libraries hold `E:\tmp\voice-windows-ja3fbumb`, and the [rebuild](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52270817837) holds `voice-windows-3h3m1z8y`. Two builds with the same settings now cannot run at once on one machine; the second stops with `FileExistsError` naming the folder. A folder left by a killed build must be deleted by hand.

Red phase (local): with `bazel_native.py` restored, `python3 -m unittest discover -s third_party/voice -p test_bazel_native.py` fails two of its three tests (the two checkouts get different folders, and an existing folder is not refused); with the patch all three pass. On the Windows side, without the change `test_bazel_windows` gets two different folders from two checkouts, and with `shutil.rmtree` alone `test_bazel_native` cannot delete a read-only build output. Whether two release builds now match byte for byte has not been run.

On Windows, libtool leaves junctions to files in the build folder, such as `libffi/.libs/libffi.la`. The cleanup first read each entry with `os.stat`, which follows a junction and raised `OSError: [WinError 1920]`, so the voice build failed on both Windows targets after it had built everything ([run 52312049510](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/52312049510)). It now reads the entry itself with `os.lstat`. RED PROVEN on that run's x86_64 runner: `test_junction_to_a_file_is_deleted` fails without the change; with it, the 15 tests of `test_bazel_native` and `test_bazel_windows` pass, and the failed build's own folder was deleted.
