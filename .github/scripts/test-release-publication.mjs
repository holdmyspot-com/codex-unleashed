import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

/**
 * Executes the workflow's publication shell with a recording gh function.
 * The test context owns cleanup; phase selects creation or draft resumption,
 * and failedUpload selects an upload whose shell status is 29 (zero means success).
 * Returns the shell result, recorded argv vectors and unchanged fixture assets.
 * This checks shell expansion and failure handling, not GitHub server behavior.
 */
function runPublication(context, phase, failedUpload, draft = false) {
  const root = mkdtempSync(join(tmpdir(), 'release publication '));
  context.after(() => rmSync(root, { recursive: true, force: true }));
  const assetsDirectory = join(root, 'assets');
  mkdirSync(assetsDirectory);
  const assetNames = ['a first.tar.gz', 'z-last.tar.zst'];
  for (const name of assetNames) {
    writeFileSync(join(assetsDirectory, name), name);
  }

  const workflow = readFileSync(new URL('../workflows/upstream-auto-release.yml', import.meta.url), 'utf8');
  const shell = ['Stage the release assets', 'Publish the staged release as a prerelease'].map(name => {
    const step = workflow.split('      - name: ' + name + '\n');
    assert.equal(step.length, 2, name + ' step must be unique');
    if (name === 'Publish the staged release as a prerelease') {
      assert.match(step[1], /^        if: inputs[.]draft_rehearsal != true && /);
      if (draft) return '';
    }
    return step[1].split('        run: |\n')[1].split('\n      - name:')[0].replace(/^          /gm, '');
  }).join('\n');
  const callLog = join(root, 'calls');
  writeFileSync(callLog, '');
  const version = '1.2.3';
  const tag = `rust-v${version}`;
  const repository = 'fixture/codex-unleashed';
  const commit = '0123456789012345678901234567890123456789';
  const script = `
RUNNER_TEMP=$1
DRAFT_REHEARSAL=${draft}
PHASE=$2
failed_upload=$3
call_log=$4
TAG=$5
NAME=$6
GITHUB_REPOSITORY=$7
GITHUB_SHA=$8
uploads=0
node() {
  [[ "$1" == .github/scripts/draft-rehearsal-completion.mjs && "$2" == start &&
     "$3" == "$RUNNER_TEMP/notes.md" ]]
}
gh() {
  printf '%s\\0' "$#" "$@" >> "$call_log"
  if [[ "$1" == release && "$2" == upload ]]; then
    uploads=$((uploads + 1))
    if [[ "$uploads" -eq "$failed_upload" ]]; then
      return 29
    fi
  fi
}
${shell}`;
  const result = spawnSync('bash', ['--noprofile', '--norc', '-c', script, 'publication', root, phase, String(failedUpload), callLog, tag, version, repository, commit], {
    encoding: 'utf8',
    timeout: 10000
  });
  assert.equal(result.error, undefined, 'publication shell must complete');

  const fields = readFileSync(callLog, 'utf8').split('\0');
  assert.equal(fields.pop(), '');
  const calls = [];
  while (fields.length > 0) {
    const argumentCount = Number(fields.shift());
    calls.push(fields.splice(0, argumentCount));
  }
  const assets = assetNames.map(name => join(assetsDirectory, name));
  for (const name of assetNames) {
    assert.equal(readFileSync(join(assetsDirectory, name), 'utf8'), name);
  }
  return { result, calls, assets, tag, repository, commit };
}

for (const phase of ['create', 'upload']) {
  test(`${phase}: uploads one asset per call in order and publishes afterward`, context => {
    const { result, calls, assets, tag, repository, commit } = runPublication(context, phase, 0);
    assert.equal(result.status, 0, result.stderr);
    const uploads = calls.filter(call => call[1] === 'upload');
    assert.equal(uploads.length, assets.length);
    for (const [index, asset] of assets.entries()) {
      assert.deepEqual(uploads[index], ['release', 'upload', tag, '-R', repository, asset, '--clobber']);
    }
    const expectedOperations = ['upload', 'upload', 'edit'];
    if (phase === 'create') {
      expectedOperations.unshift('create');
    }
    assert.deepEqual(calls.map(call => call[1]), expectedOperations);
    const edit = calls.at(-1);
    assert.deepEqual(edit.slice(0, 7), ['release', 'edit', tag, '-R', repository, '--draft=false', '--prerelease']);
    if (phase === 'create') {
      assert.deepEqual(calls[0].slice(0, 9), ['release', 'create', tag, '-R', repository, '--draft', '--prerelease', '--target', commit]);
    }
  });

  for (const failedUpload of [1, 2]) {
    test(`${phase}: upload ${failedUpload} failure preserves status and prevents publication`, context => {
      const { result, calls } = runPublication(context, phase, failedUpload);
      assert.equal(result.status, 29, result.stderr);
      assert.equal(calls.filter(call => call[1] === 'upload').length, failedUpload);
      assert.equal(calls.filter(call => call[1] === 'edit').length, 0);
    });
  }
}

test('draft resumption uploads assets without making the draft public', context => {
  const { result, calls, assets } = runPublication(context, 'upload', 0, true);
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(calls.map(call => call[1]), assets.map(() => 'upload'));
});

test('draft creation stages assets and leaves the release unpublished', context => {
  const { result, calls, assets, tag, repository, commit } = runPublication(context, 'create', 0, true);
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(calls.map(call => call[1]), ['create', ...assets.map(() => 'upload')]);
  assert.deepEqual(calls[0].slice(0, 9), ['release', 'create', tag, '-R', repository, '--draft', '--prerelease', '--target', commit]);
});

test('draft rehearsal requires the strict gates and selects all six package targets', context => {
  const root = mkdtempSync(join(tmpdir(), 'release mode '));
  context.after(() => rmSync(root, { recursive: true, force: true }));
  const output = join(root, 'output');
  const workflow = readFileSync(new URL('../workflows/upstream-auto-release.yml', import.meta.url), 'utf8');
  const mode = workflow.split('      - id: mode\n');
  assert.equal(mode.length, 2);
  const shell = mode[1].split('        run: |\n')[1].split('\n      - name:')[0].replace(/^          /gm, '');
  const env = {
    ...process.env,
    EVENT: 'workflow_dispatch',
    DRY_RUN: 'true',
    DRAFT_REHEARSAL: 'true',
    SKIP_GATES: 'false',
    SKIP_MACOS: 'false',
    RELEASE_TARGETS: 'all',
    FOUR_TARGET_SCHEDULE: '',
    PACKAGE_TARGETS: 'x86_64-unknown-linux-musl',
    PACKAGE_DRY_RUN: 'true',
    PACKAGE_FINAL_OUTPUT_CACHE: 'false',
    GITHUB_OUTPUT: output
  };
  const run = overrides => spawnSync('bash', ['--noprofile', '--norc', '-c', shell], {
    encoding: 'utf8', env: { ...env, ...overrides }, timeout: 10000,
    cwd: fileURLToPath(new URL('../..', import.meta.url))
  });

  const valid = run({});
  assert.equal(valid.status, 0, valid.stderr);
  const [live, matrix] = readFileSync(output, 'utf8').trim().split('\n');
  assert.equal(live, 'live=true');
  assert.equal(JSON.parse(matrix.slice('package_matrix='.length)).length, 6);
  for (const overrides of [{ DRY_RUN: 'false' }, { SKIP_GATES: 'true' }, { SKIP_MACOS: 'true' }, { PACKAGE_FINAL_OUTPUT_CACHE: 'true' }]) {
    assert.equal(run(overrides).status, 1, JSON.stringify(overrides));
  }
});

/**
 * Runs the workflow's mode step shell with the given environment over this checkout's release matrix.
 * Returns the shell result and the step outputs parsed by name.
 */
function runMode(context, overrides) {
  const root = mkdtempSync(join(tmpdir(), 'release mode '));
  context.after(() => rmSync(root, { recursive: true, force: true }));
  const output = join(root, 'output');
  writeFileSync(output, '');
  const workflow = readFileSync(new URL('../workflows/upstream-auto-release.yml', import.meta.url), 'utf8');
  const mode = workflow.split('      - id: mode\n');
  assert.equal(mode.length, 2);
  const shell = mode[1].split('        run: |\n')[1].split('\n      - name:')[0].replace(/^          /gm, '');
  const env = {
    ...process.env,
    EVENT: 'workflow_dispatch',
    DRY_RUN: 'false',
    DRAFT_REHEARSAL: 'false',
    SKIP_GATES: 'false',
    SKIP_MACOS: 'false',
    RELEASE_TARGETS: 'all',
    FOUR_TARGET_SCHEDULE: '',
    PACKAGE_TARGETS: '',
    PACKAGE_DRY_RUN: 'false',
    PACKAGE_FINAL_OUTPUT_CACHE: 'false',
    GITHUB_OUTPUT: output
  };
  const result = spawnSync('bash', ['--noprofile', '--norc', '-c', shell], {
    encoding: 'utf8', env: { ...env, ...overrides }, timeout: 10000,
    cwd: fileURLToPath(new URL('../..', import.meta.url))
  });
  const outputs = {};
  for (const line of readFileSync(output, 'utf8').split('\n')) {
    const equals = line.indexOf('=');
    if (equals > 0) outputs[line.slice(0, equals)] = line.slice(equals + 1);
  }
  return { result, outputs };
}

const FOUR_TARGETS = ['x86_64-unknown-linux-musl', 'aarch64-unknown-linux-musl', 'x86_64-pc-windows-msvc',
  'aarch64-pc-windows-msvc'];

test('a live run without the new opt-in builds the same six targets as before', context => {
  const { result, outputs } = runMode(context, {});
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(JSON.parse(outputs.package_matrix), [
    { runner: 'ubuntu-24.04', target: 'x86_64-unknown-linux-musl' },
    { runner: 'ubuntu-24.04-arm', target: 'aarch64-unknown-linux-musl' },
    { runner: 'macos-15', target: 'aarch64-apple-darwin' },
    { runner: 'macos-15-intel', target: 'x86_64-apple-darwin' },
    { runner: 'windows-2025', target: 'x86_64-pc-windows-msvc' },
    { runner: 'windows-11-arm', target: 'aarch64-pc-windows-msvc' }]);
  assert.equal(outputs.release_targets, 'all');
  assert.equal(outputs.exclude_macos, 'false');
});

test('a live dispatch that explicitly selects linux-windows builds the four targets and excludes macOS', context => {
  for (const overrides of [{}, { DRY_RUN: 'true', DRAFT_REHEARSAL: 'true' }]) {
    const { result, outputs } = runMode(context, { RELEASE_TARGETS: 'linux-windows', ...overrides });
    assert.equal(result.status, 0, result.stderr);
    assert.equal(outputs.live, 'true');
    assert.deepEqual(JSON.parse(outputs.package_matrix).map(entry => entry.target).sort(), [...FOUR_TARGETS].sort());
    assert.equal(JSON.parse(outputs.same_host_package_matrix).length, 4);
    assert.equal(outputs.release_targets, 'linux-windows');
    assert.equal(outputs.exclude_macos, 'true');
  }
});

test('skip_macos stays dry-run-only and release_targets does not weaken that', context => {
  assert.equal(runMode(context, { SKIP_MACOS: 'true' }).result.status, 1);
  assert.equal(runMode(context, { SKIP_MACOS: 'true', RELEASE_TARGETS: 'linux-windows' }).result.status, 1);
  assert.equal(runMode(context, { SKIP_MACOS: 'true', DRY_RUN: 'true' }).result.status, 0);
});

test('an unknown release target selection is refused', context => {
  assert.equal(runMode(context, { RELEASE_TARGETS: 'linux' }).result.status, 1);
});

test('a live four-target release refuses package_targets narrowing, and a dry run narrows within the selection', context => {
  assert.equal(runMode(context, { RELEASE_TARGETS: 'linux-windows', PACKAGE_TARGETS: FOUR_TARGETS[0] }).result.status, 1);
  const narrowed = runMode(context, { RELEASE_TARGETS: 'linux-windows', DRY_RUN: 'true', PACKAGE_TARGETS: FOUR_TARGETS[0] });
  assert.equal(narrowed.result.status, 0, narrowed.result.stderr);
  assert.equal(JSON.parse(narrowed.outputs.package_matrix).length, 1);
  assert.equal(runMode(context, { RELEASE_TARGETS: 'linux-windows', DRY_RUN: 'true',
    PACKAGE_TARGETS: 'aarch64-apple-darwin' }).result.status, 1);
});

test('a scheduled run is four-target only when the repository variable opts in', context => {
  const plain = runMode(context, { EVENT: 'schedule', RELEASE_TARGETS: '', DRY_RUN: '' });
  assert.equal(plain.result.status, 0, plain.result.stderr);
  assert.equal(plain.outputs.release_targets, 'all');
  assert.equal(JSON.parse(plain.outputs.package_matrix).length, 6);
  assert.equal(runMode(context, { EVENT: 'schedule', RELEASE_TARGETS: 'linux-windows', DRY_RUN: '' }).result.status, 1);
  assert.equal(runMode(context, { EVENT: 'schedule', RELEASE_TARGETS: 'linux-windows', DRY_RUN: '',
    FOUR_TARGET_SCHEDULE: 'false' }).result.status, 1);
  const opted = runMode(context, { EVENT: 'schedule', RELEASE_TARGETS: '', DRY_RUN: '', FOUR_TARGET_SCHEDULE: 'true' });
  assert.equal(opted.result.status, 0, opted.result.stderr);
  assert.equal(opted.outputs.release_targets, 'linux-windows');
  assert.equal(JSON.parse(opted.outputs.package_matrix).length, 4);
  assert.equal(runMode(context, { EVENT: 'schedule', RELEASE_TARGETS: 'linux-windows', DRY_RUN: '',
    FOUR_TARGET_SCHEDULE: 'true' }).result.status, 0);
});

/**
 * Executes the publish job's "Write checksums and notes" shell over a fixture asset directory and a recording tooling
 * stub. Returns the shell result and the recorded tooling invocations, one line each.
 */
function runWriteAssets(context, releaseTargets, packageCount) {
  const root = mkdtempSync(join(tmpdir(), 'release assets '));
  context.after(() => rmSync(root, { recursive: true, force: true }));
  const assets = join(root, 'assets');
  mkdirSync(assets);
  const matrix = JSON.parse(readFileSync(new URL('../release-matrix.json', import.meta.url), 'utf8'));
  const targets = matrix.map(entry => entry.target)
    .filter(target => releaseTargets === 'all' || !target.endsWith('-apple-darwin'));
  const built = packageCount === undefined ? targets : matrix.map(entry => entry.target).slice(0, packageCount);
  for (const target of built) {
    writeFileSync(join(assets, `codex-package-${target}.tar.gz`), '');
    writeFileSync(join(assets, `codex-symbols-${target}.tar.gz`), '');
  }
  writeFileSync(join(assets, 'install.sh'), '');
  writeFileSync(join(assets, 'install.ps1'), '');
  const log = join(root, 'tooling.log');
  const tooling = join(root, 'tooling.sh');
  writeFileSync(tooling, '#!/usr/bin/env bash\nprintf \'%s\\n\' "$*" >> "$TOOLING_LOG"\n');
  const workflow = readFileSync(new URL('../workflows/upstream-auto-release.yml', import.meta.url), 'utf8');
  const step = workflow.split('      - name: Write checksums and notes\n');
  assert.equal(step.length, 2);
  const shell = step[1].split('        run: |\n')[1].split('\n      - name:')[0].replace(/^          /gm, '');
  const result = spawnSync('bash', ['--noprofile', '--norc', '-c', shell], {
    encoding: 'utf8', timeout: 10000,
    env: {
      ...process.env, RUNNER_TEMP: root, CODEX_TOOLING: tooling, TOOLING_LOG: log, GITHUB_SHA: 'a'.repeat(40),
      VERSION: '1.2.3', BUILD: '1', UPSTREAM_TAG: 'rust-v1.2.3', UPSTREAM_COMMIT: 'b'.repeat(40),
      RELEASE_TARGETS: releaseTargets,
      PACKAGE_MATRIX: JSON.stringify(matrix.filter(entry => targets.includes(entry.target)))
    },
    cwd: fileURLToPath(new URL('../..', import.meta.url))
  });
  let calls = [];
  try { calls = readFileSync(log, 'utf8').trim().split('\n'); } catch { /* the shell stopped before calling the tooling */ }
  return { result, calls };
}

test('the publish job accepts exactly the selected number of packages and passes the selection to the tooling', context => {
  const all = runWriteAssets(context, 'all');
  assert.equal(all.result.status, 0, all.result.stderr);
  const four = runWriteAssets(context, 'linux-windows');
  assert.equal(four.result.status, 0, four.result.stderr);
  for (const [run, targets] of [[all, 'all'], [four, 'linux-windows']]) {
    assert.equal(run.calls.length, 2);
    assert(run.calls[0].startsWith('release-manifest assemble '), run.calls[0]);
    assert(run.calls[0].endsWith(`--release-targets ${targets}`), run.calls[0]);
    assert(run.calls[1].includes(`--release-targets ${targets}`), run.calls[1]);
  }
});

test('the publish job refuses packages that differ from the selection', context => {
  assert.notEqual(runWriteAssets(context, 'linux-windows', 6).result.status, 0);
  assert.notEqual(runWriteAssets(context, 'all', 4).result.status, 0);
  assert.notEqual(runWriteAssets(context, 'all', 5).result.status, 0);
});

/**
 * Runs the mark-latest step with a recording gh function that reports `currentLatest`
 * (empty for a repository with no latest release) and returns the `release edit` argv.
 */
function runMarkLatest(context, tag, currentLatest) {
  const root = mkdtempSync(join(tmpdir(), 'mark latest '));
  context.after(() => rmSync(root, { recursive: true, force: true }));
  const workflow = readFileSync(new URL('../workflows/upstream-auto-release.yml', import.meta.url), 'utf8');
  const step = workflow.split('      - name: Mark the release latest unless a newer one already is\n');
  assert.equal(step.length, 2, 'the mark-latest step must be unique');
  const shell = step[1].split('        run: |\n')[1].split('\n\n')[0].replace(/^          /gm, '');
  const editLog = join(root, 'edit');
  const script = `
TAG=$1
current_latest=$2
edit_log=$3
GITHUB_REPOSITORY=fixture/codex-unleashed
GITHUB_STEP_SUMMARY=$4
PACKAGE_MATRIX='[1,2]'
gh() {
  if [[ "$1 $2" == "release list" ]]; then
    printf '%s' "$current_latest"
  elif [[ "$1 $2" == "release edit" ]]; then
    printf '%s\\n' "$@" > "$edit_log"
  else
    return 64
  fi
}
jq() { cat >/dev/null; printf '2'; }
${shell}`;
  const result = spawnSync('bash', ['-c', script, 'bash', tag, currentLatest, editLog, join(root, 'summary')],
    { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
  return readFileSync(editLog, 'utf8').trim().split('\n');
}

for (const [currentLatest, tag, latest] of [
  ['', 'rust-v0.174.0+8', true],
  ['rust-v0.174.0+8', 'rust-v0.174.0+8', true],
  ['rust-v0.174.0+9', 'rust-v0.174.0+10', true],
  ['rust-v0.174.0+8', 'rust-v0.175.0+0', true],
  ['rust-v0.174.0+8', 'rust-v0.173.0+9', false],
  ['rust-v0.174.0+10', 'rust-v0.174.0+9', false],
]) {
  test(`publishing ${tag} while ${currentLatest || 'nothing'} is latest sets latest=${latest}`, context => {
    const edit = runMarkLatest(context, tag, currentLatest);
    assert.deepEqual(edit, ['release', 'edit', tag, '-R', 'fixture/codex-unleashed', '--prerelease=false',
      `--latest=${latest}`]);
  });
}
