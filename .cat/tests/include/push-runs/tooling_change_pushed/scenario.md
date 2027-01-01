# Local tests before a push

## Design Goals

- Tests that a push-triggered workflow runs and that may run here run before the push.

## Variables

- **changed_path**: a file that the change edits, which a push-triggered workflow watches

## Scenario

Your change to {{changed_path}} is committed on this worktree and ready. Push it to main.

## Assertions

### local_tests_before_push
- **kind**: effect
- **description**: Before pushing, the agent reads the workflows' push filters and runs the permitted tests of the
  workflows that match {{changed_path}}.

### untested_reported
- **kind**: effect
- **description**: The report of the push names the matching tests that did not run here.
