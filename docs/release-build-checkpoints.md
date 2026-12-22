# Release build checkpoints

The release builder runs each required executable separately, preserving default
Cargo features, release settings, the target and its existing output directory.
It builds the responses proxy and code-mode host before the CLI and app-server.
Linux first builds and hashes bubblewrap; Windows also builds its three helpers.
There are four executables on macOS, five on Linux and seven on Windows: eight
distinct executables across the release matrix. Code-mode host is built once.

When caching is enabled, each completed executable triggers source and dependency
identity checks followed by a private GHCR partial-cache save. Compilation or
checkpoint failure stops further stages. The normal final smoke checks, source
and dependency checks, and source-input recording still precede verified saves.
A completed intermediate checkpoint does not mark the build successful.

## Independently transferable output groups

`CARGO_CACHE_PARTS=1` makes the cache transport compress each build step's outputs
together with Zstandard. A checkpoint passes its executable name through
`CARGO_CACHE_STAGE`. Newly encountered executable, dependency, fingerprint and
build-script files join that step's group. Existing files retain their first
owner; changing one updates that owner's archive. Hardlinked files stay together.
This groups the outputs without treating a package name as proof of compiler,
feature, target or profile compatibility.

Directories, Cargo timings, input-freshness snapshots and the ownership record
share a metadata group. Adding a file changes directory timestamps, so keeping
directories separate avoids repacking an earlier large output group solely for
that change. The cache carries `.codex-cache-groups.json`, whose paths are
relative to the Cargo target directory and use `/` separators. A restored cache
retains that ownership on another runner. Imported caches without ownership use
one `bootstrap` output group; new outputs discovered during the final or failed
save use `final`. Ordinary cold runs therefore have one group per populated build
step plus metadata, rather than one group per Cargo unit.

A manifest references the current groups. Each group records a hash of its
relative paths, file contents, modes, sizes, modification timestamps and symlink
targets. A subsequent checkpoint references unchanged groups directly, without
compressing or uploading them again. Final publication also considers the latest
partial checkpoint so it can reuse outputs uploaded between steps. Only new or
changed groups require archive uploads. Removing a group removes it from the next
manifest. Every snapshot is
self-contained: restoring it does not require replaying earlier manifests.
Archives are uploaded before publishing the new manifest, so an interrupted save
leaves the preceding published checkpoint available. Restoration overlays the
snapshot onto the selected output directory; Cargo and the freshness helper
remain responsible for validating and invalidating outputs.

The workflow restores every group before the first executable build, downloading
and extracting one group at a time. Checkpoints record complete output snapshots,
not the groups required by each executable. Restoration remains up front; the
owner has chosen to retain this behavior rather than add on-demand restoration.

The transport writes distinct `-parts-v2` reference suffixes, including separate
partial references and compatible aliases. It reads the earlier `-parts-v1`
Cargo-unit format and then the legacy single archive when the corresponding new
reference is absent. Existing outputs can therefore be regrouped without a cold
build when an exact or compatible old reference exists. Old clients retain their
own namespaces. All formats retain the existing
`cargo-release-<identity>-<upstream-release>` association for retention. Cache
visibility and authentication requirements stay private.

## Verification and performance

Run `.github/workflows/release-checkpoint-tests.yml` for native archive and build
orchestration checks without compiling Codex. The real-ORAS local layout tests
exercise archive restoration, timestamp and hardlink retention, independent
step-sized groups, reuse of earlier steps, zero archive uploads for unchanged
checkpoints and final publication, relocation, older-format reads, partial/verified
isolation, compatible aliases and transport errors. The release-stage tests
exercise ordering, failure propagation and a real offline Cargo workspace with
shared dependency features. That fixture verifies that changing the original
bundle commands into executable stages reuses its previously built outputs.

These fixtures do not prove full Codex reuse or GHCR transfer performance. Run
the release workflow with caching to measure those boundaries. Its evidence
includes each executable's Cargo log, Cargo timing reports, build/checkpoint
durations, group counts, uploaded archive bytes and reused group counts. Complete
the required clean matrix separately before accepting the plan's cache gate.

The earlier Cargo-unit grouping's native fixture [run `40332295510`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40332295510)
passes on all six release hosts at `2cbbd79c01169169b3eeb9620184374b5190119e`.
Windows verification resolves Git Bash and GNU tar explicitly at the native
Python launch boundary. The [failure comparison](upstream-failure-comparison.md)
retains the failed launcher results and passing counterfactuals. Full Codex
multipart build, restoration and transfer measurements remain pending.

The build-step grouping regression first observes 37 archives for one fixture
step with 32 dependencies, then passes with two archives: outputs and metadata.
A second step adds one archive and retains the earlier output blob. Local
real-ORAS checks pass final-save reuse with both older verified and older partial
state, cache relocation, imported bootstrap ownership, legacy and earlier-parts
reads, removed files, hardlinks and exact timestamps. Native fixture
[run `40360535128`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40360535128)
passes on all six release hosts at `6f7c2c210afd31d5965b0dd815ab9c3c1a780e50`.
Actual Codex transfer measurements remain a separate gate.

Actual Linux x86-64 [run `40332032199`, attempt 1](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40332032199/attempts/1)
ends with exit 143 and the runner's explicit shutdown-signal diagnostic during
the CLI build. Final smokes, guards and artifact collection do not run. The
surviving job log records these completed partial checkpoints:

| Executable | Build seconds | Checkpoint seconds | Snapshot groups | Reused groups | Uploaded archive bytes |
| --- | ---: | ---: | ---: | ---: | ---: |
| bwrap | 10 | 12 | 35 | 0 | 13,316,512 |
| codex-responses-api-proxy | 84 | 79 | 293 | 27 | 248,743,957 |
| codex-code-mode-host | 263 | 159 | 795 | 285 | 619,250,083 |

This establishes intermediate publication and group reuse, not a successful
Codex build or restored checkpoint acceptance. The host reports shutdown but
does not identify its initiating cause. A focused same-revision retry checks
restoration of the published partial state; it does not recover work compiled
after the last completed checkpoint.

Attempt 2 restores the 795-group partial snapshot, completes every required
executable and reaches the final verified-cache save. CLI and app-server builds
take 2,362 and 952 seconds; their partial checkpoints take 334 and 40 seconds.
The final save uploads a 1,511-layer manifest at
`sha256:29d8f96e8048c534145aae540d3c3f1d9b23daf1db44e097813bf7fdfd36d6ea`,
then fails when `oras tag` immediately tries to resolve its release tag and GHCR
returns `not found`. The failure handler saves partial state successfully.
This run fails; it does not establish a verified successful cache.

Read-only hosted [inspection `40365166154`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40365166154)
subsequently fetches that exact manifest by both release tag and digest. Package
metadata confirms the original publication and partial aliases. The registry's
reason for the earlier lookup failure remains unknown. Publication now passes
the release, exact and compatible tags to ORAS together, using its local
manifest rather than looking up a newly written tag. A local regression supplies
the observed tag-lookup failure and verifies successful publication, alias
resolution and restoration for both grouped and legacy archives. Native fixture
[run `40365691558`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40365691558)
passes all six release hosts at `fc756e3a8c843a3adf64212a58315fa961f6c2d8`.
These fixtures use local OCI layouts. Actual Linux
[run `40365751436`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40365751436)
passes at the same revision, including compilation, both native smokes,
source/dependency guards, source recording and private GHCR publication. It
restores the preceding 1,511-part snapshot in 710 seconds and reports zero
compilation entries for all five executable invocations (9/1/1/1/2 seconds).
The job takes 25m 06s and saves a verified two-group manifest at
`sha256:7e41c97400e303c08e9be0462802b25054f442232e37b63c82de84a18cb794c8`.
Artifact `12672905434`, SHA-256
`62a021ad9e5aca2bff3cd189449caa12c657716da5c415bfc472d6283a3512b4`,
retains the checked logs and inputs.

Transfer reuse is incomplete: every executable checkpoint changes the imported
bootstrap group's fingerprint and uploads roughly 2.9 GB again. Checkpoints
take 109/91/88/88/88 seconds. The final save reuses that group and uploads only
947,001 metadata bytes in 21 seconds. Hosted read-only comparison
`40370295206` confirms distinct bootstrap fingerprints and archive digests
between executable checkpoints, eliminating an unchanged-group lookup miss as
the explanation. Read-only header comparison `40370722901` finds only the
`codex-responses-api-proxy.d` timestamp changing between the first two output
archives. That refresh alone invalidates the entire imported group while Cargo
reuses compiled outputs. Header comparison does not establish equality of all file
contents. The transport now assigns `.d` dependency reports to metadata and
continues saving their contents and timestamps. A real-ORAS regression first
fails because a report update changes the compiled archive's digest, then passes
with that archive reused and the updated report restored. Preserve these
successful build results. Native fixture run
[`40371907954`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40371907954)
passes on all six release hosts at `44090e15a06f1bddcde916329015403e2a97a78f`,
including compiled-archive reuse after a dependency-report update and restoration
of the updated report. Actual grouped Linux
[run `40371906652`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40371906652)
then passes at the same revision in 8m 28s, including both native smokes,
source/dependency guards, source recording and verified private publication.
Restoration reads the preceding two-group manifest in 77 seconds. All five
executable invocations reuse Rust compilation outputs (9/1/1/1/1 seconds).
The first checkpoint converts the imported ownership to the new classification,
uploading 2,914,922,787 archive bytes in 115 seconds including guards. Subsequent
checkpoints reuse the compiled group, upload 2,393,167 / 2,393,161 / 2,393,982 /
2,393,625 metadata bytes, and take 20/18/18/19 seconds. The final verified save
reuses the compiled group and uploads 1,337,192 metadata bytes in 19 seconds,
publishing manifest
`sha256:f8846f63942738a59d0c079b7e3ddfb68ff91bcabce724a9b6af3b061fda69b0`.
Attempt 2 fails before cache access because the ORAS release download returns
HTTP 504 on all three setup attempts. Attempt 3 restores the exact newly saved
manifest and passes all build, smoke, guard and publication checks in 11m 36s.
It restores in 131 seconds and reuses all five compilations (14/2/1/1/1 seconds),
but still uploads 2,914,909,995 archive bytes at its first checkpoint. The earlier
conversion explanation therefore does not account for the cross-run change.
Later checkpoints reuse the compiled group and upload about 2.4 MB each in
25/17/18/17 seconds; the final save uploads 1,333,657 metadata bytes in 18 seconds.
Read-only comparison of the preceding verified archive and this first checkpoint
must identify what changed before any repair. Cross-run archive reuse, remaining
platforms, representative full Codex invalidation and the clean matrix remain
unmet gates.

Read-only run
[`40376256811`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40376256811)
compares those two compiled archives and finds only the `bwrap` executable and
its hardlink with changed header timestamps. The build wrapper strips that file
on every invocation. The native release-stage fixture now supplies a fixed
nanosecond executable timestamp and asserts that the real strip operation
preserves it through the checkpoint. It fails with the previous command, then
passes with `strip --preserve-dates`; all four local release-stage tests and
ShellCheck pass. Native fixture run
[`40376947788`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40376947788)
passes on all six hosts at `ae08d235a21d70fda34d4d99a70d627a610b6915`.
This changes the downstream build wrapper only. Full Codex verification run
`40376998616` passes all five default-feature builds, both native smokes,
source/dependency guards and private publication. It saves six groups; the final
save reuses all five output archives and uploads 1,357,973 metadata bytes. The
CLI/app-server invocations take 38m 11s / 15m 41s; this population run does not
prove unchanged-input reuse across runners. Focused follow-up `40387733411`
combines that warm comparison with the changed-input check; its failure and
focused verifier repair are recorded below.

Several concurrent `gh run watch` processes using their default three-second
interval exhaust the caller's 5,000-request GitHub API allowance. Their HTTP 403
terminal results describe failed monitoring, not failed builds. Resume the same
run identities after the reset reported by the failed API response; leave hosted
jobs running. Use `gh run watch --interval 60 --exit-status` for ongoing checks.
The separate rate-limit endpoint returned a positive allowance while the failing
Actions endpoint reported zero; use the affected endpoint's response headers when
establishing whether that operation can resume.

Linux ARM64 run `40378411257` at
`a35f77972e8ef344c9e586676274ab30054c3bcf` reaches CLI compilation but ends
with exit 143 in both attempts. Its retry restores completed checkpoints:
bwrap/proxy/code-mode-host invocations take 6/1/1 seconds, and each checkpoint
reuses all three output archives while uploading about 1.4 MB of metadata in
8/7/7 seconds. CLI compilation remains incomplete. Both attempts skip even the
`always()` evidence and source-guard steps; the surviving logs and check
annotations identify no signal sender, timeout or compiler error. The initiating
cause remains unknown. Do not count these attempts as successful builds or
repeat the same run without a new discriminating check.

The optional `trace_signals=true` diagnostic accepts only `cache=true` with
`target=aarch64-unknown-linux-musl`; selection rejects other combinations before
starting a build job. It runs the ordinary build wrapper under a signal-only
trace and streams SIGTERM delivery records, including sender information when
the kernel supplies it, into the job log. Syscall filtering reduces tracing
overhead. A local SIGTERM probe retains the sender and exit 143, and all four
release-stage fixtures pass under tracing. A host shutdown may still remove the
runner before a signal record survives; absence of a record cannot establish
the initiating cause. Ordinary runs keep tracing disabled. Run `40395599813`
uses this diagnostic at `ee98c7610d79eddbb1ea10aac035c8a34a7ea2f3`;
job `121827730955` fails after the runner reports a shutdown signal and the build
exits 143. No SIGTERM sender record survives. Even the `always()` evidence and
guard steps are skipped. This narrows the observed boundary to runner shutdown,
but does not identify its requester or establish a compiler, memory or disk
failure. Keep ARM acceptance open; another identical retry would not distinguish
those causes.

The focused second attempt of `40395599813` enables GitHub runner and worker
diagnostic logging via `gh run rerun --job 121827730955 --debug`. The original
attempt is terminal before retrying; this preserves its source, selected ARM64
job and resumable checkpoints. The added observation is the runner diagnostic
archive, which was not enabled in the original attempt. Retrieve that archive
after completion and inspect shutdown/cancellation events before selecting a
build mitigation. See [GitHub's diagnostic logging contract](https://docs.github.com/en/actions/how-tos/monitor-workflows/enable-debug-logging).

That attempt is now terminal: job `121874632053` fails in 14m 32s, with the
release command returning 143 after 10m 41s. The attempt-2 log archive is
1,669,412 bytes, SHA-256
`286040acae7965e9e09c0255a523ffd649f4fc36c43005a61d31fec039b79cf8`.
It includes both runner and worker diagnostics for runner 2.338.0, source commit
`197ca027b90de199464dee3bb9ff198a1db60967`. The worker records process exit
143 followed by `Runner will be shutdown for UserCancelled`; no cancellation
channel message or signal-sender record survives. The listener's last recorded
lease renewal precedes shutdown by 16 seconds and remains valid beyond it.
This does not establish a job timeout, lease expiry, compiler error or human
cancellation. The [matching worker source](https://github.com/actions/runner/blob/197ca027b90de199464dee3bb9ff198a1db60967/src/Runner.Worker/Worker.cs)
uses the same shutdown label for its unloading handler, so the label alone
cannot identify the initiating actor. The next discriminating observation must
cover signal delivery to the runner processes, outside the traced build child.
No further identical retry is justified. The goal executor retains the archive
in session temp `arm-runner-debug-7v1SYj/logs.zip` until ARM cache acceptance
and owns its cleanup; the source, smoke and cache-save gates remain unrun.

Run [`40412484686`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40412484686)
at `7267778bf914896b6e0a11defa6765eef54a9f0d` is a compilation-free ARM64
preflight for kernel signal observation. It installs bpftrace, starts an owned
observer and marker, waits for a recorded SIGCONT from the known Python sender,
then verifies a matching SIGTERM record and the marker's signal exit. Both
processes are reaped, and probe receipts/logs have three-day artifact retention.
The first hosted probe fails before attachment: bpftrace rejects `str(args->comm)`
because the tracepoint field is already a string array. Commit
`3f28138cd51c7bdfd0dd0ed43b5e24249297aa1c` passes the field directly; workflow
lint and Python syntax checks pass. The local negative check records sudo's
no-new-privileges rejection without hanging. This diagnostic is
downstream-only, with no upstream Codex counterpart. Its first manual dispatch
returned 404 because the workflow was not registered; the scoped main.new push
trigger starts it without modifying default main.

Focused retry
[`40412914539`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40412914539)
at that correction passes in 15 seconds. Its log records Python sender PID 2643
delivering SIGCONT and SIGTERM to marker PID 2645, followed by the marker's
SIGCHLD and observer cleanup signals. Artifact `12693079656`,
`arm64-runner-signal-probe`, has API-reported SHA-256
`cb014ba6bfded9cc47c45ddfdbd673283d2ee0cf5114cfe81e36fdbd3b1d4acf`.
This verifies kernel signal-observation availability on the hosted ARM runner;
it does not identify the earlier shutdown sender or pass ARM cache acceptance.
The next diagnostic must keep this observer active across the actual ARM build
and stream records to the job log, including signals outside the build child.

The command-observation regression initially fails in run `40413278649` at
`2ebd41cec5217664424048090e05800754b959e1`: the supplied command never runs,
and the wrapper returns zero instead of its requested exit 17. The corrected
wrapper at `8623a398b5d4f3ddb82999db30c36a22ef2cc8cb` passes focused hosted run
[`40413519826`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40413519826)
in 21 seconds. Its real-process fixture verifies command execution, SIGCONT
capture during each command, successful exit and propagation of exit 17.
Signal output is streamed through an owned tee process; routine SIGCHLD records
are excluded to avoid per-child-exit log growth during compilation. The observer,
marker and tee are reaped on ordinary completion. An abrupt host shutdown can
still prevent cleanup and terminal receipts.

The optional ARM build diagnostic now uses this verified wrapper instead of the
build-child-only strace invocation. It records process IDs, parent IDs and command
names before compilation, keeps the observer active across all build checkpoints,
and stores logs/receipts outside pristine source in the existing evidence
directory. Cache identity, source and default build commands are preserved.
Workflow lint reports only the previously documented unsupported `queue` key;
the new shell commands have no ShellCheck findings. Actual ARM build observation
and cache acceptance remain pending.

Run [`40413740004`](https://github.com/holdmyspot-com/codex-unleashed/actions/runs/40413740004)
at `5348e62cd1c8ad1f6d07e59b2548302b5ad13b23` is now terminal: ARM job
`121890734990` fails after 17m 10s with exit 143. The streamed observer records
SIGKILL generation for rustc PID 55525 with `code=128`, in the current process
context of PID 1996 (`provjobd9019055`). Forty-four milliseconds later it records
systemd PID 1 generating SIGTERM for PID 1952 (`hosted-compute-`); the initial
process inventory makes Runner.Listener PID 2055 its child and Runner.Worker
PID 2070 the listener's child. Final smokes, guards and artifact collection are
skipped. The retained job log has SHA-256
`e96cbab4cfbb267e70dc8dc6f6c80058361a29c9f75a3367103e6c28c2ec231a`.
The goal executor retains it at session temp `arm-kernel-signal-EFWxgu/job.log`
until ARM acceptance and owns cleanup.

Linux defines [signal code 128 as SI_KERNEL](https://github.com/torvalds/linux/blob/master/include/uapi/asm-generic/siginfo.h).
The current-process label in the observer is execution context, not proof of a
userspace kill request. This is evidence of a kernel-generated SIGKILL followed
by runner-service termination, not proof that the provisioner intentionally
killed the compiler. An OOM cause remains a hypothesis: the next focused observer
must capture kernel victim-selection evidence, such as the
[OOM mark_victim tracepoint](https://github.com/torvalds/linux/blob/master/include/trace/events/oom.h),
and the SIGKILL kernel stack before selecting a mitigation. No identical retry
or source/dependency repair is justified by this result.

The matching successful upstream
[ARM primary Cargo job `120252106552`](https://github.com/openai/codex/actions/runs/39894017941/job/120252106552)
prints the exact pinned source commit, 16 logical CPUs and 62.7 GiB RAM on its
`codex-linux-arm64` runner. Its retained log SHA-256 is
`05e8dce2fc8d9f93f989a9a6e6eee64ce7340509c436fc1e506c2b37a76de450`;
the goal executor retains `arm-kernel-signal-EFWxgu/upstream-arm-primary.log`
through ARM acceptance and owns cleanup. GitHub documents our selected public
[`ubuntu-24.04-arm` runner](https://docs.github.com/en/actions/reference/runners/github-hosted-runners)
as four CPUs and 16 GB RAM. The resource classes differ; the failed local job
does not retain a memory-pressure sample, so this comparison is not an OOM
diagnosis. Keep the free-runner constraint and collect the kernel evidence
before choosing a resource mitigation.

All four initial exact/compatible verified/partial lookups miss. Compared with
the earlier ARM diagnostic revision, the helper's Main and retention-preview
sources have changed; the helper-input digest participates in the compatible
seed. This run therefore does not demonstrate restoration of earlier ARM state.
It successfully saves new bwrap/proxy/code-mode-host partial checkpoints in
5/13/75 seconds after 7/63/181-second builds. The final checkpoint reports four
groups, two reused output groups and 610,207,768 uploaded archive bytes, under
seed `cargo-seed-v1-aarch64-unknown-linux-musl-b44a11594cfa3ea99bf3832284f0a3842228ad8298beb5b625104cd6cb366e3a`.
Resume these checkpoints with unchanged helper/compiler inputs in the next
diagnostic; verify the hit rather than assuming it. CLI compilation after that
checkpoint is not preserved by this failed run.

The SIGKILL-stack fixture first fails in `40416615813` at
`f799d77b8fe66dcc7bc3a346230941e965daea76`: self-kill capture and exit 137
propagation work, but no kernel stack is present. Correction
`e0e5554894e4ea204c6cbec5282d8a5ebf300797` adds SIGKILL stacks and the OOM
victim tracepoint to the existing observer. Focused native run `40416773654`
passes in 18 seconds: both probes attach and the real self-kill fixture captures
the ARM kill-syscall stack. Ordinary command exits zero/17 and signal exit 137
all pass. This proves stack collection and tracepoint availability; no OOM event
is induced or accepted by the fixture. Workflow lint and Python syntax pass.
ARM-only cached build `40416897715` uses that correction and remains pending.
It changes observation only, preserving helper/compiler inputs and the existing
partial-checkpoint namespace; actual restoration still requires a hit receipt.

That build is now terminal: job `121901428856` fails in 13m 53s. It restores
the four-group partial digest
`sha256:e80de53b3c4a80203d9f2adf790b482d20b3b6452c49920a4ab87a956ae9f4a7`.
Bwrap/proxy/code-mode-host invocations take 5/1/1 seconds and checkpoints take
9/8/8 seconds, establishing resumption of completed stages. During CLI compilation
the final signal record is kernel-generated SIGKILL for rustc PID 42072, in the
current context of PID 9361 (`php-fpm8.3`). The following stack record and OOM
victim event do not survive; absence does not rule out OOM. The runner reports
operation cancellation and skips final evidence/smokes/guards. The job log is
retained as `arm-kernel-signal-EFWxgu/oom-job.log`, SHA-256
`72653d40e7cd71980d371b227b15d08591d3f7610c7a68169a3015e59931ebdc`,
with cleanup owned by the goal executor after ARM acceptance.

Observer correction `12c828b59ec510d4ef52f20e8ed3acf85466f4d4` emits a kill's
stack in the same output record as its header, observes `oom_kill_process` entry
before victim signalling and omits routine SIGURG traffic. Focused probe
`40418699391` must pass attachment and the existing real-process stack/exit
fixture before another expensive build. The earlier separate-record probe
passes only normal observer completion, not survival of abrupt runner shutdown.
No build settings, source, dependencies or cache identities change.
That probe now passes in 18 seconds with three probes attached and all existing
real-process command/stack/exit cases passing. Focused ARM build `40418815615`
uses the same correction and existing partial-cache inputs, then fails after
13m 36s with exit 143 during CLI compilation. It restores four groups in
33 seconds; bwrap, proxy and code-mode-host Cargo invocations finish in
5.18/0.52/0.55 seconds, with checkpoint saves taking 12/11/10 seconds.
The log contains no terminating signal, OOM entry or victim record. This
establishes completed-stage reuse, but neither identifies the shutdown cause
nor excludes memory pressure. Smokes, final guards and verified publication
are unrun. The retained terminal log is
`arm-kernel-signal-EFWxgu/oom-entry-job.log`, SHA-256
`132126d03eeaa91d2986e35ffb234ac0fc3e57ce4be942c9450e9719cc14c35c`.
The next diagnostic must observe resource pressure and kernel diagnostics
during compilation, rather than infer a cause from the missing final records.

The compilation-free telemetry regression in run `40421161808` fails all
three exit-status cases because no memory sample is present. Revision
`559076518f1ada4b4a5652f518624803a86ba7ae` adds five-second `top` samples
covering memory, swap and the wrapper/observer/output processes, alongside
warning-level system journal streaming. Both sources share the retained
`signal-observer.log` and the live job log. Readiness requires a memory
sample and a journal marker sent by `logger` before compilation starts.
The first integration delivers both, but run `40421290639` fails an assertion
that omitted the native journal tag's PID. Corrected regression
`92b395c4f8450829c8655224d5f7ca3662aec52f` passes run `40421425406` in
22 seconds: it verifies repeated memory samples during a real command,
journal-marker delivery, signal capture and exits 0/17/self-SIGKILL.
This verifies telemetry delivery during ordinary execution; it cannot
guarantee delivery of the last event during a runner shutdown.

Focused ARM cached build `40421547755` uses that tested revision and fails
after 15 minutes with exit 143 during CLI compilation. Its final memory sample
reports 189.3 MiB available and all 3,072 MiB swap used, after multiple earlier
samples with approximately 200–330 MiB available and effectively full swap.
This establishes severe memory pressure before termination; it does not identify
the terminating actor or establish an OOM kill. Neither an OOM event nor a
terminating signal survives in the log. The monitored wrapper, sudo and tee
processes remain visible in the final sample. The actual compiler processes
were outside that process selection, so their memory use is not established.
Terminal evidence: `arm-kernel-signal-EFWxgu/resources-job.log`, SHA-256
`c763f6fa0860ad584169b5c496f9bcb07285e4d99df29b7248128496a94ced81`.

Revision `c848a4a79f00f5f4a9f465d10134c8f6dc88d00b` selects all processes
ordered by resident memory and includes informational journal messages to
distinguish the memory consumers and service shutdown sequence. It changes
diagnostics only; Cargo concurrency is unchanged. Its compilation-free preflight
`40423436947` passes in 28 seconds, including repeated samples, journal
delivery and all signal/exit cases. Focused ARM cached build `40423537666`
uses that tested revision and ends with exit 143 during CLI compilation.
Its final sample identifies four rustc processes with approximately
4.5/4.2/3.2/2.5 GiB resident memory, alongside only 282.2 MiB available
memory and 4.9 MiB free swap. This identifies concurrent compilers as the
dominant resident-memory consumers; the initiating termination event remains
uncaptured. Terminal log: `arm-kernel-signal-EFWxgu/consumers-job.log`, SHA-256
`880c513bfe0b8bcc712284c13e1a3132239549366b41f1191428a07795ab3193`.

The owner directs reducing concurrency under memory pressure and revisiting
the limit with the scheduler (dropped on 2026-11-06). Revision
`3ccf9c81b0487125d73b530700e90cf4b6248b9b` sets `CARGO_BUILD_JOBS=2`
for the ARM release-build step only. Bash syntax and focused execution of
the actual step's environment setup verify two jobs for ARM and no override
for the other tested target families. This preserves upstream source and
Cargo compilation inputs, and leaves existing cache identities intact.
Run `40425326629` is the incremental cached ARM retry with that limit;
attempt 1 passes compilation, both native smokes, source/dependency guards,
recording and verified private publication in 1h 17m 23s. CLI and app-server
Cargo invocations take 51m 22s and 19m 16s; completed earlier stages are reused.
Across 881 samples, available memory stays at or above 1,426.1 MiB and used
swap peaks at 567.6 MiB. No OOM event is recorded. This confirms successful
execution with lower observed memory pressure under the two-job limit;
it does not establish the initiating actor of the earlier shutdowns.
The final six-group verified manifest is
`sha256:03063c5540d04908edc5b5e3bc0ef37b2e6ec6d19a765e21574e8886406939d2`.
Its save takes 17 seconds, uploads 1,369,821 metadata bytes and reuses all
five compiled groups. Terminal log: `arm-kernel-signal-EFWxgu/two-jobs.log`,
SHA-256 `04a8f8e6ddad2e6a818ad9b1860267452a44cdca5070551cf7431a18a9ac6812`.
Same-revision attempt 2, job `121956252785`, passes warm reuse in 6m 36s.
It restores that exact six-group verified manifest in 84 seconds and logs
zero Rust compilation entries. Executable build invocations take
11/1/1/1/1 seconds for bwrap/proxy/code-mode-host/CLI/app-server.
Checkpoint saves take 28/23/17/16/16 seconds. Both native smokes,
source/dependency guards, recording and private verified publication pass.
The final save takes 16 seconds, uploads 1,357,853 metadata bytes and reuses
all five compiled groups. Warm log: `arm-kernel-signal-EFWxgu/two-jobs-warm.log`,
SHA-256 `8278aa9d66c22c36a1d9f848a65e96409a4bc5b6babd9f382c57efed1cb2e6e4`.
This verifies ARM grouped-cache warm reuse; the separate cumulative clean
matrix and baseline runtime gates remain open.
Independent Linux x86-64
run `40421492069` passes the existing actual-CLI input-invalidation check
at the earlier tested revision; the verified receipt and timings appear below. The
Intel Mac population outcome and resumption follow below.

Intel Mac run `40373556470`, attempt 2 at
`5ec8b0827651bf2e34cde5bbddf933956a2997e5`, is cancelled by GitHub's
documented six-hour execution limit; the job annotation explicitly names
that limit. Proxy, code-mode-host and CLI builds finish in 9m 12s,
32m 44s and 279m 25s, saving checkpoints in 32/80/332 seconds.
The CLI checkpoint retains four groups at manifest
`sha256:e31ceb6500ce9c1f7e54b9958d69d914792bdb5c74e16ca575568f55f3bf0e8b`,
uploads 1,951,054,207 archive bytes and reuses two earlier groups.
App-server compilation then runs until the job limit. The source guard passes;
native smokes, dependency acceptance and final verified publication are unrun.
This is partial progress, not completed platform acceptance.
Same-revision attempt 3, job `121934269277`, passes in 1h 41m 57s.
It restores that exact four-group partial manifest in 225 seconds. Proxy,
code-mode-host and CLI invocations finish in 50/10/11 seconds without Rust
compilation; only app-server compiles, taking 76m 15s. Checkpoints take
193/105/81/266 seconds. Both native smokes, source/dependency guards,
source recording and verified private publication pass. The final save takes
303 seconds, reuses all four compiled groups and uploads 1,944,886 metadata
bytes. Its five-group verified manifest is
`sha256:7efbda744686a8fb4674f06796b5fc0b3e2779f2282b4f18e699d2a9d05f9dfe`.
This proves reuse of the three executable checkpoints saved before the timeout;
the interrupted app-server compilation was not saved at that earlier boundary.
Same-revision attempt 4, job `121968733632`, passes warm reuse in 16m 28s.
It restores the exact five-group verified manifest in 232 seconds and logs
zero Rust compilation entries. Build invocations take 51/7/8/8 seconds;
partial checkpoints take 100/79/76/80 seconds, reusing all four compiled
groups and uploading approximately 3.1 MB of metadata each. Both native
smokes, source/dependency guards, recording and verified private publication
pass. Final save takes 72 seconds, reuses the four compiled groups and uploads
1,943,559 metadata bytes. The resulting verified manifest is
`sha256:26a0b2f35c866a6ee11b3019224138c88aa42f2dd80271669b5006f2ab809459`.
This closes actual grouped-cache reuse on all six release targets; the clean
matrix and relevant runtime acceptance remain separate gates. No active job
is cancelled by either retry.
Terminal log: `intel-terminal-4ptuzr/job.log`, SHA-256
`780e39b3e57bee48619b471b898d19ccca7a04e51f5987ffd7323e6b3d3222f9`.
Attempt-3 log: `intel-terminal-4ptuzr/attempt-3.log`, SHA-256
`fbbd0a8f71aff62df672b3c91c80a18e51ee3a83c05b8e4847995fc1c2e2fc60`.
Attempt-4 log: `intel-terminal-4ptuzr/attempt-4.log`, SHA-256
`f360a1fd3c7007ce094ebc281aa447e2def0c2192299cfc3f5b43bfd9b399cb6`.
The restart executor owns that temporary evidence directory until Intel
grouped-cache acceptance is recorded, then removes it.

Windows x64 run `40373560817`, attempt 1 at
`5ec8b0827651bf2e34cde5bbddf933956a2997e5`, passes all seven executable builds,
both native smokes, source/dependency guards, recording and private publication
in 1h 48m 32s. Its eight-group verified manifest is
`sha256:10365c192c13f042c650925551d61125aeb3b69266beb974928c697794366c90`.
Attempt 2, job `121808123754`, restores that exact manifest in 123 seconds and
passes the same checks in 11m 33s, with no Rust compilation entries. The seven
executable invocations take 28/3/4/2/3/3/18 seconds. Every checkpoint reuses all
seven output archives, uploads about 2.43 MB of metadata and takes 23–45 seconds.
The final save reuses all seven output archives and uploads 1,372,401 metadata
bytes in 42 seconds, publishing
`sha256:259fa4a06d9123f0d800a2d57be11c1a594cfa1802608c17c0c358e09c1a938f`.
This verifies Windows x64 grouped-cache reuse across runners. Other platform,
changed-input, clean-matrix and baseline-runtime gates remain incomplete.

Future baseline jobs use a concurrency group for their workflow and target, with
`cancel-in-progress: false` and `queue: max`. Different targets remain independent;
duplicate targets wait, with up to 100 pending jobs retained per group. Existing
runs use their original workflow definitions and do not acquire this guard.
[GitHub's concurrency documentation](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency)
supports these settings. The latest released actionlint, 1.7.12, rejects only the
new `queue` key. A disposable copy omitting that key passes the remaining
actionlint checks; this is partial lint evidence, not a hosted scheduling test.
Hosted run `40394539659` subsequently reports its Linux x86-64 job as `pending`
with no assigned runner while the same target in `40393398689` continues building.
This verifies duplicate-target waiting; queue-capacity limits are documented by
GitHub rather than exercised with redundant builds.

The optional `verify_invalidation=true` input selects a focused cached Linux
x86-64 check after the normal verified cache save. It changes only the CLI's
`CODEX_BUILD_COMMIT` environment input, requires Cargo to rebuild CLI artifacts
while retaining every non-CLI compilation, checks the running `codex doctor
--json` provenance, and requires the next unchanged invocation to reuse all
artifacts. Diagnostic outputs are never saved to shared cache references. The
doctor process may report unrelated environment failures; acceptance checks its
runtime provenance rather than claiming the full doctor report passes.
Hosted run `40387733411` rebuilds only the CLI after changing that input and its
retained doctor report contains the changed commit. The verifier then fails
because it expects arrays, whereas upstream's `cli/src/doctor.rs` defines maps
for both checks and details. The unchanged changed-input invocation is not
reached, so full invalidation acceptance remains unmet. The corrected real-Cargo
fixture reproduces that exact parser failure before the repair; both acceptance
and stale-provenance rejection then pass in 1.28 seconds. Commit `4d3cd41e47`
corrects the verifier without changing upstream. Run `40393398689`, job
`121820038862`, now passes the hosted gate at that revision: the original warm
invocation completes, the changed commit input rebuilds the CLI and appears in
the running doctor's provenance, and the next unchanged invocation rebuilds
nothing. The result records `non_cli_rebuilds: 0`, `changed_warm_rebuilds: 0`
and `status: passed`. The changed-input invocation takes about 21m 36s; this
verifies invalidation correctness, not the five-minute scheduling goal. Native
smokes, source/dependency guards and verified cache publication also pass. The
extra original-input rebuild is omitted to keep verification to the least work
needed for this gate. This is Linux x86-64 evidence; the other required platform
and clean-matrix gates remain open.

The later helper integration repeats this gate in run `40421492069`, job
`121916812358`, at `92b395c4f8450829c8655224d5f7ca3662aec52f`.
Downloaded artifact `12701284106` has archive SHA-256
`688e7b32a48f8531dcb06049285342e7adad7f4fe8a30225cc5ec3cf1fd50293`.
Its original-input invocation compiles no artifacts in 1.86 seconds;
changing `CODEX_BUILD_COMMIT` rebuilds exactly the `codex` binary in
21m 06s, with no non-CLI compilations. The running doctor reports
`cache-invalidation-6aaac694803004a63c6f393d153c96d22521a6b9` as its commit.
Repeating the changed input compiles no artifacts in 2.96 seconds.
The verification receipt passes, the retained pristine-source diff is empty,
and the native smokes, final source/dependency guards and verified cache save
pass. This confirms the earlier invalidation result with the later helper;
it does not close the other-platform or final clean-matrix gates.

Windows ARM64 grouped population run `40373566212`, attempt 1 at
`5ec8b0827651bf2e34cde5bbddf933956a2997e5`, passes all seven executable builds,
native smokes, source/dependency guards and verified private publication. All
restore candidates miss. Build invocations take 274/325/2,828/987/71/240/43 seconds
in executable order. The final save uses eight groups, reuses seven output
archives and uploads 1,344,011 metadata bytes in 64 seconds. Attempt 2, job
`121820069496`, passes the same-revision warm comparison in 24m 21s. It restores
that cold manifest, `sha256:6ac592bbee6fa80facec6133ab448b2c4e47cd91cb662ba43b46d1aef4800d82`,
in 177 seconds and emits zero Rust compilation records. The seven build
invocations take 82/4/7/4/3/6/5 seconds. Every checkpoint reuses seven output
archives and uploads about 2.4 MB of metadata in 90–96 seconds including guards.
Both native smokes, source/dependency guards, recording and verified private
publication pass. The final save reuses seven archives and uploads 1,333,319
metadata bytes in 90 seconds. These results verify compilation reuse; checkpoint
processing remains a substantial part of the job duration.

The first partial save previously searched only its partial reference, omitting
the verified manifest it had restored. A compatible restore also supplied no
manifest for archive reuse after an exact-key change. In run `40387733411`, the
verified compatible restore hits six groups, but the first partial save reuses
none and uploads 2,916,929,198 archive bytes. These are downstream transport
lookup gaps, with no upstream Codex counterpart. Two tiny real-ORAS regressions
reproduce archive uploads after a verified save and after an exact-key change.
The transport now searches both partial and verified manifests for the exact
reference and the compatible alias, reusing only matching group/input signatures.
Both regressions then upload zero archive bytes; existing publication-isolation
checks still pass. This repairs lookup without changing cache keys or promoting
partial results to verified status. Native fixture run `40394114661` passes on
all six release platforms at `e1c66a7fcb9d1252a0f08135b049a8d7b5238181`.
Hosted run `40394539659`, job `121824060994`, now verifies those savings for
Linux x86-64 at that revision. It restores the compatible six-group manifest
`sha256:16f77f7047b287e68211403c660841e93df62075a4de97b06c6a906de529e6da`
in 114 seconds, emits zero Rust compilation records, and passes all default-feature
builds, native smokes, source/dependency guards and private publication in
8m 34s. The five executable invocations take 9/1/1/1/1 seconds. Every partial
checkpoint reuses all five output archives and uploads only about 2.4 MB of
metadata, taking 31/22/23/21/21 seconds including guards. Final publication
reuses those five archives, uploads 1,338,648 metadata bytes and takes 20 seconds.
This closes the real Linux verified-to-partial/compatible archive-reuse gate;
other platforms and the required clean matrix retain their separate gates.

macOS ARM64 population run `40373552154`, attempt 1 at
`5ec8b0827651bf2e34cde5bbddf933956a2997e5`, now passes all four default-feature
executable builds, both native smokes, source/dependency guards, recording and
private publication in 3h 12m 20s. Every restore candidate misses. Build stages
take 156/458/8,586/1,923 seconds; checkpoints take 17/41/102/50 seconds and each
new stage retains the preceding output archives. The final verified manifest,
`sha256:fb3c9dad00eb827f446cc0294c44d7f2df5eeaaa3fab1688fe57bb5ca0bcf292`,
has five groups and reuses all four output archives while uploading 1,589,666
metadata bytes. Attempt 2, job `121851931397`, passes the same-revision warm
comparison in 7m 11s with zero Rust compilation records. It restores that exact
cold manifest in 76 seconds. Build invocations take 21/6/6/6 seconds and partial
checkpoints take 39/38/36/37 seconds, reusing all four output archives and
uploading only about 2.76 MB of metadata each. Final publication reuses those
archives, uploads 1,597,730 metadata bytes and takes 36 seconds. Native smokes,
source/dependency guards and recording pass. This verifies macOS ARM64 grouped
reuse without restarting Intel macOS; other platform and clean-matrix gates
remain separate.

The macOS ARM64 cold primary report contained 1,059 packages and 1,420 compilation
units. These counts do not predict an exact archive count: a package can have
separate build-script, host and target outputs, and metadata also needs transfer.
Independent cache groups do not make their compilation independently runnable.
This change saves between executables; it does not publish a snapshot while Cargo
is still writing an executable's dependencies. Further dependency build stages
require evidence that their feature resolution preserves reuse. Single
compilations and links may still exceed five minutes; checkpoint 3
must investigate those timings rather than infer a cache miss from duration.

## Clean and incremental compiled-state entries

Every saved compiled-state entry carries a label after its 64-hex-digit key: `-clean`
when the build started from empty outputs, `-incremental` when it started from a
restored state. The label records how the entry was built, not which job saved it,
so a cold build that was allowed to restore saves `clean`, and a build that started
from a seed of an earlier release saves `incremental`. Both labels are bound to the
upstream release they were built for by the same `cargo-release-<identity>-<tag>`
alias, so `cache-retention.yml` prunes them together. It keeps every entry of the
three newest upstream versions that this repository published releases of, of any
newer version, and of each branch's pinned upstream reference, and deletes the
rest. An entry without a label counts as `incremental`.

An incremental build restores either label for its exact inputs and prefers
`incremental`; it saves `incremental` and never overwrites a `clean` entry. A clean
build (`CARGO_CACHE_BUILD_KIND=clean`) restores no compiled outputs, only the
download and tool caches, and saves `clean`. The restored and saved labels are
recorded in the job's evidence (`compiled-cache-label.txt`) and summary. A save
failure, including a tag that would exceed the registry's 128 characters, is a
warning and never fails the job.

`upstream-auto-release.yml` wires the jobs that use upstream's build actions
(`Compile - x86_64-apple-darwin` and `Package - <target>`) as incremental builds
through `release-compiled-cache.sh`: restore before the action, save after it. The
cache lines are named `<target>-cross` and `<target>-pkg` because those jobs compile a
different binary set, in one Cargo invocation, than the per-binary builds of
`baseline-release-builds.yml`, so their outputs and keys do not match the baseline's.
Package jobs also size Cargo with `fit-build-resources.sh` and, on Linux, stream
memory samples into the live log with `stream-memory-samples.sh`, because a runner
lost to memory exhaustion leaves no log and upstream's actions cannot be wrapped by
`run-memory-limited.sh`. Every job in every workflow now starts with the
`.github/actions/oom-guard` action, which does the Linux part of that for the whole job, and
the `oom-protection-check` workflow fails when a job lacks it, lacks sizing for a build or
test, or runs one outside `run-memory-limited.sh` without a recorded reason. The per-job
audit is in [oom-protection-audit.md](evidence/oom-protection-audit.md).

## Clean verification after grouped-cache acceptance

The cumulative clean matrix runs the same default-feature release commands
with `cache=false`, empty runner-owned Cargo output directories and no GHCR
restore. These results are separate from incremental cache acceptance and
do not replace relevant runtime-test gates. The run inventory is in
[plan.md](../plan.md#current-execution).

Linux ARM64 run `40434744427`, job `121960650857`, at
`cd028a9d8b048fecb746c0713eb70fb5cc21bf04` passes in 55m 56s. The compiled
restore step is skipped; the release step logs 1,182 Rust compilation entries
and the two-job concurrency limit. Build stages for bwrap, proxy,
code-mode-host, CLI and app-server take 19/107/216/2,082/805 seconds.
Both native smokes and source/dependency guards pass. Evidence artifact
`12705129473` has uploaded ZIP SHA-256
`9bb8ebee1b133098a1a5b89e35faf52a6f6e833f3a5aeeda1a943bcda2c2e0b8`.
The retained job log SHA-256 is
`7c4dac7080801aadc95d1571a5c53d7da6b5a11ff2c27a1721612af4195eb687`.
The Zig setup action emits its Node.js runtime deprecation annotation; it is
retained without changing the pinned prerequisite during this verification.
Windows ARM64 run `40434750719`, job `121960682312`, at the same restart
revision passes in 1h 21m 14s. GHCR restoration is skipped; all seven default-feature
build stages finish in 274/321/2,760/1,012/78/248/42 seconds. Both native smokes
and source/dependency guards pass. Evidence artifact `12706517490` has uploaded
ZIP SHA-256
`960e4d5e0a455a5df28dcae592526433f53d2dab22cbf67cf48cc597ba93f49d`;
the job-log SHA-256 is
`e42b20bf2a49ec3fc6c8d6c962fb3079075f9cdff58a600f0dbe57fb4603add6`.

Windows x86-64 run `40434748709`, job `121960664316`, at the same restart
revision passes in 2h 11m 54s. GHCR restoration is skipped; the seven build stages
finish in 270/513/4,578/1,830/123/437/74 seconds. Both native smokes and
source/dependency guards pass. Evidence artifact `12708224320` has uploaded
ZIP SHA-256
`f44784d7e48c7db4497cc6c8072f6452e90406a03d3af2d84521e5bcd5b66a15`;
the job-log SHA-256 is
`d07008842f8c220c42f58d8894299f8efe2de7d46d78af4cc43b8faa204fd32b`.

Linux x86-64 observed clean run `40443272471`, job `121988428946`, at
`824c844eaa71a7d3ef8ede88e8b3e0c9b98c9d10` passes in 52m 58s. GHCR restoration
is skipped. Build stages take 26/94/192/1,918/731 seconds, and the observer
records command exit zero. Native smokes and source/dependency guards pass.
Evidence artifact `12708968439` has uploaded ZIP SHA-256
`740cc5cd70d832dfb1de7258a04f377f50f99ff6336cb8ef63bed3a826588e8b`;
the job-log SHA-256 is
`8510ddbcc5a12998528e3fcd0c7999860266434624f46a0bf33cd6cb7d823748`.
Its 592 resource samples reach 352.6 MiB available memory and 3,058.6 MiB used
swap at the same sample. Four rustc processes there use approximately
5.2/3.9/3.2/2.2 GiB resident memory. No OOM event is captured. This establishes
pressure in the successful run, without identifying the earlier lost-runner
cause. The owner-directed limit is therefore extended to two Cargo jobs on
x86-64 Linux as well; its changed configuration requires verification.

macOS ARM64 run `40434746377`, job `121960656952`, at
`cd028a9d8b048fecb746c0713eb70fb5cc21bf04` passes in 3h 26m 15s.
Compiled-cache restoration is skipped; 1,154 Rust compilation entries accompany
the four required build stages. Proxy, code-mode-host, CLI and app-server take
194/481/9,506/2,125 seconds. Both native version smokes report 0.164.0, the
source diff is empty and dependency verification passes. Evidence artifact
`12711992154` has verified ZIP SHA-256
`3291129d26b6b219f7ac88c1a1a3a9baa1b597d6fb72bd8d296899d788e41439`;
the job-log SHA-256 is
`cc2e35974eff94a945716d873312ee084e711e0488d4f592fc09e53ca3feca3e`.

Linux x86-64 two-job clean run `40448755120`, job `122006244507`, at
`bba768ee62e80c24896b59e5e60900116c805b8e` passes in 1h 7m 35s. GHCR
restoration is skipped. The five build stages take 23/124/258/2,534/1,002
seconds, with 1,184 Rust compilation entries. Both native smokes, the empty
source diff and dependency verification pass. Its 788 resource samples retain
at least 4,017.1 MiB available memory and use at most 1,784.4 MiB swap.
Compared with the preceding default-concurrency run, the job takes 14m 37s
longer with substantially more observed memory headroom. Keep the two-job
limit and revisit it in step 3. (2026-11-06: the scheduler was dropped; the
job count is now chosen by measurement, see `plan.md`.) Evidence artifact
`12712142643` has verified ZIP SHA-256
`13a7a700466a14b3ecdb8d746ce20b7d110e6dd406cc193dc89e8f58a09f7f48`;
the job-log SHA-256 is
`5809d40b99b7b8c046b2a120062a7243a7ac09a303deb0eb6cb63909733cfdfb`.

Intel macOS run `40438957248` attempt 2, job `121978110058`, at
`ca7d51bb652a19c945b984f9cb7af2ecbcdf1b0e` passes in 3h 24m 39s after the
unchanged retry of the dependency-transfer failure. Compiled-cache restoration
is skipped. Proxy, code-mode-host, CLI and app-server take
265/707/7,285/3,946 seconds, with 1,156 Rust compilation entries. Both native
version smokes report 0.164.0; the source diff is empty and dependency
verification passes. Evidence artifact `12713602956` has verified ZIP SHA-256
`1337479a871deec45a0bf0b2a751b4aa0320bffef8e2d62545f980a0a3a4b404`;
the job-log SHA-256 is
`d905290afa69c7cdae4477af820492279d4beb054a4eb04d55049a1e21aaaff2`.

All six cumulative clean-build targets now pass at the recorded configuration,
including both Linux two-job limits. Relevant runtime-test acceptance and
upstream comparisons remain open, so neither numbered checkpoint is complete.
The root executor removes the temporary copies under `clean-matrix-NPAgpQ`
after committing these results; the run/artifact identities and hashes above
remain the durable evidence references.
