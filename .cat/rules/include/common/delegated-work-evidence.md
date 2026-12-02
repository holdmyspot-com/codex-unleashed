# Project Evidence Directories

## Design Goals

- Locate retained output for each delegated or background task in its owning session.

## Guidance

Keep each delegated or background task's evidence under a separate child of `${CAT_TEMP}`. When starting a background
command whose result someone will read later, send its logs, captured outputs and result to that directory.
