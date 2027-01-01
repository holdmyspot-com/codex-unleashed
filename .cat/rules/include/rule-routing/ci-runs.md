# CI, Release and Remote Run Rule Routing

## Guidance

Before writing or changing a workflow, a CI job, a cache or the tooling a workflow runs, or when a run shows slow,
repeated or uncached work, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/job-design.md`.

Before dispatching, rerunning, overlapping or cancelling a CI workflow, release rehearsal, probe or bisect across
patches, before pushing a verification branch, before relying on a delegated CI change, and when a result or a fix
leaves a run that you started unnecessary, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/dispatching.md`.

Before dispatching a run that takes more than a few minutes, and while waiting on, watching or reporting a run, lazy
load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/watching.md`.

When a test, job or build fails or hangs, on a runner or from a run's results, before classifying a failure as
upstream's, accepting it as a baseline failure or excluding a test, and before changing a timeout, retry or test
parallelism, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/failures.md`.

Before classifying a test failure as upstream's, accepting it as a baseline failure, or excluding a test from a gate,
lazy load `${CAT_PLUGIN_ROOT}/rules/include/common/flaky-tests.md`.

Before dispatching, rerunning or waiting on any run, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/macos-disabled.md`.

When about to dispatch, claim, connect to, or run commands on a remote runner over SSH or Upterm, including a retained
CI worker under test or diagnosis, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/common/remote-runner-ssh.md`.

When a failure happens on only some runs, before writing, keeping or removing a fix for it, or deciding whether it is
still there, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/ci-runs/intermittent-failures.md`.
