"""Regenerates the Cargo.lock part of one queue patch for a new upstream version without editing the lock by hand.

The old patch's lock hunks name the packages whose versions it changed. This script re-runs cargo update for each of them
on the new upstream tree, restores the workspace packages' placeholder versions, and fails when the lock changes a package
the old patch did not touch.
"""
import os
import re
import subprocess
import sys


def parse_lock(text):
    packages = []
    for block in text.split('[[package]]\n')[1:]:
        name = re.search(r'^name = "([^"]+)"$', block, re.M)
        version = re.search(r'^version = "([^"]+)"$', block, re.M)
        packages.append((name.group(1), version.group(1), 'source = ' in block))
    return packages


def old_changes(patch_text):
    """Returns the (name, old, new) version moves and every package name that the old patch added, removed or moved."""
    section = []
    inside = False
    for line in patch_text.split('\n'):
        if line.startswith('diff --git '):
            inside = line.startswith('diff --git a/codex-rs/Cargo.lock ')
            continue
        if inside:
            section.append(line)
    moves = []
    touched = set()
    current = None
    removed_version = None
    for line in section:
        if line.startswith('@@'):
            current = None
            removed_version = None
            continue
        match = re.match(r'^([ +-])name = "([^"]+)"$', line)
        if match:
            if match.group(1) == ' ':
                current = match.group(2)
            elif match.group(1) == '-':
                # A removed entry can merge a package's duplicate versions into the surviving one, so a later
                # added version line still belongs to this package.
                current = match.group(2)
                touched.add(match.group(2))
            else:
                current = None
                touched.add(match.group(2))
            removed_version = None
            continue
        match = re.match(r'^([ +-])version = "([^"]+)"$', line)
        if match:
            if match.group(1) == '-' and current:
                removed_version = match.group(2)
            elif match.group(1) == '+' and current and removed_version:
                moves.append((current, removed_version, match.group(2)))
                touched.add(current)
                removed_version = None
            continue
    return moves, touched


def compat_key(version):
    parts = [int(re.match(r'\d+', piece).group(0)) for piece in version.split('+')[0].split('-')[0].split('.')]
    major, minor, patch = parts + [0] * (3 - len(parts))
    if major > 0:
        return (major,)
    if minor > 0:
        return (0, minor)
    return (0, 0, patch)


def version_tuple(version):
    return tuple(int(re.match(r'\d+', piece).group(0)) for piece in version.split('+')[0].split('-')[0].split('.'))


def run(command):
    print('+', ' '.join(command), flush=True)
    return subprocess.run(command, capture_output=True, text=True)


def regenerate(old_patch_path, lock_path):
    moves, touched = old_changes(open(old_patch_path).read())
    print(f'{len(moves)} version moves, {len(touched)} touched packages in the old patch', flush=True)
    before = set((n, v) for n, v, _ in parse_lock(open(lock_path).read()))
    # Brings in the packages that the patch's manifest changes require, with as few other changes as possible.
    result = run(['cargo', 'metadata', '--format-version', '1'])
    if result.returncode:
        print(result.stderr)
        sys.exit('cargo metadata failed')
    pending = list(moves)
    failures = []
    # A move can depend on another (flate2 needs a newer zlib-rs), so retry the failed ones until no pass makes progress.
    while pending:
        failures = []
        progressed = False
        for name, old, new in pending:
            locked = [v for n, v, _ in parse_lock(open(lock_path).read()) if n == name]
            if new in locked:
                continue
            candidates = [v for v in locked if compat_key(v) == compat_key(new) and version_tuple(v) < version_tuple(new)]
            if not candidates:
                print(f'skip {name} {old} -> {new}: locked {locked}', flush=True)
                continue
            current = candidates[0]
            result = run(['cargo', 'update', '-p', f'{name}@{current}', '--precise', new])
            if result.returncode:
                print(result.stderr)
                failures.append((name, old, new))
            else:
                progressed = True
        if not failures or not progressed:
            break
        pending = failures
    failures = [f'{n} {o} -> {v}' for n, o, v in failures]
    restore_workspace_versions(lock_path)
    after = set((n, v) for n, v, _ in parse_lock(open(lock_path).read()))
    changed = {n for n, _ in before ^ after}
    allowed = set(filter(None, os.environ.get('PORT_LOCK_ALLOW_EXTRA', '').split(',')))
    extra = sorted(changed - touched - allowed)
    print('packages changed that the old patch did not touch:', extra)
    missing = [f'{n} {o} -> {v}' for n, o, v in moves if (n, v) not in after]
    print('old patch moves not reproduced:', missing)
    if failures or extra:
        sys.exit(f'failures: {failures}; extra: {extra}')


def restore_workspace_versions(lock_path):
    text = open(lock_path).read()
    blocks = text.split('[[package]]\n')
    fixed = [blocks[0]]
    for block in blocks[1:]:
        if 'source = ' not in block:
            block = re.sub(r'^version = "0\.174\.0"$', 'version = "0.0.0"', block, count=1, flags=re.M)
        fixed.append(block)
    open(lock_path, 'w').write('[[package]]\n'.join(fixed))


if __name__ == '__main__':
    regenerate(sys.argv[1], sys.argv[2])
