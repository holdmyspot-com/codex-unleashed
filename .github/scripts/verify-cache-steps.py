#!/usr/bin/env python3
"""Fail when a workflow job in .github/workflows uses a cache in a way that loses its saves or its hits.

Rules, each checked per job:
  pairs      A job that restores a cache must also save it (the pairs are PAIRS below), unless RESTORE_ONLY records why
             it only reads.
  zig        A job that runs setup-zig on Linux and takes a source-input snapshot (release-compiled-cache.sh or
             --record-source-inputs) must add .zig-cache to .git/info/exclude: setup-zig keeps its cache inside the
             checkout, and an untracked file there makes the snapshot comparison refuse to save.
  zig-key    setup-zig saves under its job id, the Zig version, its cache-key input and the run, so matrix jobs of one run
             that share an architecture collide unless cache-key names the matrix entry. A job whose matrix is not a
             literal list, or whose literal list has two entries on one runner, must set cache-key from the matrix.
  rust-cache A Swatinem/rust-cache step in a matrix job must set save-if, so that one job of the matrix owns the save.
  path       The path of an actions/cache step must lie outside the checkout (an absolute path, ~, or under runner.temp).

usage: verify-cache-steps.py [--workflows DIR]
  --workflows DIR  the directory of workflow files; defaults to .github/workflows of this script's repository
Exit status: 0 when every job passes; 1 when a job breaks a rule, an exemption is stale (checked only for workflow files present) or a workflow cannot be read;
2 for a usage error. Failures are printed to stderr as `::error::` lines.
"""

from pathlib import Path
import re
import sys

import yaml

# Cache operations a job restores and the operation that saves them.
PAIRS = {
    "release-compiled-cache.sh": ("restore", "save"),
    "lint-compiled-cache.sh": ("restore", "save"),
    "ghcr-cargo-home-cache.sh": ("restore", "save"),
    "package-final-output-cache.sh": ("restore", "publish"),
    "macos-sealed-voice-cache.sh": ("restore", "save"),
    "ghcr-voice-runtime-cache.sh": ("restore", "save"),
    "ghcr-package-archives-cache.sh": ("restore", "save"),
}
SCRIPT_CALL = re.compile(r"(" + "|".join(re.escape(name) for name in PAIRS) + r")[\"']?\s+(restore|save|publish)\b")
# lint-compiled-cache.sh is often held in a variable and called as: bash "$cache" save
VARIABLE_CALL = re.compile(r"[\"']\$cache[\"']\s+(restore|save)\b")
SNAPSHOT = re.compile(r"release-compiled-cache\.sh|--record-source-inputs")
ZIG_EXCLUDE = re.compile(r"info/exclude")

# Jobs that restore a cache and never save it, keyed by (workflow file, job): the reason they only read.
RESTORE_ONLY = {
    ("upstream-auto-release.yml", "voice-intel"):
        "It reads the sealed voice bundle that the Intel package job built and saved in the same run",
}


def steps_of(job):
    """Returns the job's steps, or an empty list for a job that calls a reusable workflow."""
    return job.get("steps") or []


def step_text(step):
    """Returns the text a step runs or configures, for pattern matching."""
    return "\n".join(str(part) for part in (step.get("run"), step.get("uses"), step.get("with")) if part)


def operations(job):
    """Returns the set of (cache, operation) pairs the job's steps perform."""
    found = set()
    for step in steps_of(job):
        text = step_text(step)
        for match in SCRIPT_CALL.finditer(text):
            found.add((match.group(1), match.group(2)))
        if "lint-compiled-cache.sh" in text:
            for match in VARIABLE_CALL.finditer(text):
                found.add(("lint-compiled-cache.sh", match.group(1)))
        uses = step.get("uses") or ""
        if uses.endswith("cargo-home-cache"):
            found.add(("ghcr-cargo-home-cache.sh", str((step.get("with") or {}).get("mode"))))
    return found


def matrix_of(job):
    """Returns the job's matrix: None without one, a list of its literal entries, or the string "dynamic"."""
    matrix = (job.get("strategy") or {}).get("matrix")
    if matrix is None:
        return None
    if isinstance(matrix, str):
        return "dynamic"
    entries = matrix.get("include")
    if entries is None:
        return "dynamic"
    return entries


def uses_name(step, name):
    return name in (step.get("uses") or "")


def check_job(file_name, job_name, job, failures):
    where = f"{file_name} job {job_name}"
    ops = operations(job)
    for script, (read, write) in PAIRS.items():
        if (script, read) in ops and (script, write) not in ops and (file_name, job_name) not in RESTORE_ONLY:
            failures.append(f"{where} runs {script} {read} but never {write}, and RESTORE_ONLY records no reason")
    matrix = matrix_of(job)
    steps = steps_of(job)
    zig_steps = [step for step in steps if uses_name(step, "mlugg/setup-zig")]
    if zig_steps and any(SNAPSHOT.search(step_text(step)) for step in steps):
        if not any(ZIG_EXCLUDE.search(step_text(step)) and ".zig-cache" in step_text(step) for step in steps):
            failures.append(f"{where} takes a source-input snapshot with setup-zig's cache inside the checkout but never "
                            "adds .zig-cache to info/exclude")
    for step in zig_steps:
        key = str((step.get("with") or {}).get("cache-key") or "")
        use_cache = str((step.get("with") or {}).get("use-cache", "true")).lower()
        if use_cache == "false" or matrix is None:
            continue
        shared = matrix == "dynamic"
        if isinstance(matrix, list):
            runners = [str(entry.get("runner")) for entry in matrix if isinstance(entry, dict)]
            shared = len(runners) != len(set(runners))
        if shared and "matrix." not in key:
            failures.append(f"{where} runs setup-zig in a matrix whose jobs can share an architecture without a "
                            "cache-key naming the matrix entry, so their saves collide")
    if matrix is not None:
        for step in steps:
            if uses_name(step, "Swatinem/rust-cache") and "save-if" not in (step.get("with") or {}):
                failures.append(f"{where} runs rust-cache in a matrix without save-if, so every job saves one key")
    for step in steps:
        uses = step.get("uses") or ""
        if re.search(r"actions/cache(/restore|/save)?@", uses):
            for line in str((step.get("with") or {}).get("path", "")).splitlines():
                line = line.strip()
                if line and not re.match(r"(/|~|\$\{\{\s*(runner\.temp|env\.|runner\.tool_cache))", line):
                    failures.append(f"{where} caches {line}, a path that may lie inside the checkout")


def main(argv):
    directory = Path(__file__).resolve().parent.parent / "workflows"
    if argv[1:2] == ["--workflows"] and len(argv) == 3:
        directory = Path(argv[2])
    elif len(argv) != 1:
        print(__doc__, file=sys.stderr)
        return 2
    failures = []
    seen_restore_only = set()
    checked = 0
    for path in sorted(directory.glob("*.yml")):
        try:
            document = yaml.safe_load(path.read_text(encoding="utf-8"))
        except (OSError, yaml.YAMLError) as problem:
            failures.append(f"{path.name} cannot be read: {problem}")
            continue
        for job_name, job in (document.get("jobs") or {}).items():
            if not isinstance(job, dict):
                continue
            checked += 1
            check_job(path.name, job_name, job, failures)
            if (path.name, job_name) in RESTORE_ONLY:
                restores = [script for script, (read, _) in PAIRS.items() if (script, read) in operations(job)]
                if restores:
                    seen_restore_only.add((path.name, job_name))
    present = {path.name for path in directory.glob("*.yml")}
    for key in sorted(k for k in set(RESTORE_ONLY) - seen_restore_only if k[0] in present):
        failures.append(f"RESTORE_ONLY lists {key[0]} job {key[1]}, which no longer restores a cache")
    for failure in failures:
        print(f"::error::{failure}", file=sys.stderr)
    print(f"Checked {checked} jobs in {len(list(directory.glob('*.yml')))} workflows")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
