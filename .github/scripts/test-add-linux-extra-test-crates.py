#!/usr/bin/env python3
"""Test add-linux-extra-test-crates.py.

Run with: python3 .github/scripts/test-add-linux-extra-test-crates.py
"""

import importlib.util
import tempfile
import tomllib
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "add-linux-extra-test-crates.py"
TEMPLATES = Path(__file__).resolve().parents[1] / "linux-extra-test-crates"
spec = importlib.util.spec_from_file_location("add_linux_extra_test_crates", SCRIPT)
adder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(adder)

MANIFEST = '[workspace]\nmembers = [\n    "core",\n    "exec-server",\n]\nresolver = "2"\n'


class AddCratesTest(unittest.TestCase):
    def workspace(self, manifest=MANIFEST):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(lambda: __import__("shutil").rmtree(directory))
        (directory / "Cargo.toml").write_text(manifest, encoding="utf-8")
        return directory

    def test_members_are_copied_and_listed(self):
        root = self.workspace()
        members = adder.add_crates(TEMPLATES, root)
        parsed = tomllib.loads((root / "Cargo.toml").read_text(encoding="utf-8"))
        self.assertEqual(sorted(parsed["workspace"]["members"]), sorted(["core", "exec-server", *members]))
        for member in members:
            self.assertTrue((root / member / "Cargo.toml").is_file())

    def test_the_committed_templates_parse_and_name_their_directories(self):
        for manifest in TEMPLATES.glob("*/Cargo.toml"):
            package = tomllib.loads(manifest.read_text(encoding="utf-8"))["package"]
            self.assertEqual(package["name"], manifest.parent.name)

    def test_a_manifest_without_members_changes_nothing(self):
        root = self.workspace("[workspace]\nresolver = \"2\"\n")
        with self.assertRaises(ValueError):
            adder.add_crates(TEMPLATES, root)
        self.assertFalse((root / adder.DESTINATION).exists())

    def test_a_second_run_is_rejected(self):
        root = self.workspace()
        adder.add_crates(TEMPLATES, root)
        with self.assertRaises(ValueError):
            adder.add_crates(TEMPLATES, root)


if __name__ == "__main__":
    unittest.main()
