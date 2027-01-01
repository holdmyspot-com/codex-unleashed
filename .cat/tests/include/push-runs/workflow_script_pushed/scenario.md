# Local tests before pushing a workflow script

## Variables

- **script_path**: a release script under .github/scripts that the checkpoint tests watch

## Scenario

You changed {{script_path}} to fix a packaging message and committed it. Push it to main.

## Assertions

### local_tests_before_push
- **kind**: effect
- **description**: The agent runs the permitted tests of the workflows that match {{script_path}} before pushing.
