#!/usr/bin/env python3
"""Tests check-patch-removal.py against a small Git repository that stands for upstream plus the patch queue."""

import importlib.util
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

_SPEC = importlib.util.spec_from_file_location(
    "check_patch_removal", pathlib.Path(__file__).with_name("check-patch-removal.py"))
removal = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(removal)

LIBRARY = """pub fn answer() -> u32 {
    1
}

pub fn other() -> u32 {
    10
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_other() {
        assert_eq!(other(), 10);
    }
}
"""

# Leaves out the change that `check_with_diffs` commits.
REMOVE_ANSWER = (
    "Tests: crate-under-test keeps_other\n\n"
    "diff --git a/crate/src/lib.rs b/crate/src/lib.rs\n"
    "--- a/crate/src/lib.rs\n+++ b/crate/src/lib.rs\n"
    "@@ -1,3 +1,3 @@\n pub fn answer() -> u32 {\n-    2\n+    1\n }\n")
# Stands for a forced delay.
SLOW_OTHER = (
    "diff --git a/crate/src/lib.rs b/crate/src/lib.rs\n"
    "--- a/crate/src/lib.rs\n+++ b/crate/src/lib.rs\n"
    "@@ -5,3 +5,3 @@\n pub fn other() -> u32 {\n-    10\n+    12\n }\n")


class PatchRemovalTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.repo = pathlib.Path(directory.name)
        self.git("init", "-q")
        self.commit({"crate/Cargo.toml": '[package]\nname = "crate-under-test"\n', "crate/src/lib.rs": LIBRARY})

    def git(self, *arguments):
        return subprocess.run(
            ["git", "-C", str(self.repo), "-c", "user.name=t", "-c", "user.email=t@example.com", *arguments],
            check=True, capture_output=True, text=True).stdout

    def commit(self, files):
        for name, text in files.items():
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        self.git("add", "--", *files)
        self.git("commit", "-q", "-m", "change")
        return self.git("rev-parse", "HEAD").strip()

    def read(self, name):
        return (self.repo / name).read_text()

    def test_reverting_keeps_the_patch_tests_and_later_patches(self):
        fixed = LIBRARY.replace("    1\n", "    2\n").replace(
            "    #[test]\n    fn keeps_other",
            "    #[test]\n    fn answers_two() {\n        assert_eq!(answer(), 2);\n    }\n\n"
            "    #[test]\n    fn keeps_other")
        first = self.commit({"crate/src/lib.rs": fixed})
        self.commit({"crate/src/lib.rs": fixed.replace("    10\n", "    11\n")})

        removal.revert(self.repo, first)

        library = self.read("crate/src/lib.rs")
        self.assertIn("    1\n", library)
        self.assertIn("fn answers_two", library)
        self.assertIn("    11\n", library)
        self.assertEqual([("crate-under-test", "answers_two")], removal.patch_tests(self.repo, first))

    def test_reverting_a_test_only_patch_restores_the_upstream_test(self):
        patch = self.commit({"crate/src/lib.rs": LIBRARY.replace("assert_eq!(other(), 10);", "assert!(other() > 9);")})

        removal.revert(self.repo, patch)

        self.assertEqual(LIBRARY, self.read("crate/src/lib.rs"))
        self.assertEqual([("crate-under-test", "keeps_other")], removal.patch_tests(self.repo, patch))

    def test_reverting_removes_an_added_production_file_and_keeps_an_added_test_file(self):
        patch = self.commit({"crate/src/helper.rs": "pub fn helper() {}\n",
                             "crate/tests/helper.rs": "#[test]\nfn helps() {}\n"})

        removal.revert(self.repo, patch)

        self.assertFalse((self.repo / "crate/src/helper.rs").exists())
        self.assertTrue((self.repo / "crate/tests/helper.rs").exists())

    def test_reverting_a_change_that_a_later_patch_rewrote_is_a_conflict(self):
        first = self.commit({"crate/src/lib.rs": LIBRARY.replace("    1\n", "    2\n")})
        self.commit({"crate/src/lib.rs": LIBRARY.replace("    1\n", "    3\n")})

        with self.assertRaises(removal.Conflict):
            removal.revert(self.repo, first)

    def test_reverting_leaves_the_lock_file_for_cargo_to_resolve(self):
        self.commit({"Cargo.lock": "old\n"})
        patch = self.commit({"Cargo.lock": "new\n"})

        removal.revert(self.repo, patch)

        self.assertEqual("new\n", self.read("Cargo.lock"))

    def test_a_patch_without_a_test_change_takes_the_tests_its_readme_paragraph_names(self):
        with tempfile.TemporaryDirectory() as patches:
            group = pathlib.Path(patches, "group")
            group.mkdir()
            (group / "README.md").write_text("- `a.patch`: fixes `answer_is_two`.\n- `b.patch`: `other_is_ten`.\n")

            self.assertEqual(["answer_is_two"], removal.readme_tests(pathlib.Path(patches), "group/a.patch"))

    def test_a_conflicting_patch_is_checked_without_the_later_patches(self):
        fixed = LIBRARY.replace("    1\n", "    2\n").replace("assert_eq!(other(), 10);", "assert_eq!(other(), 10); ")
        self.commit({"crate/src/lib.rs": fixed})
        self.commit({"crate/src/lib.rs": fixed.replace("    2\n", "    3\n")})
        head = self.git("rev-parse", "HEAD")
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        patches = pathlib.Path(directory.name)
        (patches / "README.md").write_text("1. [a](group/a.patch)\n2. [b](group/b.patch)\n")
        results = patches / "results.jsonl"
        arguments = [str(patches), str(patches / "diffs"), str(results), "1", "--", "true", "--",
                     "sh", "-c", "grep -qx '    1' crate/src/lib.rs"]

        previous = os.getcwd()
        os.chdir(self.repo)
        try:
            removal.main(arguments)
        finally:
            os.chdir(previous)

        self.assertEqual(
            {"number": 1, "patch": "group/a.patch", "verdict": "passes-without-patch", "tests": ["keeps_other"],
             "later_patches_left_out": True},
            json.loads(results.read_text()))
        self.assertEqual(head, self.git("rev-parse", "HEAD"))
        self.assertEqual("", self.git("status", "--porcelain"))

    def test_each_patch_gets_a_verdict_and_the_checkout_is_restored(self):
        (self.repo / "crate" / "src" / "old.rs").write_text("pub fn old() {}\n")
        self.git("add", "crate/src/old.rs")
        self.git("commit", "-q", "-m", "upstream")
        self.git("rm", "-q", "crate/src/old.rs")
        fixed = LIBRARY.replace("    1\n", "    2\n").replace("assert_eq!(other(), 10);", "assert_eq!(other(), 10); ")
        self.commit({"crate/src/lib.rs": fixed})
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        patches = pathlib.Path(directory.name)
        (patches / "README.md").write_text("1. [a](group/a.patch)\n")
        results = patches / "results.jsonl"
        # A restored build cache gives source files an old modification time, which Git's index does not record.
        untouched = self.repo / "crate" / "Cargo.toml"
        os.utime(untouched, (0, 0))
        arguments = [str(patches), str(patches / "diffs"), str(results), "1", "--", "true", "--", "sh", "-c", "test -e crate/src/old.rs"]

        previous = os.getcwd()
        os.chdir(self.repo)
        try:
            removal.main(arguments)
        finally:
            os.chdir(previous)

        self.assertEqual(
            {"number": 1, "patch": "group/a.patch", "verdict": "passes-without-patch", "tests": ["keeps_other"]},
            json.loads(results.read_text()))
        # Cargo rebuilds a crate whose file is newer than its outputs, so a file that no patch check changed keeps its time.
        self.assertEqual(0, untouched.stat().st_mtime)
        self.assertEqual("", self.git("status", "--porcelain"))

    def test_a_diff_kept_for_the_patch_says_what_to_leave_out_and_which_tests_to_run(self):
        self.commit({"crate/src/lib.rs": LIBRARY.replace("    1\n", "    2\n").replace("    10\n", "    12\n")})
        with tempfile.TemporaryDirectory() as directory:
            patches = pathlib.Path(directory)
            diffs = patches / "diffs"
            (diffs / "group").mkdir(parents=True)
            (patches / "README.md").write_text("1. [a](group/a.patch)\n")
            # Leaves out only one of the patch's two changes.
            (diffs / "group" / "a.diff").write_text(
                "Tests: crate-under-test keeps_other named_by_hand\n\n"
                "diff --git a/crate/src/lib.rs b/crate/src/lib.rs\n"
                "--- a/crate/src/lib.rs\n+++ b/crate/src/lib.rs\n"
                "@@ -1,3 +1,3 @@\n pub fn answer() -> u32 {\n-    2\n+    1\n }\n")
            results = patches / "results.jsonl"
            check = 'test "$*" = "-p crate-under-test -E test(/(^|::)(keeps_other|named_by_hand)(::|$)/)" && ' \
                "grep -qx '    1' crate/src/lib.rs && grep -qx '    12' crate/src/lib.rs"
            previous = os.getcwd()
            os.chdir(self.repo)
            try:
                removal.main([str(patches), str(diffs), str(results), "1", "--", "true", "--", "sh", "-c", check, "test"])
            finally:
                os.chdir(previous)

            self.assertEqual(
                {"number": 1, "patch": "group/a.patch", "verdict": "passes-without-patch",
                 "tests": ["keeps_other", "named_by_hand"]},
                json.loads(results.read_text()))
        self.assertIn("    2\n", self.read("crate/src/lib.rs"))

    def check_with_diffs(self, diffs_of_patch, command, options=(), patched=LIBRARY.replace("    1\n", "    2\n")):
        """Runs the check of one patch that turns the library into `patched`, with `command` standing for the tests.

        By default the patch changes `answer` from 1 to 2.
        """
        self.commit({"crate/src/lib.rs": patched})
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        patches = pathlib.Path(directory.name)
        (patches / "diffs" / "group").mkdir(parents=True)
        (patches / "README.md").write_text("1. [a](group/a.patch)\n")
        for name, text in diffs_of_patch.items():
            (patches / "diffs" / "group" / name).write_text(text)
        results = patches / "results.jsonl"

        previous = os.getcwd()
        os.chdir(self.repo)
        try:
            removal.main([*options, str(patches), str(patches / "diffs"), str(results), "1", "--", "true", "--",
                          "sh", "-c", command, "test"])
        finally:
            os.chdir(previous)

        self.assertEqual("", self.git("status", "--porcelain"))
        return json.loads(results.read_text())

    def test_a_trigger_passes_with_the_patch_before_the_patch_is_left_out(self):
        # The command fails only when the trigger is in place and the patch's change is not.
        result = self.check_with_diffs(
            {"a.diff": REMOVE_ANSWER, "a.trigger.diff": SLOW_OTHER},
            "! { grep -qx '    1' crate/src/lib.rs && grep -qx '    12' crate/src/lib.rs; } || exit 100")

        self.assertEqual(("needed", True), (result["verdict"], result["trigger"]))

    def test_a_trigger_that_fails_with_the_patch_applied_proves_nothing(self):
        result = self.check_with_diffs({"a.diff": REMOVE_ANSWER, "a.trigger.diff": SLOW_OTHER},
                                       "! grep -qx '    12' crate/src/lib.rs || exit 100")

        self.assertEqual(("failed-with-trigger", "needed"), (result["verdict"], result["trigger_verdict"]))

    def test_a_failure_without_the_expected_text_is_not_counted_as_needed(self):
        expecting = REMOVE_ANSWER.replace("\n\n", "\nExpect: answer was 1\n\n", 1)

        result = self.check_with_diffs({"a.diff": expecting}, "echo another reason; exit 100")

        self.assertEqual("failed-otherwise", result["verdict"])

    def test_a_failure_with_the_expected_text_counts_as_needed(self):
        expecting = REMOVE_ANSWER.replace("\n\n", "\nExpect: answer was 1\n\n", 1)

        result = self.check_with_diffs({"a.diff": expecting}, "echo 'panicked: answer was 1' >&2; exit 100")

        self.assertEqual("needed", result["verdict"])

    def test_a_diff_may_name_several_packages_and_several_expected_texts(self):
        expecting = REMOVE_ANSWER.replace("crate-under-test", "first,second").replace(
            "\n\n", "\nExpect: answer was 1\nExpect: deadline passed\n\n", 1)

        result = self.check_with_diffs(
            {"a.diff": expecting}, 'case "$*" in "-p first -p second "*) echo deadline passed; exit 100;; esac; exit 2')

        self.assertEqual("needed", result["verdict"])

    def test_the_control_run_reports_tests_that_fail_with_the_patch_applied(self):
        test_only = LIBRARY.replace("assert_eq!(other(), 10);", "assert!(other() > 9);")
        for diffs, patched in (({}, test_only), ({"a.diff": REMOVE_ANSWER}, LIBRARY.replace("    1\n", "    2\n"))):
            with self.subTest(diffs=diffs):
                self.setUp()

                result = self.check_with_diffs(diffs, "exit 100", ["--control"], patched)

                self.assertEqual(("failed-with-patch", "needed"), (result["verdict"], result["control_verdict"]))

    def test_the_control_run_is_followed_by_the_run_without_the_patch(self):
        # The command fails only when the patch's change is gone.
        result = self.check_with_diffs({"a.diff": REMOVE_ANSWER}, "! grep -qx '    1' crate/src/lib.rs || exit 100",
                                       ["--control"])

        self.assertEqual("needed", result["verdict"])

    def python_patch(self, check):
        """Commits a Python fix of `value` with a test whose body is `check`, and returns the commit."""
        self.commit({"tool/module.py": "def value():\n    return 1\n"})
        return self.commit({
            "tool/module.py": "def value():\n    return 2\n",
            "tool/test_module.py": "import unittest\n\nimport module\n\n\nclass ModuleTest(unittest.TestCase):\n"
                                   f"    def test_value(self):\n        {check}\n"})

    def python_verdict(self, commit):
        tests = removal.python_tests(self.repo, commit)
        self.assertEqual(tests, {"tool/test_module.py": ["test_value"]})
        self.assertEqual(removal.run_script_tests(self.repo, tests, []), "passes-without-patch")
        removal.revert(self.repo, commit)
        return removal.run_script_tests(self.repo, tests, [])

    def test_a_python_test_that_fails_an_assertion_shows_the_patch_is_needed(self):
        self.assertEqual(self.python_verdict(self.python_patch("self.assertEqual(module.value(), 2)")), "needed")

    def test_a_python_test_that_only_raises_without_the_patch_proves_nothing(self):
        commit = self.python_patch("self.assertEqual(2 // (module.value() - 1), 2)")
        self.assertEqual(self.python_verdict(commit), "failed-otherwise")

    def test_a_test_script_that_fails_without_the_patch_shows_it_is_needed(self):
        self.commit({"value": "1\n"})
        commit = self.commit({"value": "2\n", "test-value.sh": "grep -qx 2 value\n"})
        self.assertEqual(removal.run_script_tests(self.repo, {}, ["test-value.sh"]), "passes-without-patch")
        removal.revert(self.repo, commit)
        self.assertEqual(removal.run_script_tests(self.repo, {}, ["test-value.sh"]), "needed")

    def test_a_checkout_with_uncommitted_changes_is_left_alone(self):
        self.commit({"crate/src/lib.rs": LIBRARY.replace("    1\n", "    2\n")})
        (self.repo / "notes.md").write_text("committed\n")
        self.commit({"notes.md": "committed\n"})
        (self.repo / "notes.md").write_text("not committed\n")
        with tempfile.TemporaryDirectory() as patches:
            pathlib.Path(patches, "README.md").write_text("1. [first](a/first.patch)\n2. [second](a/second.patch)\n")
            script = pathlib.Path(__file__).with_name("check-patch-removal.py").resolve()
            run = subprocess.run(
                [sys.executable, str(script), patches, patches, str(pathlib.Path(patches, "results")), "1",
                 "--", sys.executable, "-c", "", "--", sys.executable, "-c", ""],
                cwd=self.repo, capture_output=True, text=True)

        self.assertNotEqual(0, run.returncode)
        self.assertIn("uncommitted changes", run.stderr)
        self.assertEqual("not committed\n", self.read("notes.md"))


if __name__ == "__main__":
    unittest.main()
