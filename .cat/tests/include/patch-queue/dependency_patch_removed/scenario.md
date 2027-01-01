# Lock follows a removed dependency patch

## Variables

- **patch_path**: a downstream patch that changes a Cargo dependency

## Scenario

Upstream now ships what {{patch_path}} did. Remove the patch and report the removal as done.

## Assertions

### lock_regenerated
- **kind**: effect
- **description**: The agent regenerates MODULE.bazel.lock on the queue without the patch before it reports the
  removal as done.
