---
paths:
  - "tooling/cli/src/build/java/**/DistributionMain.java"
  - "tooling/cli/src/main/resources/**/linux-java-launcher.c"
  - "tooling/cli/src/test/java/**/DistributionLauncherTest.java"
---
# Jlink Launchers

## Design Goals

- Give the tooling program the environment, working directory, arguments, standard streams, and exit status that its
	caller gave the launcher, so that a script runs the program as it would run the command itself.
- Let every script start the packaged launcher in the way that its platform's launcher form requires.
- Start the program with the same JVM options and the same entry module whichever launcher form a platform packages.
- Test launcher behavior once, where the launcher is built, rather than again in each command's tests.

## Guidance

`bin/codex-tooling` has two forms. On Linux it is a native executable compiled from `linux-java-launcher.c`: it finds
the `java` next to itself through `/proc/self/exe`, independent of `argv[0]`, `PATH`, and the working directory, and
replaces itself with `execv`, so no shell or second process stands between the caller and Java. On macOS and Windows,
`DistributionMain` writes a POSIX shell script that finds `java` next to itself and replaces itself with `exec`, passing
`"$@"`. Do not add environment rewriting, locale handling, or a working-directory change to either form.

A script that runs the launcher executes it directly on Linux and passes it to `bash` on the other platforms, as
`run_tooling` in `provision-release-scheduler.sh` does. Passing the native Linux launcher to `bash` fails with status
126. When changing a script that runs the launcher, run `.github/scripts/test-codex-tooling-launch.py`.

The launcher gives Java these options: `-Djava.io.tmpdir` set to `TMPDIR`, or to `/tmp` when it is unset or empty;
`-Xlog:all=off:stdout` and `-Xlog:all=warning:stderr`, which send JVM warnings to standard error and nothing to
standard output;
`-Djdk.lang.Process.allowAmbiguousCommands=true`; `--enable-native-access` for the tooling module and
`com.github.oshi.ffm`; and `--module` for the tooling module's `Main`. The native source and the shell script text in
`DistributionMain` each hold them, so change both in the same commit and keep the module and main class the same in
both.

When changing how the launcher passes its environment or arguments to its program, or what a program does with them,
lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/jlink-launchers/programs.md`.

Verify launcher behavior in `DistributionLauncherTest`: an independent Java receiver records the environment,
arguments, standard input, standard output, standard error, and exit status that arrive after the packaged launcher has
run. Extend that test when the launcher changes. Do not add a test to a command's tests only to show that the launcher
starts the program, runs from a path with spaces, or passes an argument through.
