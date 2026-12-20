## Exceptions

## Design Goals

- Reserve each Java exception type for the condition it signals, and keep tests and unchecked boundaries explicit about
	the exceptions involved.

## Guidance

Catch `AssertionError` only when it is explicitly part of top-level error reporting. Never catch `Error` generically.

When pouch is available and a checked exception must cross an unchecked boundary, use
`WrappedCheckedException.wrap(cause)` rather than a generic `RuntimeException` wrapper.
