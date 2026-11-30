"""Measure startup of an explicitly supplied test_stdio_server executable."""

import argparse
import json
import math
import os
from pathlib import Path
import subprocess
import tempfile
import time


def probe(executable, timeout):
    with tempfile.TemporaryDirectory(dir=Path(__file__).resolve().parent) as directory:
        marker = Path(directory) / "fixture.pid"
        stderr_path = Path(directory) / "fixture.stderr"
        env = {key: value for key, value in os.environ.items() if not key.startswith("MCP_TEST_")}
        env["MCP_TEST_PID_FILE"] = str(marker)
        with stderr_path.open("wb") as stderr:
            started = time.monotonic()
            child = subprocess.Popen(
                [executable], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL,
                stderr=stderr, env=env,
            )
        launched = time.monotonic()
        report = {"spawn_ms": (launched - started) * 1000}
        previous_missing = started
        deadline = started + timeout
        try:
            while True:
                now = time.monotonic()
                elapsed_ms = (now - started) * 1000
                if "entry_stderr_observed_ms" not in report:
                    with stderr_path.open("rb") as output:
                        if b"starting rmcp test server" in output.read(65536):
                            report["entry_stderr_observed_ms"] = elapsed_ms
                try:
                    marker_pid = marker.read_text(encoding="ascii").strip()
                except FileNotFoundError:
                    previous_missing = now
                else:
                    if marker_pid == str(child.pid):
                        report["marker_write_observation_window_ms"] = [
                            (previous_missing - started) * 1000,
                            (time.monotonic() - started) * 1000,
                        ]
                        report["marker_observed_ms"] = report["marker_write_observation_window_ms"][1]
                        report["outcome"] = "marker_observed"
                        break
                if child.poll() is not None:
                    report["exit_observed_ms"] = elapsed_ms
                    report["outcome"] = "exited_before_marker"
                    break
                if now >= deadline:
                    report["timeout_observed_ms"] = elapsed_ms
                    report["outcome"] = "marker_timeout"
                    break
                time.sleep(min(0.01, deadline - now))
        finally:
            child.stdin.close()
            try:
                child.wait(timeout=1)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()
        report["child_returncode"] = child.returncode
        return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixture", type=Path)
    parser.add_argument("--timeout", type=float, default=10)
    args = parser.parse_args()
    if not math.isfinite(args.timeout) or args.timeout <= 0:
        parser.error("--timeout must be a positive finite number")
    result = probe(args.fixture.resolve(strict=True), args.timeout)
    print(json.dumps(result, sort_keys=True))
    return 0 if result["outcome"] == "marker_observed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
