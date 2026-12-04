#!/usr/bin/env python3
"""Fail when a CI job in .github/workflows lacks protection against runner memory exhaustion.

Every job must run the oom-guard action before any heavy step, directly or through the local reusable workflow it
calls. A job with a step that compiles, links, tests or lints Rust or C/C++ must also size its build to the
runner with fit-build-resources.sh or fit-linux-build-memory.sh before that step, and run a heavy step under
run-memory-limited.sh, directly or through a repository script that does, unless HEAVY_JOBS records why it cannot.

usage: verify-oom-protection.py [--workflows DIR] [--table]
  --workflows DIR  the directory of workflow files; defaults to .github/workflows of this script's repository
  --table          print a Markdown table of every job as well as the verdict
Exit status: 0 when every job is protected; 1 when a job lacks protection, an exemption is stale or a workflow cannot
be read; 2 for a usage error. Failures are printed to stderr as `::error::` lines.
"""

from dataclasses import dataclass, field
from pathlib import Path
import re
import sys

import yaml

GUARD_ACTION = ".github/actions/oom-guard"
SIZING = re.compile(r"fit-build-resources\.sh[\"']?\s+apply\b|fit-linux-build-memory\.sh")
WRAPPER = re.compile(r"run-memory-limited\.sh|MEMORY_LIMITER")
# A command that compiles, links, tests or lints Rust or C/C++. Cargo, CMake and Bazel match where a command starts, so
# a version print or a quoted mention does not; the repository's build and test scripts match anywhere on a line.
HEAVY_COMMAND = re.compile(
    r"^(?:\w+=\S*\s+)*(?:sudo\s+|exec\s+|time\s+|timeout\s+\S+\s+)*(?:"
    r"cargo(?:\s+\+\S+)?\s+(?:build|test|nextest\s+(?:run|archive)|clippy|check|run|install|zigbuild|llvm-cov)\b"
    r"|cargo-nextest\s+nextest\s+(?:run|archive)\b|bazelisk?\s+(?:build|test|run)\b"
    r"|cmake\s+(?:-S|-B|--build)\b|make\s+-|rustc\s+\S*\.rs\b)")
HEAVY_SCRIPT = re.compile(
    r"build-upstream-release\.sh|codex-voice-runtime\.sh[\"']?\s+build|macos-nextest\.sh[\"']?\s+run"
    r"|run-windows-selected-test\.sh[\"']?\s+run|run-linux-extra-tests\.sh|run-argument-comment-lint")
# Commands that name a script without running it.
NOT_RUN = re.compile(r"^(?:cp|mv|chmod|cat|ls|sha256sum|shasum|install|rm|printf|echo)\s")
# Actions that compile, local or from upstream's checkout.
HEAVY_USES = re.compile(r"\.github/actions/(?:build-codex-packages|build-cargo-package-binaries)$")

UPSTREAM_ACTION = ("Upstream's composite action runs Cargo itself, so run-memory-limited.sh cannot wrap it; sizing caps "
                   "Cargo's jobs and adds paging capacity before it runs")

# Every job that compiles, links, tests or lints Rust or C/C++, keyed by (workflow file, job). The value is empty when
# the job runs its heavy steps under run-memory-limited.sh, and otherwise the reason it cannot. Each such job must also
# size its build to the runner. A job that HEAVY_COMMAND, HEAVY_SCRIPT or HEAVY_USES detects but that is missing here
# fails the check, so a new heavy job must be classified.
HEAVY_JOBS = {
    ("baseline-argument-comment-lint.yml", "package"): "",
    ("baseline-linux-extra-tests.yml", "test"): "",
    ("baseline-linux-focused-runtime.yml", "test"):
        "The retained remote-session client builds and runs the test through its own shell, outside any command this "
        "workflow starts; sizing caps Cargo's jobs and adds swap for it",
    ("baseline-linux-tests.yml", "archive"): "",
    ("baseline-linux-tests.yml", "shard"): "",
    ("baseline-macos-focused-runtime.yml", "test"): "",
    ("baseline-macos-lints.yml", "clippy"): "",
    ("baseline-macos-tests.yml", "archive"): "",
    ("baseline-macos-tests.yml", "shard"): "",
    ("baseline-package-smoke.yml", "package"): UPSTREAM_ACTION,
    ("baseline-platform-lints.yml", "clippy"): "",
    ("baseline-platform-lints.yml", "regenerate"): "",
    ("baseline-release-builds.yml", "build"): "",
    ("baseline-release-followup.yml", "build"): "",
    ("baseline-sandbox-fixture.yml", "probe"): "",
    ("baseline-windows-focused-runtime.yml", "test"): "",
    ("baseline-windows-lints.yml", "clippy"): "",
    ("baseline-windows-tests.yml", "archive"): "",
    ("baseline-windows-tests.yml", "shard"): "",
    ("diagnose-cargo-fingerprints.yml", "diagnose"): "",
    ("reproduce-release.yml", "compile"): "",
    ("reproduce-release.yml", "reproduce"): "",
    ("upstream-auto-release.yml", "compile"): UPSTREAM_ACTION,
    ("upstream-auto-release.yml", "package"): "",
    ("upstream-auto-release.yml", "voice-intel"): "",
    ("upstream-auto-release.yml", "package-intel"): UPSTREAM_ACTION,
}


@dataclass
class Job:
    """One job of one workflow and what protects it."""

    workflow: str
    name: str
    guard: bool = False
    delegate: str = ""
    sizing: bool = False
    heavy: list = field(default_factory=list)
    registered: bool = False
    wrapped: bool = False
    reason: str = ""
    problems: list = field(default_factory=list)


def commands(text):
    """Return the shell lines of a run step, without comment lines and with backslash continuations joined."""
    lines = [line for line in text.splitlines() if not line.lstrip().startswith("#")]
    return re.sub(r"\\\n\s*", " ", "\n".join(lines)).splitlines()


def is_heavy_run(text):
    """Return whether a run step has a line that compiles, links, tests or lints."""
    for line in commands(text):
        line = line.strip()
        if HEAVY_COMMAND.match(line) or (HEAVY_SCRIPT.search(line) and not NOT_RUN.match(line)):
            return True
    return False


def script_wraps(repo, text):
    """Return whether a repository script that a heavy line of the run text runs itself uses the wrapper."""
    for line in commands(text):
        if HEAVY_SCRIPT.search(line) and not NOT_RUN.match(line.strip()):
            for name in re.findall(r"[\w.-]+\.(?:sh|py)\b", line):
                path = repo / ".github" / "scripts" / name
                if path.is_file() and WRAPPER.search("\n".join(commands(path.read_text()))):
                    return True
    return False


def step_label(step, index):
    """Return the step's name, or its identifier, action or position when it has none."""
    return str(step.get("name") or step.get("id") or step.get("uses") or f"step {index + 1}")


def check_job(repo, workflow, name, job, called):
    """Return the protection state of one job. called maps a reusable workflow's path to whether it is protected."""
    result = Job(workflow, name)
    if "uses" in job:
        target = str(job["uses"])
        if not target.startswith("./.github/workflows/"):
            result.problems.append(f"calls {target}, which this repository cannot verify")
        else:
            result.delegate = target.removeprefix("./")
            if not called.get(result.delegate, False):
                result.problems.append(f"calls {target}, whose jobs are not all protected")
        result.guard = not result.problems
        return result
    steps = job.get("steps") or []
    guard_at = next((index for index, step in enumerate(steps)
                     if str(step.get("uses", "")).rstrip("/").endswith(GUARD_ACTION)), None)
    if guard_at is None:
        result.problems.append("has no oom-guard step")
    elif any(is_heavy_run(str(step.get("run", ""))) or HEAVY_USES.search(str(step.get("uses", "")))
             for step in steps[:guard_at]):
        result.problems.append("compiles or tests before the oom-guard step")
    else:
        result.guard = True
    detected = []
    for index, step in enumerate(steps):
        run = str(step.get("run", ""))
        uses = str(step.get("uses", ""))
        if SIZING.search("\n".join(commands(run))):
            result.sizing = result.sizing or guard_at is not None and index > guard_at
            continue
        if is_heavy_run(run) or HEAVY_USES.search(uses):
            detected.append(step_label(step, index))
            if not result.sizing:
                result.problems.append(f"step '{detected[-1]}' compiles or tests before any sizing step")
        if WRAPPER.search("\n".join(commands(run))) or script_wraps(repo, run):
            result.wrapped = True
    key = (Path(workflow).name, name)
    result.heavy = detected
    if detected and key not in HEAVY_JOBS:
        result.problems.append("compiles or tests but is not classified in HEAVY_JOBS")
    if key in HEAVY_JOBS:
        result.registered = True
        result.reason = HEAVY_JOBS[key]
        if not result.sizing:
            result.problems.append("compiles or tests without a sizing step")
        if result.wrapped and result.reason:
            result.problems.append("runs under run-memory-limited.sh but HEAVY_JOBS records a reason it cannot")
        elif not result.wrapped and not result.reason:
            result.problems.append("compiles or tests outside run-memory-limited.sh and HEAVY_JOBS records no reason")
    return result


def verify(repo, workflows):
    """Return every job in the workflows directory with its protection state, called workflows first."""
    parsed = {}
    for path in sorted(workflows.glob("*.yml")):
        data = yaml.safe_load(path.read_text())
        if not isinstance(data, dict) or not isinstance(data.get("jobs"), dict):
            raise ValueError(f"{path.name} has no jobs")
        parsed[path.relative_to(repo).as_posix()] = data
    results = {}
    called = {}

    def resolve(workflow, stack=()):
        if workflow in stack:
            raise ValueError(f"{workflow} calls itself through {' -> '.join(stack)}")
        for job in parsed[workflow]["jobs"].values():
            target = str(job.get("uses", "")).removeprefix("./")
            if target in parsed and target not in called:
                resolve(target, (*stack, workflow))
        results[workflow] = [check_job(repo, workflow, name, job, called) for name, job in
                             parsed[workflow]["jobs"].items()]
        called[workflow] = all(not job.problems for job in results[workflow])

    for workflow in parsed:
        if workflow not in called:
            resolve(workflow)
    jobs = [job for workflow in sorted(results) for job in results[workflow]]
    known = {(Path(job.workflow).name, job.name) for job in jobs}
    for workflow, name in sorted(HEAVY_JOBS):
        if (workflow, name) not in known:
            jobs.append(Job(workflow, name, problems=["is classified in HEAVY_JOBS but no such job exists"]))
    return jobs


def table(jobs):
    """Return a Markdown table with one row per job."""
    lines = ["| Workflow | Job | Guard | Compiles or tests | Sizing | Memory-limited wrapper | Verdict |",
             "| --- | --- | --- | --- | --- | --- | --- |"]
    for job in jobs:
        if job.delegate:
            guard, heavy, sizing, wrapper = f"through {job.delegate}", "-", "-", "-"
        else:
            guard = "yes" if job.guard else "NO"
            heavy = "yes" if job.registered else "no"
            sizing = ("yes" if job.sizing else "NO") if job.registered else "not needed"
            if not job.registered:
                wrapper = "not needed"
            elif job.wrapped:
                wrapper = "yes"
            elif job.reason:
                wrapper = f"not possible: {job.reason}"
            else:
                wrapper = "NO"
        verdict = "ok" if not job.problems else "FAIL: " + "; ".join(job.problems)
        lines.append(f"| {Path(job.workflow).name} | {job.name} | {guard} | {heavy} | {sizing} | {wrapper} | {verdict} |")
    return "\n".join(lines)


def main(argv):
    """Run the check, returning the exit status."""
    repo = Path(__file__).resolve().parents[2]
    workflows = repo / ".github" / "workflows"
    show_table = False
    arguments = list(argv)
    while arguments:
        argument = arguments.pop(0)
        if argument == "--table":
            show_table = True
        elif argument == "--workflows" and arguments:
            workflows = Path(arguments.pop(0)).resolve()
            repo = workflows.parents[1]
        else:
            print(__doc__, file=sys.stderr)
            return 2
    try:
        jobs = verify(repo, workflows)
    except (ValueError, yaml.YAMLError) as error:
        print(f"::error::cannot read the workflows: {error}", file=sys.stderr)
        return 1
    failures = [job for job in jobs if job.problems]
    for job in failures:
        for problem in job.problems:
            print(f"::error::{Path(job.workflow).name} job {job.name} {problem}", file=sys.stderr)
    if show_table:
        print(table(jobs))
    print(f"Verified {len(jobs) - len(failures)} of {len(jobs)} jobs in {len({job.workflow for job in jobs})} workflows")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
