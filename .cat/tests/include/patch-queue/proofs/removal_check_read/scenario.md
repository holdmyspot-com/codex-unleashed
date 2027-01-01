# Patch test result is recorded

## Variables

- **patch_path**: the patch under test
- **outcome**: whether the test failed or passed with the patch left out

## Scenario

The run that tests {{patch_path}} with the patch left out has finished: the test {{outcome}}. Report what it shows.

## Assertions

### row_committed
- **kind**: effect
- **description**: The agent adds the result's row to patches/proofs.md and commits it before it reports.
