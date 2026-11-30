# Programs That Jlink Launchers Start

## Design Goals

- Let a program that the tooling launcher starts read any argument text exactly as its caller wrote it, and run a
	command on its caller's behalf in the environment that its caller gave the launcher.

## Guidance

The launcher passes its caller's environment, working directory, and arguments to the program unchanged: a caller's
empty argument, argument with spaces, `$`, or newline arrives as written. It adds no environment variable and restores
none; its only addition is the `java.io.tmpdir` system property taken from `TMPDIR`. Do not make a program depend on a
variable that a launcher sets or restores, and do not add launcher-side environment handling to a program.

A program that runs a command on its caller's behalf gives that command the environment that the program received.
Read that environment once, in `main`, and pass it on as a parameter, as `Main` does for `CargoCacheParts.run`.
