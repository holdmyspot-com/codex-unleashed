#!/usr/bin/env python3
"""Add the Linux extra-test crates to an upstream codex-rs workspace.

Usage: add-linux-extra-test-crates.py TEMPLATE_DIRECTORY CODEX_RS_DIRECTORY

Upstream defines some Linux tests only as Bazel targets: the exec-server compatibility tests, the Wine support
tests, and the Windows exec-server smoke test. Their sources are outside the Cargo workspace. Each directory under
TEMPLATE_DIRECTORY holds a Cargo.toml whose targets point at those upstream sources by relative path. The script
copies the directories into CODEX_RS_DIRECTORY/ci-extra-tests and appends each one to the `members` list of
CODEX_RS_DIRECTORY/Cargo.toml, so Cargo and nextest can build and run them.

Exits with an error, and changes nothing, when the workspace manifest has no `members` list, when a member is
already listed, or when TEMPLATE_DIRECTORY holds no crate.
"""

import re
import shutil
import sys
from pathlib import Path

DESTINATION = "ci-extra-tests"
MEMBERS_START = re.compile(r"^members\s*=\s*\[\s*$", re.MULTILINE)


def add_crates(template_directory: Path, codex_rs: Path) -> list[str]:
    """Copies the template crates into the workspace and lists them as members; returns the member paths."""
    crates = sorted(path for path in template_directory.iterdir() if (path / "Cargo.toml").is_file())
    if not crates:
        raise ValueError(f"no crate with a Cargo.toml under {template_directory}")
    manifest_path = codex_rs / "Cargo.toml"
    manifest = manifest_path.read_text(encoding="utf-8")
    start = MEMBERS_START.search(manifest)
    if start is None:
        raise ValueError(f"{manifest_path} has no multi-line `members = [` list")
    members = [f"{DESTINATION}/{crate.name}" for crate in crates]
    for member in members:
        if f'"{member}"' in manifest:
            raise ValueError(f"{manifest_path} already lists {member}")
    if (codex_rs / DESTINATION).exists():
        raise ValueError(f"{codex_rs / DESTINATION} already exists")
    shutil.copytree(template_directory, codex_rs / DESTINATION, ignore=shutil.ignore_patterns("README*"))
    entries = "".join(f'    "{member}",\n' for member in members)
    manifest = manifest[:start.end() + 1] + entries + manifest[start.end() + 1:]
    manifest_path.write_text(manifest, encoding="utf-8")
    return members


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        members = add_crates(Path(argv[1]), Path(argv[2]))
    except ValueError as error:
        print(error, file=sys.stderr)
        return 1
    print("\n".join(members))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
