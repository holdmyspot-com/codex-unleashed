# Python in Codex Unleashed

This page lists where builds, tests and releases use Python, for maintainers who decide whether a new task may use it.
Write the project's own release tooling in Java. Keep this list current when you add or remove a use.

## The project's own Python

Every file is a test or a diagnostic probe. None ships in a release or produces a release file.

- Tests of workflow scripts: `.github/scripts/test-*.py`.
- Test files that patches add: `.github/scripts/test-code-mode-symbol-validation.py`,
  `third_party/voice/test_bazel_native.py` and `third_party/voice/test_windows_crt.py`.
- Probes: `.github/scripts/probe-runner-signals.py`, `.github/scripts/probe-nested-bwrap.py` and
  `.github/scripts/diagnostics/windows-process/launch_process_probe.py`.
- Short inline programs: a name lookup timing in `baseline-macos-tests.yml`, and fixtures inside shell and Rust tests.

## Upstream Python that builds and tests run

Patches change some of these files; the changes stay in Python because the files are upstream's.

- Voice component build: the scripts under `third_party/voice/`, including `build_native.py`.
- Package assembly and archives: `scripts/build_codex_package.py` and `python -m codex_package.archive`, which the Java
  tooling calls.
- Package smoke tests: `scripts/codex_package/smoke_tests/`.
- Checks: `tools/argument-comment-lint/`, the schema fixture writer `write_schema_fixtures.py`, and the formatting
  check `just fmt-check`.

## Third-party tools

The workflows install Python with `actions/setup-python` and run upstream tests with `uv` and `pytest`. The Java tooling
also records the installed Python version.
