# Project Evidence Directories

## Design Goals

- Locate retained output for each delegated or background task in its owning session.

## Guidance

Keep each delegated or background task's evidence under a separate child of `${CAT_TEMP}`. When starting a background
command whose result someone will read later, send its logs, captured outputs and result to that directory.

Before acting on a delegated report's claim about a CI run, such as an exact cache hit, a crate count or a passing proof,
check it against that run's log yourself, and check every run the claim covers, not only the first. Pass on to the user
only claims you have checked, and correct a wrong claim when you report it.
