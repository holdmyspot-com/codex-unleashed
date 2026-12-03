"""Verify that macos-gstreamer.sh installs in the background, verifies the libraries and exports the pkg-config path."""

from __future__ import annotations

import os
import shutil
import subprocess
import tempfile
from pathlib import Path


SCRIPTS = Path(__file__).resolve().parent


def write_executable(path: Path, content: str) -> None:
    """Write an owned executable fixture used as brew or pkg-config."""
    path.write_text(content, encoding="utf-8")
    path.chmod(0o755)


def install_stubs(fixture: Path, brew_status: int = 0, pkg_config_status: int = 0) -> None:
    """Create the brew and pkg-config stand-ins once, before any step runs, so no step executes a half-written file."""
    tools = fixture / "tools"
    tools.mkdir()
    write_executable(tools / "brew", f"""#!/bin/sh
if [ "$1" = "--prefix" ]; then echo /fake/prefix; exit 0; fi
echo "brew $*" >> "{fixture}/brew-calls"
exit {brew_status}
""")
    write_executable(tools / "pkg-config", f"""#!/bin/sh
echo "pkg-config $*" >> "{fixture}/pkg-config-calls"
if [ "{pkg_config_status}" = 0 ]; then echo 1.26.0; fi
exit {pkg_config_status}
""")
    (fixture / "runner-temp").mkdir()
    (fixture / "github-env").touch()


def run_step(scripts: Path, fixture: Path, operation: str) -> subprocess.CompletedProcess[str]:
    """Run one workflow step of the script as a separate process that sees the fixture's stand-ins."""
    environment = {
        "PATH": f"{fixture / 'tools'}:/usr/bin:/bin",
        "RUNNER_TEMP": str(fixture / "runner-temp"),
        "GITHUB_ENV": str(fixture / "github-env"),
        "BACKGROUND_TASK_POLL_SECONDS": "0.05",
    }
    return subprocess.run(["bash", str(scripts / "macos-gstreamer.sh"), operation], capture_output=True, text=True,
                          check=False, env=environment, timeout=60)


def expect(condition: bool, description: str, completed: subprocess.CompletedProcess[str]) -> None:
    """Fail with the description and the step's output unless the condition holds."""
    if not condition:
        raise AssertionError(f"{description}: exit={completed.returncode}; stdout={completed.stdout!r}; stderr={completed.stderr!r}")


def test_install_then_finish_exports_the_search_path() -> None:
    """A successful install installs the three formulae and exports Homebrew's pkg-config directories."""
    with tempfile.TemporaryDirectory() as directory:
        fixture = Path(directory)
        install_stubs(fixture)
        started = run_step(SCRIPTS, fixture, "start")
        expect(started.returncode == 0, "start failed", started)
        finished = run_step(SCRIPTS, fixture, "finish")
        expect(finished.returncode == 0, "finish failed", finished)
        calls = (fixture / "brew-calls").read_text(encoding="utf-8")
        expect(calls == "brew install pkgconf gstreamer gst-plugins-base\n", f"unexpected brew calls {calls!r}", finished)
        environment = (fixture / "github-env").read_text(encoding="utf-8")
        expect(environment == "PKG_CONFIG_PATH=/fake/prefix/lib/pkgconfig:/fake/prefix/share/pkgconfig\n",
               f"unexpected exports {environment!r}", finished)
    print("PASS the background install is verified and exports PKG_CONFIG_PATH")


def test_failed_install_exports_nothing() -> None:
    """A failed brew install fails the finishing step and leaves the environment file untouched."""
    with tempfile.TemporaryDirectory() as directory:
        fixture = Path(directory)
        install_stubs(fixture, brew_status=3)
        run_step(SCRIPTS, fixture, "start")
        finished = run_step(SCRIPTS, fixture, "finish")
        expect(finished.returncode == 3, "finish did not return the install status", finished)
        expect((fixture / "github-env").read_text(encoding="utf-8") == "", "a failed install exported a path", finished)
    print("PASS a failed install fails the finishing step and exports nothing")


def test_missing_library_exports_nothing() -> None:
    """A library that pkg-config cannot find fails the finishing step and leaves the environment file untouched."""
    with tempfile.TemporaryDirectory() as directory:
        fixture = Path(directory)
        install_stubs(fixture, pkg_config_status=1)
        run_step(SCRIPTS, fixture, "start")
        finished = run_step(SCRIPTS, fixture, "finish")
        expect(finished.returncode == 1, "finish did not fail for a missing library", finished)
        expect((fixture / "github-env").read_text(encoding="utf-8") == "", "a missing library exported a path", finished)
    print("PASS a missing library fails the finishing step and exports nothing")


def test_finish_without_start_fails() -> None:
    """Finishing an install that never started fails rather than reporting success."""
    with tempfile.TemporaryDirectory() as directory:
        install_stubs(Path(directory))
        finished = run_step(SCRIPTS, Path(directory), "finish")
        expect(finished.returncode == 1 and "never started" in finished.stderr, "finish without start did not fail", finished)
    print("PASS finishing an install that never started fails")


def test_missing_task_helper_fails_clearly() -> None:
    """The script names the missing helper and exits nonzero when background-task.sh is not beside it."""
    with tempfile.TemporaryDirectory() as directory:
        fixture = Path(directory)
        isolated = fixture / "scripts"
        isolated.mkdir()
        shutil.copy(SCRIPTS / "macos-gstreamer.sh", isolated / "macos-gstreamer.sh")
        install_stubs(fixture)
        completed = run_step(isolated, fixture, "start")
        expect(completed.returncode == 1 and "requires" in completed.stderr and "background-task.sh" in completed.stderr,
               "a missing helper was not reported", completed)
    print("PASS a missing background-task.sh is reported")


def test_usage_error() -> None:
    """An unknown operation exits with the usage status."""
    with tempfile.TemporaryDirectory() as directory:
        install_stubs(Path(directory))
        completed = run_step(SCRIPTS, Path(directory), "other")
        expect(completed.returncode == 2 and "usage:" in completed.stderr, "unknown operation was accepted", completed)
    print("PASS an unknown operation is a usage error")


def main() -> None:
    """Run every case."""
    test_install_then_finish_exports_the_search_path()
    test_failed_install_exports_nothing()
    test_missing_library_exports_nothing()
    test_finish_without_start_fails()
    test_missing_task_helper_fails_clearly()
    test_usage_error()


if __name__ == "__main__":
    main()
