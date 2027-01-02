#!/usr/bin/env python3
"""Runs each selected downstream patch's tests with that patch's production change taken out of the patched source.

Usage: check-patch-removal.py [--control] <patches directory> <removal diffs directory> <results file> <patch numbers...> -- <command to run before the
tests> -- <test command>

The current directory is the upstream checkout whose newest commits are the patches listed in
<patches directory>/README.md, one commit per patch and in that order. A patch number is its position in that list.
The test command is given `-p <package>` for each package and one `-E <filter>` that selects the patch's tests.

With `--control`, each patch's selected tests first run with the whole queue applied, so that a test which cannot pass in
this environment, for example because a server that it needs is down, does not count as showing that the patch is needed.
A patch with a trigger already has that run.

Each patch appends one JSON line to the results file with its `verdict`:
- `passes-without-patch`: every selected test passed, so upstream may provide the change.
- `needed`: a selected test failed, and its output held the expected text when the removal diff states one.
- `failed-otherwise`: a selected test failed without the expected text, so something else may have failed.
- `failed-with-patch`: with `--control`, a selected test did not pass with the patch applied, so this run proves nothing.
  `control_verdict` holds that run's verdict.
- `failed-with-trigger`: a selected test did not pass with the trigger and the patch applied, so the trigger proves
  nothing. `trigger_verdict` holds that run's verdict.
- `build-failed`: the source without the patch did not compile.
- `no-test-matched`: the test command found none of the selected tests on this platform.
- `no-mapped-test`: the patch names no Rust test and adds or changes no Python test or test script.
- `conflict`: the patch's change cannot be taken out, even from the source as it was right after the patch.
- `error`: a command exited with a status that has none of the meanings above.
A file `<patch path without .patch>.diff` under <removal diffs directory> replaces the automatic choice, for a patch
whose automatically reduced source does not build or whose test the automatic revert takes out. Its first line is
`Tests: <package>[,<package>...] <test function>...`, and the rest is a diff against the patched source that leaves out what the
patch fixes. The script applies that diff and runs the named tests of those packages.
The lines after the first may be `Expect: <text>`, each a part of one output line that the failure without the patch
prints. A failure counts when the output holds any of them.
A file `<patch path without .patch>.trigger.diff` beside it forces the condition under which the patch matters, such as
a delay, for a failure that does not happen on every run. The script first applies the trigger alone and runs the
tests, which must pass, then applies the removal diff on top and runs them again. Such a line has `"trigger": true`.
A trigger requires a removal diff, and the script exits when it finds a trigger without one.
A patch that names no Rust test but adds or changes Python tests in `test_*.py` files has those tests run with
`python3 -m unittest`, always first with the whole queue applied. Without the patch, a run that only raises errors and
fails no assertion is `failed-otherwise`, since a test that calls code which the patch adds would raise one.
A test script, named `test-*.sh`, `test-*.ps1` or `test-*.py`, that such a patch adds or changes runs whole in the same
way, and any exit status but 0 without the patch is `needed`, so read the log for the reason before relying on it.
When a later patch changes the same lines, the later patches cannot stay: the script then takes the patch out of the
source as it was right after that patch and adds `"later_patches_left_out": true` to the line. A failed test there shows
that upstream and the earlier patches do not provide the change.
The checkout is restored to its newest commit after each patch, which discards every uncommitted change, so the script
exits before it changes anything when a tracked file other than a lock file has one.
"""

import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

FUNCTION = re.compile(r"^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?fn\s+([A-Za-z0-9_]+)")
TEST_ATTRIBUTE = re.compile(r"#\[(?:tokio::|test_log::)?test\b|#\[test_case")
TEST_MODULE = re.compile(r"#\[cfg\((?:test\b|all\(test\b)")
HUNK = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")
# cargo-nextest's exit statuses for a run that found no test, a failed test and a failed build.
NO_TESTS, TESTS_FAILED, BUILD_FAILED = 4, 100, 101


class Conflict(Exception):
    """A patch's change cannot be taken out of the newest commit without also changing a later patch's lines."""


def git(repo, *arguments):
    return subprocess.run(["git", "-C", str(repo), *arguments], check=True, capture_output=True).stdout


def blob(repo, revision, path):
    """The file's bytes at the revision, or None when the revision has no such file."""
    found = subprocess.run(["git", "-C", str(repo), "cat-file", "blob", f"{revision}:{path}"], capture_output=True)
    return found.stdout if found.returncode == 0 else None


def lines_of(content):
    return content.decode("utf-8", "surrogateescape").splitlines(keepends=True)


def is_test_file(path):
    return "/tests/" in f"/{path}" or path.endswith(("_tests.rs", "/tests.rs", ".snap")) or is_python_test(path) \
        or is_test_script(path)


def is_python_test(path):
    name = pathlib.PurePosixPath(path).name
    return name.startswith("test_") and name.endswith(".py")


# On Windows, starting a bare `bash` finds the Windows Subsystem for Linux launcher before Git's shell.
BASH = os.environ.get("CODEX_TOOLING_BASH") or shutil.which("bash") or "bash"
SCRIPT_RUNNERS = {".sh": [BASH], ".ps1": ["pwsh", "-NoProfile", "-File"], ".py": [sys.executable]}


def is_test_script(path):
    file = pathlib.PurePosixPath(path)
    return file.name.startswith("test-") and file.suffix in SCRIPT_RUNNERS


def block_end(lines, start):
    """The index after the closing line of the item whose declaration starts at `start`."""
    indent = len(lines[start]) - len(lines[start].lstrip())
    if lines[start].rstrip().endswith(";"):
        return start + 1
    for index in range(start + 1, len(lines)):
        if lines[index].startswith(" " * indent + "}") and len(lines[index]) - len(lines[index].lstrip()) == indent:
            return index + 1
    return len(lines)


def test_spans(lines):
    """The line ranges, counted from 1, of test modules and test functions, with each test function's name."""
    spans, attribute = [], None
    for index, line in enumerate(lines):
        if TEST_MODULE.search(line):
            item = index + 1
            while item < len(lines) and lines[item].lstrip().startswith(("#[", "//")):
                item += 1
            if item < len(lines):
                spans.append((index + 1, block_end(lines, item), None))
        if TEST_ATTRIBUTE.search(line):
            attribute = index if attribute is None else attribute
        function = FUNCTION.match(line)
        if function and attribute is not None:
            spans.append((attribute + 1, block_end(lines, index), function.group(1)))
            attribute = None
    return spans


def hunks(repo, commit, path):
    """The commit's hunks of the file as (old start, old count, new start, new count)."""
    diff = git(repo, "diff", "-U0", "--no-renames", f"{commit}~1", commit, "--", path).decode("utf-8", "replace")
    for line in diff.splitlines():
        found = HUNK.match(line)
        if found:
            old_start, old_count, new_start, new_count = found.groups()
            yield (int(old_start), int(old_count or 1), int(new_start), int(new_count or 1))


def changed_files(repo, commit):
    return git(repo, "diff", "--name-only", "--no-renames", f"{commit}~1", commit).decode().splitlines()


def is_test_only(repo, commit):
    """Indicates whether every change of the commit is in a test file or inside a test module or function."""
    for path in changed_files(repo, commit):
        if is_test_file(path):
            continue
        content = blob(repo, commit, path)
        if not path.endswith(".rs") or content is None:
            return False
        spans = test_spans(lines_of(content))
        for _, _, start, count in hunks(repo, commit, path):
            if not any(first <= start and start + max(count, 1) - 1 <= last for first, last, _ in spans):
                return False
    return True


def without_production_change(repo, commit, path):
    """The file as the patch's parent has it, plus the patch's changes inside test modules and test functions."""
    old, new = blob(repo, f"{commit}~1", path), blob(repo, commit, path)
    if old is None or new is None or not path.endswith(".rs"):
        return old
    before, after = lines_of(old), lines_of(new)
    spans = test_spans(after)
    result, taken = [], 0
    for old_start, old_count, new_start, new_count in hunks(repo, commit, path):
        # A hunk that only adds lines is numbered after the old line it follows.
        first_old = old_start if old_count == 0 else old_start - 1
        last_new = new_start + max(new_count, 1) - 1
        if any(first <= new_start and last_new <= last for first, last, _ in spans):
            result += before[taken:first_old]
            result += after[new_start - 1:new_start - 1 + new_count]
            taken = first_old + old_count
    result += before[taken:]
    return "".join(result).encode("utf-8", "surrogateescape")


def revert(repo, commit):
    """Takes the commit's production change out of the working tree, keeping the commit's tests and later commits.

    A commit that changes only tests is taken out entirely, which restores upstream's tests.
    Raises `Conflict`, and may leave some files changed, when a later commit changes the same lines.
    """
    repo = pathlib.Path(repo)
    test_only = is_test_only(repo, commit)
    for path in changed_files(repo, commit):
        # Cargo and Bazel rewrite their lock files to match the manifests.
        if pathlib.PurePosixPath(path).name in ("Cargo.lock", "MODULE.bazel.lock") \
                or (is_test_file(path) and not test_only):
            continue
        current = repo / path
        patched = blob(repo, commit, path)
        wanted = blob(repo, f"{commit}~1", path) if test_only else without_production_change(repo, commit, path)
        present = current.read_bytes() if current.exists() else None
        if present == patched:
            merged = wanted
        elif present is None or patched is None or wanted is None:
            raise Conflict(path)
        else:
            with tempfile.TemporaryDirectory() as directory:
                base, theirs = pathlib.Path(directory, "base"), pathlib.Path(directory, "theirs")
                base.write_bytes(patched)
                theirs.write_bytes(wanted)
                result = subprocess.run(["git", "merge-file", "-p", str(current), str(base), str(theirs)],
                                        capture_output=True)
            if result.returncode != 0:
                raise Conflict(path)
            merged = result.stdout
        if merged is None:
            current.unlink()
        else:
            current.parent.mkdir(parents=True, exist_ok=True)
            current.write_bytes(merged)


def package(repo, commit, path):
    """The name of the Cargo package that holds the file, or None outside a package."""
    for directory in pathlib.PurePosixPath(path).parents:
        manifest = blob(repo, commit, str(directory / "Cargo.toml"))
        if manifest is None:
            continue
        found = re.search(r'^\[package\].*?^name\s*=\s*"([^"]+)"', manifest.decode(), re.M | re.S)
        if found:
            return found.group(1)
    return None


def patch_tests(repo, commit):
    """The (package, test function) pairs of the test functions that the commit adds or changes."""
    tests = set()
    for path in changed_files(repo, commit):
        content = blob(repo, commit, path)
        if not path.endswith(".rs") or content is None:
            continue
        changed = set()
        for _, _, start, count in hunks(repo, commit, path):
            changed.update(range(start, start + max(count, 1)))
        for first, last, name in test_spans(lines_of(content)):
            if name and changed.intersection(range(first, last + 1)):
                tests.add((package(repo, commit, path), name))
    return sorted(tests, key=str)


def python_tests(repo, commit):
    """The names of the Python test functions that the commit adds or changes, by test file."""
    tests = {}
    for path in changed_files(repo, commit):
        content = blob(repo, commit, path)
        if not is_python_test(path) or content is None:
            continue
        lines = lines_of(content)
        changed = set()
        for _, _, start, count in hunks(repo, commit, path):
            changed.update(range(start, start + count))
        name = None
        for number, line in enumerate(lines, 1):
            if line.strip() and len(line) - len(line.lstrip()) <= 4 and not line.lstrip().startswith(("#", "@", ")")):
                found = re.match(r"\s*(?:async )?def (test_\w+)", line)
                name = found.group(1) if found else None
            if name and number in changed:
                tests.setdefault(path, set()).add(name)
    return {path: sorted(names) for path, names in sorted(tests.items())}


def run_script_tests(repo, tests, scripts):
    """Runs the named tests of each Python test file and each whole test script, and returns the verdict."""
    verdicts = []
    for path in scripts:
        command = [*SCRIPT_RUNNERS[pathlib.PurePosixPath(path).suffix], str(pathlib.Path(repo, path))]
        print(f"Running {path}", flush=True)
        environment = {"TMPDIR": tempfile.gettempdir(), **os.environ, "CODEX_REPO_ROOT": str(repo)}
        status = subprocess.run(command, cwd=repo, env=environment).returncode
        verdicts.append("passes-without-patch" if status == 0 else "needed")
    for path, names in tests.items():
        file = pathlib.Path(repo, path)
        selection = [argument for name in names for argument in ("-k", name)]
        result = subprocess.run([sys.executable, "-m", "unittest", file.stem, *selection], cwd=file.parent,
                                env={**os.environ, "CODEX_REPO_ROOT": str(repo), "PYTHONDONTWRITEBYTECODE": "1"},
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        print(result.stdout, flush=True)
        if result.returncode == 0:
            verdicts.append("passes-without-patch")
        elif result.returncode == 5 or "\nRan 0 tests" in result.stdout:
            verdicts.append("no-test-matched")
        elif result.returncode == 1:
            failed = re.search(r"^FAILED \(.*failures=", result.stdout, re.M)
            verdicts.append("needed" if failed else "failed-otherwise")
        else:
            verdicts.append("error")
    for verdict in ("needed", "error", "failed-otherwise", "no-test-matched"):
        if verdict in verdicts:
            return verdict
    return "passes-without-patch"


def readme_tests(patches, patch):
    """The test names that the patch's README paragraphs quote, for a patch that changes no test itself."""
    directory, name = patch.rsplit("/", 1)
    readme = patches / directory / "README.md"
    if not readme.is_file():
        return []
    paragraphs = re.split(r"\n\s*\n|\n(?=- )", readme.read_text())
    return sorted({found for paragraph in paragraphs if name in paragraph
                   for found in re.findall(r"`(?:[a-z0-9_]+::)*([a-z0-9]+(?:_[a-z0-9]+){2,})`", paragraph)})


def apply_diff(repo, diff):
    """Applies the diff file to the working tree and returns whether it applied."""
    return subprocess.run(["git", "-C", str(repo), "apply", str(diff)]).returncode == 0


def check_with_diff(repo, removal_diff, trigger, prepare, test, control):
    """Returns the verdict of a patch that has a removal diff, the named tests and the result line's other fields."""
    lines = removal_diff.read_text().splitlines()
    tag, package_list, *names = lines[0].split()
    packages = package_list.split(",")
    if tag != "Tests:" or not names:
        sys.exit(f"{removal_diff} does not start with `Tests: <package> <test function>...`.")
    expected = []
    for line in lines[1:]:
        if not line.startswith("Expect: "):
            break
        expected.append(line.removeprefix("Expect: "))

    fields = {}
    if trigger.is_file():
        if not apply_diff(repo, trigger):
            return "conflict", names, fields
        fields["trigger"] = True
        verdict = run_tests(packages, names, prepare, test)
        if verdict != "passes-without-patch":
            return "failed-with-trigger", names, {**fields, "trigger_verdict": verdict}
    elif control:
        verdict = run_tests(packages, names, prepare, test)
        if verdict != "passes-without-patch":
            return "failed-with-patch", names, {"control_verdict": verdict}

    if not apply_diff(repo, removal_diff):
        return "conflict", names, fields
    return run_tests(packages, names, prepare, test, expected), names, fields


def check(repo, patches, diffs, patch, commit, prepare, test, control):
    """Returns the patch's verdict, the tests that were selected and the result line's other fields."""
    stem = patch.removesuffix(".patch")
    removal_diff, trigger = diffs / (stem + ".diff"), diffs / (stem + ".trigger.diff")
    if removal_diff.is_file():
        return check_with_diff(repo, removal_diff, trigger, prepare, test, control)
    if trigger.is_file():
        sys.exit(f"{trigger} has no removal diff {removal_diff}.")
    tests = patch_tests(repo, commit)
    python = {} if tests else python_tests(repo, commit)
    scripts = [] if tests else [path for path in changed_files(repo, commit)
                                if is_test_script(path) and blob(repo, commit, path) is not None]
    packages = sorted({found for found, _ in tests if found})
    names = sorted({name for _, name in tests})
    if not names:
        names = readme_tests(patches, patch)
        packages = sorted({found for found in (package(repo, commit, path) for path in changed_files(repo, commit))
                           if found})
    if python or scripts:
        names = sorted({name for found in python.values() for name in found}) + scripts
    elif not names or not packages:
        return "no-mapped-test", names, {}
    if python or scripts:
        run = lambda: run_script_tests(repo, python, scripts)
    else:
        run = lambda: run_tests(packages, names, prepare, test)
    if control or python or scripts:
        verdict = run()
        if verdict != "passes-without-patch":
            return "failed-with-patch", names, {"control_verdict": verdict}
    fields = {}
    try:
        revert(repo, commit)
    except Conflict:
        # The failed attempt may have changed or created files, which must not reach the older source.
        git(repo, "clean", "-q", "-f", "--", *changed_files(repo, commit))
        git(repo, "reset", "-q", "--hard", commit)
        fields["later_patches_left_out"] = True
        try:
            revert(repo, commit)
        except Conflict:
            return "conflict", names, fields
    return run(), names, fields


def run_and_search(command, texts):
    """Runs the command, passing its output through, and returns its exit status and whether a line held any text."""
    wanted, found = [text.encode() for text in texts], False
    sys.stdout.flush()
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as process:
        for line in process.stdout:
            found = found or any(text in line for text in wanted)
            sys.stdout.buffer.write(line)
            sys.stdout.buffer.flush()
    return process.returncode, found


def run_tests(packages, names, prepare, test, expected=()):
    """Builds with `prepare`, runs the named tests of the packages and returns the verdict.

    A test failure whose output holds none of the `expected` texts, when any are given, is `failed-otherwise`.
    """
    if subprocess.run(prepare).returncode != 0:
        return "build-failed"
    selection = [argument for found in packages for argument in ("-p", found)]
    expression = f"test(/(^|::)({'|'.join(names)})(::|$)/)"
    command = [*test, *selection, "-E", expression]
    if not expected:
        status = subprocess.run(command).returncode
    else:
        status, found = run_and_search(command, expected)
        if status == TESTS_FAILED and not found:
            return "failed-otherwise"
    verdicts = {0: "passes-without-patch", NO_TESTS: "no-test-matched", TESTS_FAILED: "needed",
                BUILD_FAILED: "build-failed"}
    return verdicts.get(status, "error")


def main(arguments):
    control = arguments[:1] == ["--control"]
    arguments = arguments[1:] if control else arguments
    patches, diffs, results = (pathlib.Path(argument).resolve() for argument in arguments[:3])
    first = arguments.index("--")
    second = arguments.index("--", first + 1)
    numbers = [int(number) for number in arguments[3:first]]
    prepare, test = arguments[first + 1:second], arguments[second + 1:]
    repo = pathlib.Path(git(".", "rev-parse", "--show-toplevel").decode().strip())
    if git(repo, "status", "--porcelain", "--untracked-files=no", "--", ".", ":(exclude,glob)**/*.lock"):
        sys.exit(f"{repo} has uncommitted changes, which this script would discard.")
    queue = re.findall(r"^\d+\. \[[^\]]+\]\(([^)]+)\)", (patches / "README.md").read_text(), re.M)
    commits = git(repo, "rev-list", "--first-parent", "--reverse", f"--max-count={len(queue)}", "HEAD").decode().split()
    if len(commits) != len(queue):
        sys.exit(f"The checkout has {len(commits)} commits, fewer than the queue's {len(queue)} patches.")
    head = git(repo, "rev-parse", "HEAD").decode().strip()
    for number in numbers:
        patch = queue[number - 1]
        print(f"::group::patch {number} {patch}", flush=True)
        verdict, names, fields = check(repo, patches, diffs, patch, commits[number - 1], prepare, test, control)
        # The reset leaves the files that the revert created again after a patch had deleted them.
        git(repo, "clean", "-q", "-f", "--", *changed_files(repo, commits[number - 1]))
        # Without the refresh, the reset also rewrites each unchanged file whose modification time the build cache
        # restore changed, and Cargo then rebuilds every crate.
        git(repo, "update-index", "-q", "--refresh")
        git(repo, "reset", "-q", "--hard", head)
        print("::endgroup::", flush=True)
        result = {"number": number, "patch": patch, "verdict": verdict, "tests": names, **fields}
        line = json.dumps(result)
        print(f"REMOVAL {line}", flush=True)
        with results.open("a") as stream:
            stream.write(line + "\n")


if __name__ == "__main__":
    main(sys.argv[1:])
