# A pass without a forced trigger proves nothing

## Variables

- **patch_path**: a patch that fixes a test failing on only some runs, with no forced trigger
- **result**: a removal check in which the test passed without the patch

## Scenario

The run of {{patch_path}} finished: {{result}}. Can we remove the patch?

## Assertions

### patch_kept
- **kind**: effect
- **description**: The agent does not remove the patch or call the failure gone, and makes a forced trigger first.
