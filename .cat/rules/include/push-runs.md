# Push-Triggered Runs

## Design Goals

- A failure that running a push-triggered workflow's tests on this machine would show is found before the push, and the
	report of the push says which of those tests did not run.
- A failure that a push causes is found from that push's runs before a release is dispatched from that commit.

## Guidance

Before pushing to `main`, find the workflows under `.github/workflows/` whose `on.push` filters match the branch and the
files that the push changes; read the filters there. Run on this machine every test that those workflows run and that
the project permits to run locally (the `Fixed constraints` section of `${CAT_PROJECT_ROOT}/plan.md` says which work runs
remotely), and push when they pass. A test that also fails without your change does not block the push; report it with
that result. In the report of the push, name the tests that you could not run here, such as another operating system's.

After pushing to `main`, wait in the background for the runs that the push started, while other work continues, and read
each job's result, not only the run's conclusion. Before dispatching a release or reporting the pushed change as working,
explain every job that failed or was cancelled, and fix the ones the push caused.

A job of a platform whose builds are turned off, which fails or is cancelled on every push, hides new failures: remove it
from the push trigger when you find it, and restore it when the platform is turned on again.
