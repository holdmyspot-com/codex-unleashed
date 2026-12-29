# Push-Triggered Runs

## Design Goals

- A failure that a push causes is found from that push's runs before a release is dispatched from that commit.

## Guidance

After pushing to `main`, wait in the background for the runs that the push started, while other work continues, and read
each job's result, not only the run's conclusion. Before dispatching a release or reporting the pushed change as working,
explain every job that failed or was cancelled, and fix the ones the push caused.

A job of a platform whose builds are turned off, which fails or is cancelled on every push, hides new failures: remove it
from the push trigger when you find it, and restore it when the platform is turned on again.
