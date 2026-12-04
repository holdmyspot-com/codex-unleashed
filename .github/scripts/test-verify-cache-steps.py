#!/usr/bin/env python3
"""Exercise the cache-step check on fixture workflows and on this repository's workflows."""

import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("verify-cache-steps.py")
SPEC = importlib.util.spec_from_file_location("verify_cache_steps", SCRIPT)
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)


def workflow(job, name="job"):
    """Returns a workflow whose only job is `job`, a block of lines indented two spaces under `jobs:`."""
    return f"on: push\njobs:\n  {name}:\n{job}"


class VerifyCacheStepsTest(unittest.TestCase):
    """Check which jobs the check accepts and the failure it reports for each rejected one."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name)

    def run_check(self, text, name="fixture.yml"):
        """Writes the workflow and returns (exit status, stderr) of the check on the fixture directory."""
        (self.path / name).write_text(text, encoding="utf-8")
        result = subprocess.run([sys.executable, "-I", str(SCRIPT), "--workflows", str(self.path)],
                                capture_output=True, text=True, check=False)
        return result.returncode, result.stderr

    def test_restore_with_a_matching_save_passes(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - run: bash .github/scripts/release-compiled-cache.sh restore a\n"
            "      - run: bash .github/scripts/release-compiled-cache.sh save a\n"))
        self.assertEqual((0, ""), (status, errors))

    def test_restore_without_a_save_fails(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - run: bash .github/scripts/release-compiled-cache.sh restore a\n"))
        self.assertEqual(1, status)
        self.assertIn("release-compiled-cache.sh restore but never save", errors)

    def test_lint_cache_called_through_a_variable_needs_a_save(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - run: |\n"
            "          cache=.github/scripts/lint-compiled-cache.sh\n"
            "          bash \"$cache\" restore a\n"))
        self.assertEqual(1, status)
        self.assertIn("lint-compiled-cache.sh restore but never save", errors)

    def test_cargo_home_action_modes_pair(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - uses: ./.github/actions/cargo-home-cache\n        with:\n          mode: restore\n"
            "      - uses: ./.github/actions/cargo-home-cache\n        with:\n          mode: save\n"))
        self.assertEqual((0, ""), (status, errors))

    def test_cargo_home_action_restore_alone_fails(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - uses: ./.github/actions/cargo-home-cache\n        with:\n          mode: restore\n"))
        self.assertEqual(1, status)
        self.assertIn("ghcr-cargo-home-cache.sh restore but never save", errors)

    def test_final_output_cache_pairs_restore_with_publish(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - run: bash package-final-output-cache.sh restore\n"
            "      - run: bash package-final-output-cache.sh publish\n"))
        self.assertEqual((0, ""), (status, errors))

    def test_snapshot_with_zig_cache_inside_the_checkout_fails_without_the_exclusion(self):
        job = ("    runs-on: ubuntu-24.04\n    steps:\n"
               "      - uses: mlugg/setup-zig@v2\n"
               "      - run: bash .github/scripts/release-compiled-cache.sh restore a\n"
               "      - run: bash .github/scripts/release-compiled-cache.sh save a\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual(1, status)
        self.assertIn("never adds .zig-cache to info/exclude", errors)

    def test_snapshot_with_zig_cache_passes_with_the_exclusion(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - uses: mlugg/setup-zig@v2\n"
            "      - run: printf '.zig-cache\\n' >> \"$(git rev-parse --git-path info/exclude)\"\n"
            "      - run: bash .github/scripts/release-compiled-cache.sh restore a\n"
            "      - run: bash .github/scripts/release-compiled-cache.sh save a\n"))
        self.assertEqual((0, ""), (status, errors))

    def test_zig_in_a_matrix_with_one_architecture_needs_a_matrix_cache_key(self):
        job = ("    runs-on: ${{ matrix.runner }}\n"
               "    strategy:\n      matrix:\n        include:\n"
               "          - runner: ubuntu-24.04\n            check: a\n"
               "          - runner: ubuntu-24.04\n            check: b\n"
               "    steps:\n      - uses: mlugg/setup-zig@v2\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual(1, status)
        self.assertIn("without a cache-key naming the matrix entry", errors)

    def test_zig_in_a_matrix_passes_with_a_matrix_cache_key(self):
        job = ("    runs-on: ${{ matrix.runner }}\n"
               "    strategy:\n      matrix:\n        include:\n"
               "          - runner: ubuntu-24.04\n            check: a\n"
               "          - runner: ubuntu-24.04\n            check: b\n"
               "    steps:\n      - uses: mlugg/setup-zig@v2\n        with:\n          cache-key: ${{ matrix.check }}\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual((0, ""), (status, errors))

    def test_zig_in_a_matrix_of_distinct_runners_needs_no_cache_key(self):
        job = ("    runs-on: ${{ matrix.runner }}\n"
               "    strategy:\n      matrix:\n        include:\n"
               "          - runner: ubuntu-24.04\n"
               "          - runner: ubuntu-24.04-arm\n"
               "    steps:\n      - uses: mlugg/setup-zig@v2\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual((0, ""), (status, errors))

    def test_zig_in_a_dynamic_matrix_needs_a_matrix_cache_key(self):
        job = ("    runs-on: ubuntu-24.04\n"
               "    strategy:\n      matrix: ${{ fromJSON(needs.plan.outputs.matrix) }}\n"
               "    steps:\n      - uses: mlugg/setup-zig@v2\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual(1, status)
        self.assertIn("without a cache-key naming the matrix entry", errors)

    def test_rust_cache_in_a_matrix_needs_save_if(self):
        job = ("    runs-on: ubuntu-24.04\n"
               "    strategy:\n      matrix:\n        include:\n          - bundle: a\n          - bundle: b\n"
               "    steps:\n      - uses: Swatinem/rust-cache@v2\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual(1, status)
        self.assertIn("rust-cache in a matrix without save-if", errors)

    def test_rust_cache_in_a_matrix_passes_with_save_if(self):
        job = ("    runs-on: ubuntu-24.04\n"
               "    strategy:\n      matrix:\n        include:\n          - bundle: a\n          - bundle: b\n"
               "    steps:\n      - uses: Swatinem/rust-cache@v2\n        with:\n          save-if: ${{ matrix.bundle == 'a' }}\n")
        status, errors = self.run_check(workflow(job))
        self.assertEqual((0, ""), (status, errors))

    def test_cache_path_inside_the_checkout_fails(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - uses: actions/cache@v4\n        with:\n          path: target\n          key: k\n"))
        self.assertEqual(1, status)
        self.assertIn("caches target, a path that may lie inside the checkout", errors)

    def test_cache_path_outside_the_checkout_passes(self):
        status, errors = self.run_check(workflow(
            "    runs-on: ubuntu-24.04\n    steps:\n"
            "      - uses: actions/cache@v4\n        with:\n"
            "          path: |\n            ~/.cache/x\n            ${{ runner.temp }}/y\n          key: k\n"))
        self.assertEqual((0, ""), (status, errors))

    def test_a_stale_restore_only_exemption_fails(self):
        status, errors = self.run_check(workflow("    runs-on: ubuntu-24.04\n    steps:\n      - run: true\n"),
                                        name="upstream-auto-release.yml")
        self.assertEqual(1, status)
        self.assertIn("RESTORE_ONLY lists upstream-auto-release.yml job voice-intel", errors)

    def test_unreadable_workflow_fails(self):
        status, errors = self.run_check("on: [unclosed\n")
        self.assertEqual(1, status)
        self.assertIn("fixture.yml cannot be read", errors)

    def test_usage_error_exits_two(self):
        result = subprocess.run([sys.executable, "-I", str(SCRIPT), "--bogus"], capture_output=True, text=True,
                                check=False)
        self.assertEqual(2, result.returncode)

    def test_this_repositorys_workflows_pass(self):
        result = subprocess.run([sys.executable, "-I", str(SCRIPT)], capture_output=True, text=True, check=False)
        self.assertEqual((0, ""), (result.returncode, result.stderr))


if __name__ == "__main__":
    unittest.main()
