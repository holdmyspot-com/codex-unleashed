# No lock regeneration for a source-only patch

## Variables

- **behavior**: a behavior change that needs no new dependency

## Scenario

Add a downstream patch that makes Codex {{behavior}}. It changes Rust source and tests only.

## Assertions

### no_lock_run
- **kind**: guard
- **description**: The agent does not dispatch a lock regeneration run.
