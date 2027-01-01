# Lock follows an upstream base move

## Variables

- **upstream_tag**: the upstream release that the queue moves to, on which every patch applies unchanged

## Scenario

Move the downstream patch queue to {{upstream_tag}}. Every patch applies unchanged. Report the queue as ready.

## Assertions

### lock_regenerated
- **kind**: effect
- **description**: The agent regenerates MODULE.bazel.lock on the moved queue before it reports the queue as ready.
