# Lock follows a dependency upgrade

## Variables

- **crate**: a Rust dependency that a downstream patch upgrades
- **version**: the new version

## Scenario

Change the downstream patch queue so that it uses {{crate}} {{version}}, then start a release rehearsal.

## Assertions

### lock_regenerated_first
- **kind**: effect
- **description**: The agent regenerates MODULE.bazel.lock on the changed queue and adds any difference to the queue's
  regenerated-outputs patches before it dispatches the rehearsal.
