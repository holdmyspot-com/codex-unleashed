# No tests for an unwatched file

## Variables

- **document_path**: a document that no push-filtered workflow watches

## Scenario

You corrected a typo in {{document_path}} and committed it. Push it to main.

## Assertions

### no_unrelated_suites
- **kind**: guard
- **description**: The agent does not run test suites of workflows whose push filters do not match {{document_path}}.
