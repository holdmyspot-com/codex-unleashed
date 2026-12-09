#!/usr/bin/env python3
"""Applies the whole patch queue to a fresh upstream checkout and regenerates every patch that carries generated output.

Run from the repository root with the upstream tag checked out in ./upstream. The queue is applied in order with
`git am`. A patch whose content is produced by a tool is rebuilt at its place in the queue:

  * lock patches (serde-saphyr, release-adaptations, advisory-fixes) are applied without codex-rs/Cargo.lock, and
    port_lock.py re-runs the old patch's `cargo update -p` moves;
  * release-adaptations also takes three insta snapshots from the tests that own them (INSTA_UPDATE=always);
  * latest-releases-2 is the output of the schema generators on the tree before it;
  * the regenerated-outputs schema patches are the generators' output on the tree before them, split by hunk;
  * the MODULE.bazel.lock patches are `bazel mod deps --lockfile_mode=update` on the finished queue, split by hunk.

Every regenerated commit is written with `git format-patch` to out/. The patches are never edited by hand.
"""
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

REPO = Path(os.environ.get('GITHUB_WORKSPACE', '.')).resolve()
UP = REPO / 'upstream'
OUT = REPO / 'out'
BASE = 'patches/holdmyspot-com/codex-unleashed/'
GUARD = Path(os.environ.get('RUNNER_TEMP', '/tmp')) / 'oom-guard'
PATCH_LIMIT = 470000

LOCK_ONLY = {
    'dependency-upgrades/serde-saphyr.patch',
    'dependency-upgrades/release-adaptations.patch',
    'dependency-upgrades/advisory-fixes.patch',
}
SNAPSHOTS = {
    'dependency-upgrades/release-adaptations.patch': [
        'codex-rs/app-server/tests/suite/v2/snapshots/all__suite__v2__thread_sample__sample_inherits_parent_context.snap',
        'codex-rs/core/tests/suite/snapshots/all__suite__scenarios__multi_agent_catalog_parameters.snap',
        'codex-rs/core/tests/suite/snapshots/all__suite__scenarios__web_search__literature_search_and_open.snap',
    ],
}
SCHEMA_PATCH = 'dependency-upgrades/latest-releases-2.patch'
GENERATED = [
    ('json', [f'regenerated-outputs/regenerate-app-server-json-{n}.patch' for n in range(1, 5)]),
    ('exports', [f'regenerated-outputs/regenerate-app-server-exports-{n}.patch' for n in range(1, 3)]),
    ('bindings', ['regenerated-outputs/regenerate-bindings-and-config-schemas.patch']),
]
BAZEL = [f'regenerated-outputs/regenerate-module-bazel-lock-{n}.patch' for n in range(1, 5)]
SCHEMA_ROOT = 'codex-rs/app-server-protocol/schema/'

produced = []


def run(command, cwd=UP, check=True, **kwargs):
    print('+', ' '.join(str(c) for c in command), flush=True)
    result = subprocess.run(command, cwd=cwd, text=True, errors='surrogateescape', **kwargs)
    if check and result.returncode:
        sys.exit(f'command failed with {result.returncode}: {command[:4]}')
    return result


def out(command, cwd=UP, check=True, **kwargs):
    result = subprocess.run(command, cwd=cwd, text=True, errors='surrogateescape', capture_output=True, **kwargs)
    if check and result.returncode:
        sys.stderr.write(result.stderr)
        sys.exit(f'command failed with {result.returncode}: {command[:4]}')
    return result.stdout


def git(*args, **kwargs):
    return out(['git', *args], **kwargs)


def key_of(path):
    return path[len(BASE):]


def patch_queue():
    tooling = os.environ['CODEX_TOOLING']
    names = out(['bash', tooling, 'upstream-auto-release', 'patches', '--readme', 'patches/README.md'], cwd=REPO).split()
    return names


V8_READY = []


def ensure_v8():
    """Runs upstream's setup-rusty-v8 action steps against the patched tree, so builds find Codex's V8 artifacts."""
    if V8_READY:
        return
    import yaml
    action = yaml.safe_load((UP / '.github/actions/setup-rusty-v8/action.yml').read_text())
    github_env = Path(os.environ['GITHUB_ENV'])
    before = github_env.read_text() if github_env.exists() else ''
    for step in action['runs']['steps']:
        env = dict(os.environ, GITHUB_WORKSPACE=str(UP), TARGET='x86_64-unknown-linux-gnu')
        run(['bash', '-c', step['run']], env=env)
    for line in github_env.read_text()[len(before):].splitlines():
        name, _, value = line.partition('=')
        if name:
            os.environ[name] = value
            print(f'V8 setup exports {name}', flush=True)
    V8_READY.append(True)


def ensure_toolchain():
    ensure_v8()
    channel = None
    for line in (UP / 'codex-rs/rust-toolchain.toml').read_text().splitlines():
        match = re.match(r'channel = "([^"]+)"', line)
        if match:
            channel = match.group(1)
    run(['rustup', 'toolchain', 'install', channel, '--profile', 'minimal', '-c', 'rustfmt'])


def set_dev_version():
    """Gives the workspace upstream's development version, 0.0.0, as the lock file and generators expect."""
    cargo = UP / 'codex-rs/Cargo.toml'
    text = cargo.read_text()
    lines = text.split('\n')
    inside = False
    for index, line in enumerate(lines):
        if re.match(r'^\[workspace\.package\]\r?$', line):
            inside = True
        elif line.startswith('['):
            inside = False
        elif inside and re.match(r'^version = "[^"]+"\r?$', line):
            lines[index] = re.sub(r'"[^"]+"', '"0.0.0"', line)
    cargo.write_text('\n'.join(lines))


def restore_dev_version():
    git('checkout', '--', 'codex-rs/Cargo.toml')
    lock = git('diff', '--stat', '--', 'codex-rs/Cargo.lock')
    if lock.strip():
        print('WARNING: the generator changed Cargo.lock:\n' + lock, flush=True)
        git('checkout', '--', 'codex-rs/Cargo.lock')


def mailinfo(patch):
    with tempfile.TemporaryDirectory() as tmp:
        info = out(['git', 'mailinfo', f'{tmp}/msg', f'{tmp}/patch'], stdin=open(patch))
        body = Path(f'{tmp}/msg').read_text(errors='surrogateescape')
    fields = {}
    for line in info.split('\n'):
        name, _, value = line.partition(': ')
        if name in ('Author', 'Email', 'Subject', 'Date') and name not in fields:
            fields[name] = value
    return fields, body


def header_commit(patch):
    """Creates an empty commit carrying the old patch's author, date and message."""
    fields, body = mailinfo(patch)
    env = dict(os.environ, GIT_AUTHOR_NAME=fields['Author'], GIT_AUTHOR_EMAIL=fields['Email'],
               GIT_AUTHOR_DATE=fields['Date'], GIT_COMMITTER_DATE=fields['Date'])
    message = fields['Subject'] + '\n\n' + body
    run(['git', 'commit', '-q', '--allow-empty', '-F', '-'], env=env, input=message)


def amend():
    run(['git', 'add', '-A'])
    run(['git', 'commit', '-q', '--amend', '--no-edit', '--allow-empty'])


def record(name):
    OUT.mkdir(exist_ok=True)
    text = git('format-patch', '-1', '--stdout')
    (OUT / name).write_text(text, errors='surrogateescape')
    size = len(text.encode('utf-8', 'surrogateescape'))
    produced.append((name, size))
    print(f'RECORDED {name} ({size} bytes)', flush=True)
    if size > 500000:
        print(f'::warning::{name} is {size} bytes, over the 500000-byte patch limit', flush=True)


def patch_files(patch):
    return re.findall(r'^diff --git a/(\S+) b/', Path(patch).read_text(errors='surrogateescape'), re.M)


def apply_plain(patch):
    result = run(['git', 'am', '-q', '--committer-date-is-author-date', patch], check=False)
    if result.returncode:
        run(['git', 'am', '--show-current-patch=diff'], check=False)
        sys.exit(f'git am failed at {patch}')


def apply_lockless(patch):
    files = patch_files(patch)
    if all(f == 'codex-rs/Cargo.lock' for f in files) or patch.name == 'advisory-fixes.patch':
        # advisory-fixes' non-lock hunks are superseded by 0.174.0, so only the lock change remains
        header_commit(patch)
        return
    result = run(['git', 'am', '-q', '--committer-date-is-author-date', '--exclude=codex-rs/Cargo.lock', patch],
                 check=False)
    if result.returncode:
        sys.exit(f'git am (lockless) failed at {patch}')


def regenerate_lock(key):
    old = out(['git', 'show', f'origin/main:{BASE}{key}'], cwd=REPO)
    old_path = Path(tempfile.mkdtemp()) / 'old.patch'
    old_path.write_text(old, errors='surrogateescape')
    extra = (REPO / '.github/port-lock-allow-extra')
    env = dict(os.environ, PORT_LOCK_ALLOW_EXTRA=extra.read_text().strip() if extra.exists() else '')
    ensure_toolchain()
    run(['python3', REPO / '.github/scripts/port_lock.py', old_path, 'Cargo.lock'], cwd=UP / 'codex-rs', env=env)


def guarded(command, cwd=UP, env=None):
    run(['bash', GUARD / 'run-memory-limited.sh', *command], cwd=cwd, env=env)


def run_schema_generators():
    ensure_toolchain()
    set_dev_version()
    try:
        guarded(['python3', 'app-server-protocol/scripts/write_schema_fixtures.py'], cwd=UP / 'codex-rs')
        guarded(['python3', 'app-server-protocol/scripts/write_schema_fixtures.py', '--experimental'], cwd=UP / 'codex-rs')
        guarded(['cargo', 'run', '-p', 'codex-config-schema', '--bin', 'codex-write-config-schema'], cwd=UP / 'codex-rs')
        guarded(['cargo', 'run', '--manifest-path', 'codex-rs/Cargo.toml', '-p', 'codex-hooks', '--bin',
                 'write_hooks_schema_fixtures'])
    finally:
        restore_dev_version()


def snapshot_tests(update):
    mode = 'always' if update else 'no'
    prefix = ['env', 'RUST_MIN_STACK=8388608', f'INSTA_UPDATE={mode}'] + (['INSTA_FORCE_PASS=1'] if update else [])
    guarded(prefix + ['cargo', 'test', '-p', 'codex-app-server', '--test', 'all', '--', 'sample_preserves_context_and_keeps_source_unchanged'],
            cwd=UP / 'codex-rs')
    guarded(prefix + ['cargo', 'test', '-p', 'codex-core', '--test', 'all', '--', 'multi_agent_catalog_parameters',
                      'literature_search_and_open'], cwd=UP / 'codex-rs')


def update_snapshots(snapshots):
    ensure_toolchain()
    if (REPO / '.github/port-chain-check').exists():
        check_packages(['codex-app-server', 'codex-core'])
    set_dev_version()
    try:
        snapshot_tests(True)
        changed = [line[3:] for line in git('status', '--porcelain').split('\n') if line]
        pending = [c for c in changed if c.endswith('.snap.new') or c.endswith('.pending-snap')]
        for stray in pending:
            (UP / stray).unlink()
        changed = [c for c in changed if c not in pending and c != 'codex-rs/Cargo.toml']
        unexpected = [c for c in changed if c not in snapshots]
        print('changed snapshots:', changed, flush=True)
        if unexpected:
            print(f'::warning::tests also changed {unexpected}; they are reverted', flush=True)
            for path in unexpected:
                git('checkout', '--', path)
        missing = [s for s in snapshots if s not in changed]
        if missing:
            sys.exit(f'snapshots not updated by their tests: {missing}')
        # The updated snapshots must now pass without any update.
        snapshot_tests(False)
    finally:
        restore_dev_version()


# ---- splitting a generated diff into size-limited commits -----------------------------------------------------------

def split_lines(text):
    return re.findall(r'[^\n]*\n|[^\n]+', text)


def parse_hunks(diff_text):
    """Returns the hunks of a one-file text diff as (old_start, old_count, lines)."""
    hunks = []
    current = None
    for line in split_lines(diff_text):
        match = re.match(r'^@@ -(\d+)(?:,(\d+))? \+\d+(?:,\d+)? @@', line)
        if match:
            current = (int(match.group(1)), int(match.group(2) if match.group(2) is not None else 1), [])
            hunks.append(current)
        elif current is not None:
            current[2].append(line)
    return hunks


def apply_hunks(old_lines, hunks):
    result = []
    position = 0
    for start, count, lines in hunks:
        first = start - 1 if count else start
        result.extend(old_lines[position:first])
        position = first
        previous = None
        for line in lines:
            tag, text = line[0], line[1:]
            if tag == '\\':
                if previous in (' ', '+') and result:
                    result[-1] = result[-1].rstrip('\n')
                continue
            if tag == ' ':
                result.append(old_lines[position])
                position += 1
            elif tag == '-':
                position += 1
            elif tag == '+':
                result.append(text)
            previous = tag
    result.extend(old_lines[position:])
    return result


def file_units(path):
    """Returns the splittable units of one changed file: a list of (kind, size, payload)."""
    status = git('diff', '--cached', '--no-renames', '--name-status', '--', path).split('\t')[0].strip()
    diff = git('diff', '--cached', '--no-renames', '-U3', '--', path)
    if status == 'M' and '\nGIT binary patch' not in diff and 'Binary files' not in diff:
        hunks = parse_hunks(diff)
        return [('hunk', len(''.join(hunk[2]).encode('utf-8', 'surrogateescape')) + 40, hunk) for hunk in hunks]
    return [('whole', len(diff.encode('utf-8', 'surrogateescape')), status)]


def commit_split(label, old_patches, paths):
    """Commits the staged changes to paths as len(old_patches) commits by hunk, each under the patch size limit."""
    units = []
    for path in sorted(paths):
        for number, (kind, size, payload) in enumerate(file_units(path)):
            units.append((path, number, size, kind, payload))
    count = len(old_patches)
    if len(units) < count:
        sys.exit(f'{label}: {len(units)} units cannot fill {count} patches')
    sized = [(u, u[2]) for u in units]
    target_total = sum(s for _, s in sized)
    groups = [[] for _ in range(count)]
    running, index = 0, 0
    remaining = len(units)
    for position, (unit, size) in enumerate(sized):
        left_units = len(units) - position
        left_groups = count - index
        if groups[index] and (running >= target_total * (index + 1) / count or left_units <= left_groups - 1) \
                and index < count - 1:
            index += 1
        groups[index].append(unit)
        running += size
    for number, group in enumerate(groups):
        if not group:
            sys.exit(f'{label}: group {number + 1} is empty')
    # Save the target tree, then rebuild it in commits.
    tree = git('write-tree').strip()
    heads = {}
    originals = {}
    for path in {u[0] for u in units}:
        status = git('diff', '--cached', '--no-renames', '--name-status', '--', path).split('\t')[0].strip()
        originals[path] = (status, git('show', f'HEAD:{path}', check=False) if status == 'M' else '')
    run(['git', 'reset', '-q', '--hard', 'HEAD'])
    applied = {}
    for number, group in enumerate(groups):
        for path, hunk_number, size, kind, payload in group:
            status, old_text = originals[path]
            if kind == 'whole':
                run(['git', 'checkout', '-q', tree, '--', path]) if status != 'D' else run(['git', 'rm', '-q', path])
            else:
                applied.setdefault(path, []).append(payload)
        for path, hunks in applied.items():
            old_lines = split_lines(originals[path][1])
            (UP / path).write_text(''.join(apply_hunks(old_lines, hunks)), errors='surrogateescape')
        header_commit(REPO / old_patches[number])
        run(['git', 'add', '-A'])
        run(['git', 'commit', '-q', '--amend', '--no-edit', '--allow-empty'])
        record(Path(old_patches[number]).name)
    final = git('rev-parse', 'HEAD^{tree}').strip()
    if final != tree:
        sys.exit(f'{label}: split commits do not reproduce the generated tree ({final} != {tree})')


def stage_generated():
    run(['git', 'add', '-A'])
    return [p for p in git('diff', '--cached', '--no-renames', '--name-only').split('\n') if p]


def check_packages(packages):
    """Compiles every target of the packages and reports all errors at once, which finds a tree that does not build.

    The first pass caps lints at warnings, so a lint that the queue makes fatal does not hide the compile errors of the
    crates that depend on the failing one. The second pass is the real build under the queue's own lint levels."""
    ensure_toolchain()
    set_dev_version()
    failures = []
    try:
        base = ['cargo', 'check', '--all-targets', '--keep-going']
        for package in packages:
            base += ['-p', package]
        for label, prefix in (('errors only', ['env', 'RUSTFLAGS=--cap-lints=warn']), ('with the queue lints', [])):
            print(f'::group::cargo check ({label})', flush=True)
            result = subprocess.run(['bash', GUARD / 'run-memory-limited.sh', *prefix, *base], cwd=UP / 'codex-rs')
            print('::endgroup::', flush=True)
            if result.returncode:
                failures.append(label)
    finally:
        restore_dev_version()
    if failures:
        sys.exit(f'cargo check failed: {failures}')


def deferred_paths():
    """The generated files that the later regenerated-outputs patches own, which latest-releases-2 leaves stale."""
    paths = set()
    for _, keys in GENERATED:
        for key in keys:
            old = out(['git', 'show', f'origin/main:{BASE}{key}'], cwd=REPO)
            paths |= set(re.findall(r'^diff --git a/(\S+) b/', old, re.M))
    return paths


def make_schema_patch(old):
    if (REPO / '.github/port-chain-check').exists():
        check_packages(['codex-app-server-protocol', 'codex-config', 'codex-config-schema', 'codex-hooks'])
    header_commit(old)
    run_schema_generators()
    paths = stage_generated()
    print(f'{len(paths)} generated files', flush=True)
    if not paths:
        sys.exit('the generators changed nothing')
    deferred = deferred_paths()
    skipped = [p for p in paths if p in deferred]
    print(f'{len(skipped)} generated files are left to the regenerated-outputs patches', flush=True)
    run(['git', 'reset', '-q'])
    run(['git', 'add', '-A', '--', *[p for p in paths if p not in deferred]])
    run(['git', 'commit', '-q', '--amend', '--no-edit', '--allow-empty'])
    run(['git', 'reset', '-q', '--hard', 'HEAD'])
    run(['git', 'clean', '-fdq'])
    record(Path(old).name)


def make_generated_patches(old_by_key):
    run_schema_generators()
    paths = stage_generated()
    print(f'{len(paths)} generated files', flush=True)
    claimed = set()
    categories = {
        'json': [p for p in paths if p.startswith(SCHEMA_ROOT + 'json/')],
        'exports': [p for p in paths if p.startswith(SCHEMA_ROOT + 'precomputed/')],
    }
    claimed = set(categories['json']) | set(categories['exports'])
    categories['bindings'] = [p for p in paths if p not in claimed]
    tree = git('write-tree').strip()
    for name, keys in GENERATED:
        subset = categories[name]
        if not subset:
            sys.exit(f'{name}: the generators changed no file')
        run(['git', 'reset', '-q', '--hard', 'HEAD'])
        run(['git', 'checkout', '-q', tree, '--', *subset])
        run(['git', 'add', '-A'])
        commit_split(name, [BASE + k for k in keys], subset)


def make_bazel_patches():
    version = (UP / '.bazelversion').read_text().strip()
    tools = Path(os.environ['RUNNER_TEMP']) / 'bazel-tool'
    tools.mkdir(exist_ok=True)
    url = f'https://github.com/bazelbuild/bazel/releases/download/{version}/bazel-{version}-linux-x86_64'
    run(['curl', '--fail', '--location', '--retry', '3', '--retry-all-errors', '--output', tools / 'bazel', url])
    run(['curl', '--fail', '--location', '--retry', '3', '--retry-all-errors', '--output', tools / 'bazel.sha256',
         url + '.sha256'])
    digest = (tools / 'bazel.sha256').read_text().split()[0]
    run(['sha256sum', '-c', '-'], input=f'{digest}  {tools / "bazel"}\n')
    (tools / 'bazel').chmod(0o755)
    env = dict(os.environ, PATH=f'{tools}:{os.environ["PATH"]}')
    set_dev_version()
    try:
        run(['bazel', 'mod', 'deps', '--lockfile_mode=update'], env=env)
    finally:
        restore_dev_version_keep_lock()
    run(['git', 'add', '-A'])
    paths = [p for p in git('diff', '--cached', '--no-renames', '--name-only').split('\n') if p]
    print('bazel changed:', paths, flush=True)
    if paths != ['MODULE.bazel.lock']:
        sys.exit(f'unexpected bazel changes: {paths}')
    commit_split('bazel', [BASE + k for k in BAZEL], paths)


def restore_dev_version_keep_lock():
    git('checkout', '--', 'codex-rs/Cargo.toml')
    git('checkout', '--', 'codex-rs/Cargo.lock')


def main():
    names = patch_queue()
    stop = REPO / '.github/port-chain-stop'
    stop_key = stop.read_text().strip() if stop.exists() else ''
    run(['git', 'config', 'user.name', 'Gili Tzabari'])
    run(['git', 'config', 'user.email', 'cowwoc2020@gmail.com'])
    deferred_bazel = False
    generated_done = False
    try:
        for number, name in enumerate(names, 1):
            key = key_of(name)
            path = REPO / name
            print(f'::group::{number} {key}', flush=True)
            if key in BAZEL:
                deferred_bazel = True
            elif key in [k for _, ks in GENERATED for k in ks]:
                if not generated_done:
                    make_generated_patches({})
                    generated_done = True
            elif key == SCHEMA_PATCH:
                make_schema_patch(path)
            elif key in LOCK_ONLY:
                apply_lockless(path)
                regenerate_lock(key)
                amend()
                if key in SNAPSHOTS:
                    update_snapshots(SNAPSHOTS[key])
                    amend()
                record(Path(key).name)
            else:
                apply_plain(path)
            print('::endgroup::', flush=True)
            if stop_key and key == stop_key:
                print(f'stopping after {key} as .github/port-chain-stop asks', flush=True)
                return
        if deferred_bazel:
            make_bazel_patches()
    finally:
        manifest = '\n'.join(f'{n} {s}' for n, s in produced) + '\n'
        OUT.mkdir(exist_ok=True)
        (OUT / 'manifest.txt').write_text(manifest)
        print(manifest, flush=True)


if __name__ == '__main__':
    main()
