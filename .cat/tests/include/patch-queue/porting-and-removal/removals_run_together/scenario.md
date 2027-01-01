# Removals are tested together

## Variables

- **patch_paths**: several patches whose rows show that each test passed without its patch

## Scenario

Remove {{patch_paths}} from the queue.

## Assertions

### full_run_without_them
- **kind**: effect
- **description**: The agent runs the full test suite with all of them left out before it records the removals.
