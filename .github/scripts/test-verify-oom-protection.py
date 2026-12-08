#!/usr/bin/env python3
"""Exercise the memory-protection check on fixture workflows and on this repository's workflows."""

import importlib.util
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("verify-oom-protection.py")
SPEC = importlib.util.spec_from_file_location("verify_oom_protection", SCRIPT)
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)

GUARD = "      - uses: ./.github/actions/oom-guard\n"
SIZING = '      - run: bash "$RUNNER_TEMP/oom-guard/fit-build-resources.sh" apply test "$GITHUB_WORKSPACE"\n'


def job_text(name, steps, extra=""):
    """Return a workflow job named name with the given step lines, which start with `      - `."""
    return f"  {name}:\n    runs-on: ubuntu-24.04\n{extra}    steps:\n{steps}"


class VerifyOomProtectionTest(unittest.TestCase):
    """Check which jobs the check accepts and the failure it reports for each rejected one."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.repo = Path(self.directory.name)
        (self.repo / ".github" / "workflows").mkdir(parents=True)
        (self.repo / ".github" / "scripts").mkdir()
        heavy = dict(CHECK.HEAVY_JOBS)
        CHECK.HEAVY_JOBS.clear()
        self.addCleanup(lambda: (CHECK.HEAVY_JOBS.clear(), CHECK.HEAVY_JOBS.update(heavy)))

    def workflow(self, name, *jobs, header="on: push\n"):
        """Write a fixture workflow whose jobs are the given job texts."""
        text = f"name: {name}\n{header}jobs:\n" + "".join(jobs)
        (self.repo / ".github" / "workflows" / f"{name}.yml").write_text(text)

    def problems(self):
        """Return every job's problems as 'workflow job: problem' strings."""
        jobs = CHECK.verify(self.repo, self.repo / ".github" / "workflows")
        return [f"{Path(job.workflow).stem} {job.name}: {problem}" for job in jobs for problem in job.problems]

    def test_job_with_the_guard_passes(self):
        """A job that runs the guard and nothing heavy needs no sizing."""
        self.workflow("a", job_text("light", GUARD + "      - run: echo hello\n"))
        self.assertEqual(self.problems(), [])

    def test_job_without_the_guard_fails(self):
        """A job with no guard step is reported by name."""
        self.workflow("a", job_text("light", "      - run: echo hello\n"))
        self.assertEqual(self.problems(), ["a light: has no oom-guard step"])

    def test_guard_after_a_heavy_step_fails(self):
        """A guard that follows a compile leaves the compile unprotected."""
        CHECK.HEAVY_JOBS[("a.yml", "build")] = ""
        self.workflow("a", job_text("build", "      - run: cargo build\n" + GUARD))
        self.assertIn("a build: compiles or tests before the oom-guard step", self.problems())

    def test_checkout_before_the_guard_is_allowed(self):
        """The guard may follow the checkout that fetches it."""
        self.workflow("a", job_text("light", "      - uses: actions/checkout@abc\n" + GUARD))
        self.assertEqual(self.problems(), [])

    def test_unclassified_heavy_job_fails(self):
        """A job that compiles but is absent from HEAVY_JOBS must be classified."""
        self.workflow("a", job_text("build", GUARD + SIZING + "      - run: cargo nextest run\n"))
        self.assertEqual(self.problems(), ["a build: compiles or tests but is not classified in HEAVY_JOBS"])

    def test_version_print_is_not_heavy(self):
        """Printing a tool's version is not a compile."""
        self.workflow("a", job_text("light", GUARD + "      - run: cargo --version && cargo nextest --version\n"))
        self.assertEqual(self.problems(), [])

    def test_heavy_job_without_sizing_fails(self):
        """A classified job needs a sizing step."""
        CHECK.HEAVY_JOBS[("a.yml", "build")] = ""
        self.workflow("a", job_text("build", GUARD + '      - run: bash run-memory-limited.sh cargo build\n'))
        self.assertIn("a build: compiles or tests without a sizing step", self.problems())

    def test_heavy_job_outside_the_wrapper_fails(self):
        """A classified job with no reason must run under the wrapper."""
        CHECK.HEAVY_JOBS[("a.yml", "build")] = ""
        self.workflow("a", job_text("build", GUARD + SIZING + "      - run: cargo build\n"))
        self.assertIn("a build: compiles or tests outside run-memory-limited.sh and HEAVY_JOBS records no reason",
                      self.problems())

    def test_wrapped_and_sized_job_passes(self):
        """A job that sizes, then runs its compile under the wrapper, passes."""
        CHECK.HEAVY_JOBS[("a.yml", "build")] = ""
        self.workflow("a", job_text("build", GUARD + SIZING + '      - run: bash "$T/run-memory-limited.sh" cargo build\n'))
        self.assertEqual(self.problems(), [])

    def test_wrapper_inside_a_script_counts(self):
        """A step that runs a repository script whose own commands use the wrapper is wrapped."""
        CHECK.HEAVY_JOBS[("a.yml", "test")] = ""
        (self.repo / ".github" / "scripts" / "macos-nextest.sh").write_text(
            '#!/usr/bin/env bash\nbash "$dir/run-memory-limited.sh" cargo nextest run\n')
        self.workflow("a", job_text("test", GUARD + SIZING + "      - run: bash x/macos-nextest.sh run archive\n"))
        self.assertEqual(self.problems(), [])

    def test_wrapper_named_only_in_a_comment_does_not_count(self):
        """A script that mentions the wrapper only in a comment does not run its command under it."""
        CHECK.HEAVY_JOBS[("a.yml", "test")] = ""
        (self.repo / ".github" / "scripts" / "macos-nextest.sh").write_text(
            "#!/usr/bin/env bash\n# run-memory-limited.sh is not used here\ncargo nextest run\n")
        self.workflow("a", job_text("test", GUARD + SIZING + "      - run: bash x/macos-nextest.sh run archive\n"))
        self.assertEqual(len(self.problems()), 1)

    def test_recorded_reason_accepts_an_unwrapped_job(self):
        """A job whose reason is recorded may run outside the wrapper, and a stale reason fails."""
        CHECK.HEAVY_JOBS[("a.yml", "build")] = "an upstream action runs Cargo"
        self.workflow("a", job_text("build", GUARD + SIZING + "      - run: cargo build\n"))
        self.assertEqual(self.problems(), [])
        self.workflow("a", job_text("build", GUARD + SIZING + '      - run: bash run-memory-limited.sh cargo build\n'))
        self.assertEqual(self.problems(),
                         ["a build: runs under run-memory-limited.sh but HEAVY_JOBS records a reason it cannot"])

    def test_classified_job_that_is_missing_fails(self):
        """A HEAVY_JOBS entry for a job that no longer exists fails, so renames are not silent."""
        CHECK.HEAVY_JOBS[("a.yml", "gone")] = ""
        self.workflow("a", job_text("light", GUARD))
        self.assertEqual(self.problems(), ["a gone: is classified in HEAVY_JOBS but no such job exists"])

    def test_call_to_a_protected_local_workflow_passes(self):
        """A job that calls a local reusable workflow is protected when that workflow's jobs are."""
        self.workflow("callee", job_text("light", GUARD), header="on: workflow_call\n")
        self.workflow("caller", "  call:\n    uses: ./.github/workflows/callee.yml\n")
        self.assertEqual(self.problems(), [])

    def test_call_to_an_unprotected_local_workflow_fails(self):
        """A caller fails when its callee has an unprotected job, whichever workflow is read first."""
        self.workflow("callee", job_text("light", "      - run: echo\n"), header="on: workflow_call\n")
        self.workflow("aaa", "  call:\n    uses: ./.github/workflows/callee.yml\n")
        problems = self.problems()
        self.assertEqual(len(problems), 2, problems)
        self.assertIn("callee light: has no oom-guard step", problems)
        self.assertIn("aaa call: calls ./.github/workflows/callee.yml, whose jobs are not all protected", problems)

    def test_call_to_an_external_workflow_fails(self):
        """A workflow from another repository cannot be verified, so its caller fails."""
        self.workflow("a", "  call:\n    uses: other/repo/.github/workflows/x.yml@main\n")
        self.assertEqual(len(self.problems()), 1)

    def test_table_lists_each_job(self):
        """The table has a row per job, whatever its verdict."""
        self.workflow("a", job_text("light", GUARD), job_text("bad", "      - run: echo\n"))
        jobs = CHECK.verify(self.repo, self.repo / ".github" / "workflows")
        rows = CHECK.table(jobs).splitlines()[2:]
        self.assertEqual(len(rows), 2)
        self.assertIn("FAIL", rows[1])


class RepositoryWorkflowsTest(unittest.TestCase):
    """Check this repository's own workflows through the command-line entry point."""

    def test_every_job_is_protected(self):
        """The check exits 0 on the repository's workflows and reports how many jobs it verified."""
        result = subprocess.run([sys.executable, "-I", SCRIPT.as_posix()], capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        match = re.fullmatch(r"Verified (\d+) of (\d+) jobs in \d+ workflows\n", result.stdout)
        self.assertIsNotNone(match, result.stdout)
        self.assertEqual(match.group(1), match.group(2))
        self.assertGreater(int(match.group(2)), 0)

    def test_unknown_option_is_a_usage_error(self):
        """An unknown option exits 2."""
        result = subprocess.run([sys.executable, "-I", SCRIPT.as_posix(), "--bogus"], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)

    def test_failing_workflows_exit_1_with_an_error_line(self):
        """A workflows directory with an unprotected job exits 1 and names it in an ::error:: line."""
        with tempfile.TemporaryDirectory() as directory:
            workflows = Path(directory) / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "a.yml").write_text("on: push\njobs:\n  j:\n    runs-on: x\n    steps:\n      - run: echo\n")
            result = subprocess.run([sys.executable, "-I", SCRIPT.as_posix(), "--workflows", workflows.as_posix()],
                                    capture_output=True, text=True)
        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::a.yml job j has no oom-guard step", result.stderr)


if __name__ == "__main__":
    unittest.main()
