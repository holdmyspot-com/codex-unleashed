# Fragile Hosted Builds

## Design Goals

- Let one failure of a fragile hosted build name its cause, so that no second hosted run is needed only to learn it.

## Guidance

A hosted build is fragile when it runs a test that is new or changed for a platform the local build cannot run, or a
test that failed or flaked on that platform before. Run a fragile build with debug diagnostics from its first attempt:

- Start it, or rerun a failed one, with GitHub's debug logging: `gh run rerun <run-id> --failed --debug`, or set the
	repository variables `ACTIONS_STEP_DEBUG` and `ACTIONS_RUNNER_DEBUG` to `true` before dispatching or pushing.
- Make every assertion of the test name the input that broke it (the failing name, path or case), not only the value
	that was expected.
- Keep complete stack traces in its reports (`-Dsurefire.trimStackTrace=false` for a Maven test), and keep its reports
	as an artifact, as `release-checkpoint-tests.yml` does with its surefire reports.
