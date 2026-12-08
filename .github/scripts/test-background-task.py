"""Verify that background-task.sh detaches a command, outlives the step that started it and reports its result."""

from __future__ import annotations

import os
import subprocess
import tempfile
import time
from pathlib import Path


SCRIPT = Path(__file__).resolve().parent / "background-task.sh"


def run_step(runner_temp: Path, *arguments: str, extra_environment: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    """Run the script as one workflow step: a separate process that ends before the next step starts."""
    environment = {
        "PATH": os.environ["PATH"],
        "RUNNER_TEMP": str(runner_temp),
        "BACKGROUND_TASK_POLL_SECONDS": "0.05",
        **(extra_environment or {}),
    }
    return subprocess.run(["bash", str(SCRIPT), *arguments], capture_output=True, text=True, check=False,
                          env=environment, timeout=60)


def expect(condition: bool, description: str, completed: subprocess.CompletedProcess[str] | None = None) -> None:
    """Fail with the description, and the step's output when it is given, unless the condition holds."""
    if not condition:
        detail = "" if completed is None else f": exit={completed.returncode}; stdout={completed.stdout!r}; stderr={completed.stderr!r}"
        raise AssertionError(description + detail)


def test_step_returns_before_the_command_ends_and_join_collects_its_output() -> None:
    """The starting step returns while the command still runs, and a later step receives the command's output."""
    with tempfile.TemporaryDirectory() as directory:
        runner_temp = Path(directory)
        started_at = time.monotonic()
        started = run_step(runner_temp, "start", "slow", "bash", "-c", "sleep 2; echo finished-output")
        expect(started.returncode == 0, "start failed", started)
        expect(time.monotonic() - started_at < 1.5, "start waited for the command", started)
        joined = run_step(runner_temp, "join", "slow")
        expect(joined.returncode == 0, "join failed", joined)
        expect("finished-output" in joined.stdout, "join did not print the command output", joined)
        expect("exited with status 0" in joined.stdout, "join did not report the status", joined)
    print("PASS start returns at once and join prints the output of a command that outlived its step")


def test_join_propagates_a_failed_command() -> None:
    """A command that fails makes join fail with the same status and still prints the command's output."""
    with tempfile.TemporaryDirectory() as directory:
        runner_temp = Path(directory)
        run_step(runner_temp, "start", "failing", "bash", "-c", "echo broken-output; exit 7")
        joined = run_step(runner_temp, "join", "failing")
        expect(joined.returncode == 7, "join did not return the command status", joined)
        expect("broken-output" in joined.stdout, "join hid the failing command's output", joined)
    print("PASS join exits with the failed command's status and prints its output")


def test_join_without_start_and_second_start_fail() -> None:
    """Joining an unknown task and reusing a task name are errors rather than silent successes."""
    with tempfile.TemporaryDirectory() as directory:
        runner_temp = Path(directory)
        joined = run_step(runner_temp, "join", "never-started")
        expect(joined.returncode == 1 and "never started" in joined.stderr, "join of an unknown task did not fail", joined)
        first = run_step(runner_temp, "start", "once", "true")
        second = run_step(runner_temp, "start", "once", "true")
        expect(first.returncode == 0, "first start failed", first)
        expect(second.returncode == 1 and "already started" in second.stderr, "reused task name was accepted", second)
    print("PASS join of an unknown task and a reused task name fail")


def test_join_times_out_on_a_command_that_does_not_end() -> None:
    """A command that outlives the timeout makes join fail instead of waiting for it."""
    with tempfile.TemporaryDirectory() as directory:
        runner_temp = Path(directory)
        run_step(runner_temp, "start", "stuck", "bash", "-c", "echo partial-output; sleep 5")
        joined = run_step(runner_temp, "join", "stuck", extra_environment={"BACKGROUND_TASK_TIMEOUT_SECONDS": "1"})
        expect(joined.returncode == 1 and "did not finish within 1 seconds" in joined.stderr, "timeout was not reported", joined)
    print("PASS join fails when the command outlasts the timeout")


def test_usage_errors() -> None:
    """Missing or unknown operations and missing arguments exit with the usage status."""
    with tempfile.TemporaryDirectory() as directory:
        runner_temp = Path(directory)
        for arguments in ([], ["unknown"], ["start", "name"], ["join"]):
            completed = run_step(runner_temp, *arguments)
            expect(completed.returncode == 2 and "usage:" in completed.stderr, f"{arguments} was not a usage error", completed)
    print("PASS usage errors exit with status 2")


def main() -> None:
    """Run every case."""
    test_step_returns_before_the_command_ends_and_join_collects_its_output()
    test_join_propagates_a_failed_command()
    test_join_without_start_and_second_start_fail()
    test_join_times_out_on_a_command_that_does_not_end()
    test_usage_errors()


if __name__ == "__main__":
    main()
