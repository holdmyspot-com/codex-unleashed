import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { test } from 'node:test';
import { completeDraft, draftTag, findCompletedDraft, selectTargets } from './draft-rehearsal-completion.mjs';

const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
const targets = [
  'aarch64-apple-darwin', 'x86_64-apple-darwin', 'aarch64-pc-windows-msvc',
  'x86_64-pc-windows-msvc', 'aarch64-unknown-linux-musl', 'x86_64-unknown-linux-musl'
];

function fixture() {
  const request = { head: 'a'.repeat(40), upstreamTag: 'rust-v0.167.0', upstreamSha: 'b'.repeat(40), runId: '19' };
  const rerun = { ...request, runId: '20' };
  const tag = request.upstreamTag + '+4';
  const manifestSha = 'c'.repeat(64);
  const packageSha = 'd'.repeat(64);
  const sums = Buffer.from(`${manifestSha}  release-manifest.json\n${packageSha}  test-package.tar.gz\n`);
  const sumsSha = sha256(sums);
  const completion = { releaseId: '42', tag, manifestSha, sumsSha };
  const start = Buffer.from(JSON.stringify({ ...request, tag })).toString('base64url');
  const release = {
    id: 42, draft: true, target_commitish: request.head, tag_name: tag,
    body: `Original notes\n\n<!-- cp9-draft-started:${start} -->\n`,
    assets: [
      { id: 51, name: 'SHA256SUMS', digest: 'sha256:' + sumsSha },
      { id: 52, name: 'release-manifest.json', digest: 'sha256:' + manifestSha },
      { id: 53, name: 'test-package.tar.gz', digest: 'sha256:' + packageSha }
    ].map(asset => ({ ...asset, state: 'uploaded' }))
  };
  const jobs = ['Independently verify published assets and source',
    ...targets.map(target => `Installer and npm consumer - ${target}`),
    'Record draft rehearsal completion'].map(name => ({ name, conclusion: 'success' }));
  const workflow = {
    id: 19, head_sha: request.head, path: '.github/workflows/upstream-auto-release.yml',
    event: 'workflow_dispatch', status: 'completed', conclusion: 'success'
  };
  const writes = [];
  const api = {
    async release(id) {
      assert.equal(id, '42');
      return release;
    },
    async releases() { return [release]; },
    async workflow(id) { assert.equal(id, '19'); return workflow; },
    async jobs(id) { assert.equal(id, '19'); return jobs; },
    async asset(id) { assert.equal(id, 51); return sums; },
    async updateBody(id, body) {
      assert.equal(id, '42');
      assert.equal(release.draft, true);
      release.body = body;
      writes.push(body);
    }
  };
  return { request, rerun, tag, release, completion, workflow, jobs, api, writes };
}

test('records verified draft completion and identifies a fresh identical run as a no-op', async () => {
  const { request, rerun, tag, release, completion, api, writes } = fixture();
  await completeDraft(request, completion, targets, api);
  assert.equal(await findCompletedDraft(rerun, targets, api), tag);
  assert.equal(await findCompletedDraft({ ...rerun, upstreamSha: 'e'.repeat(40) }, targets, api), null);
  assert.equal(await findCompletedDraft({ ...rerun, head: 'e'.repeat(40) }, targets, api), null);
  await completeDraft(request, completion, targets, api);
  assert.equal(writes.length, 1);
  assert.equal(release.draft, true);
  assert.match(release.body, /^Original notes/);
});

test('an incomplete draft directs fresh dispatch to retry and lets original run resume', async () => {
  const { request, rerun, api, writes } = fixture();
  assert.equal(await findCompletedDraft(request, targets, api), null);
  await assert.rejects(findCompletedDraft(rerun, targets, api), /Retry failed jobs from rehearsal run 19/);
  assert.equal(writes.length, 0);
});

test('missing or unsuccessful job evidence prevents completion or a later no-op', async () => {
  const { request, rerun, completion, workflow, jobs, api, writes } = fixture();
  const job = jobs.splice(6, 1)[0];
  await assert.rejects(completeDraft(request, completion, targets, api), /lacks a successful job/);
  assert.equal(writes.length, 0);
  jobs.push(job);
  await completeDraft(request, completion, targets, api);
  workflow.conclusion = 'failure';
  await assert.rejects(findCompletedDraft(rerun, targets, api), /has not completed successfully/);
  workflow.conclusion = 'success';
  jobs.find(job => job.name === 'Record draft rehearsal completion').conclusion = 'skipped';
  await assert.rejects(findCompletedDraft(rerun, targets, api), /lacks a successful job/);
});

test('changed asset metadata or checksum bytes prevent a no-op', async () => {
  const { request, rerun, release, completion, api } = fixture();
  await completeDraft(request, completion, targets, api);
  release.assets[2].digest = 'sha256:' + 'f'.repeat(64);
  await assert.rejects(findCompletedDraft(rerun, targets, api), /differ from the verified checksum inventory/);
  release.assets[2].digest = 'sha256:' + 'd'.repeat(64);
  api.asset = async () => Buffer.from('unexpected');
  await assert.rejects(findCompletedDraft(rerun, targets, api), /checksum bytes have changed/);
});

test('a changed exact release ID invalidates the completion record', async () => {
  const { request, rerun, release, completion, api } = fixture();
  await completeDraft(request, completion, targets, api);
  release.id = 43;
  await assert.rejects(findCompletedDraft(rerun, targets, api), /differs from its original rehearsal/);
});

test('a draft that the API reports as untagged is identified by its marker or name', async () => {
  const { request, rerun, tag, release, completion, api } = fixture();
  release.tag_name = 'untagged-ed1d8647013d252baef4';
  await completeDraft(request, completion, targets, api);
  assert.equal(await findCompletedDraft(rerun, targets, api), tag);
  release.body = 'Original notes';
  release.name = 'Codex Unleashed ' + tag.slice('rust-v'.length);
  assert.equal(draftTag(release), tag);
  release.name = 'unrelated';
  assert.equal(draftTag(release), 'untagged-ed1d8647013d252baef4');
});

const windowsAndLinux = targets.filter(target => !target.endsWith('-apple-darwin'));

function fourTargetFixture() {
  const base = fixture();
  base.request.releaseTargets = 'linux-windows';
  base.rerun.releaseTargets = 'linux-windows';
  const start = Buffer.from(JSON.stringify({ ...base.request, tag: base.tag })).toString('base64url');
  base.release.body = `Original notes\n\n<!-- cp9-draft-started:${start} -->\n`;
  base.jobs.splice(0, base.jobs.length, ...['Independently verify published assets and source',
    ...windowsAndLinux.map(target => `Installer and npm consumer - ${target}`),
    'Record draft rehearsal completion'].map(name => ({ name, conclusion: 'success' })));
  return base;
}

test('selectTargets keeps every target for all and drops macOS for linux-windows', () => {
  const matrix = targets.map(target => ({ target }));
  assert.deepEqual(selectTargets(matrix, 'all'), targets);
  assert.deepEqual(selectTargets(matrix, undefined), targets);
  assert.deepEqual(selectTargets(matrix, 'linux-windows'), windowsAndLinux);
  assert.equal(windowsAndLinux.length, 4);
  assert.throws(() => selectTargets(matrix, 'linux'), /Unsupported release targets/);
});

test('a four-target rehearsal completes and no-ops on its four recorded jobs', async () => {
  const { request, rerun, tag, completion, api } = fourTargetFixture();
  await completeDraft(request, completion, windowsAndLinux, api);
  assert.equal(await findCompletedDraft(rerun, windowsAndLinux, api), tag);
});

test('a four-target rehearsal lacking a native job is not complete', async () => {
  const { request, completion, jobs, api } = fourTargetFixture();
  jobs.splice(1, 1);
  await assert.rejects(completeDraft(request, completion, windowsAndLinux, api), /lacks a successful job/);
});

test('only four or six unique targets are accepted', async () => {
  const { request, completion, api } = fourTargetFixture();
  await assert.rejects(completeDraft(request, completion, windowsAndLinux.slice(0, 3), api), /four or six/);
  await assert.rejects(completeDraft(request, completion,
    [...windowsAndLinux.slice(0, 3), windowsAndLinux[0]], api), /four or six/);
});

test('a draft rehearsed for one target selection does not no-op a request for another', async () => {
  const { request, rerun, completion, api } = fourTargetFixture();
  await completeDraft(request, completion, windowsAndLinux, api);
  assert.equal(await findCompletedDraft({ ...rerun, releaseTargets: 'all' }, targets, api), null);
  assert.equal(await findCompletedDraft({ ...rerun, releaseTargets: undefined }, targets, api), null);
});

test('a draft started before the selection was recorded counts as an all-target draft', async () => {
  const { request, rerun, tag, completion, api } = fixture();
  await completeDraft(request, completion, targets, api);
  assert.equal(await findCompletedDraft({ ...rerun, releaseTargets: 'all' }, targets, api), tag);
  assert.equal(await findCompletedDraft({ ...rerun, releaseTargets: 'linux-windows' }, windowsAndLinux, api), null);
});

test('the completion job runs when its skipped macOS ancestors are left out of the selection', async () => {
  const { readFile } = await import('node:fs/promises');
  const workflow = await readFile(new URL('../workflows/upstream-auto-release.yml', import.meta.url), 'utf8');
  const job = workflow.split(/\n  complete-draft:\n/)[1]?.split(/\n  [a-z-]+:\n/)[0] ?? '';
  const condition = /\n    if: (.*(?:\n      .*)*?)\n    runs-on:/.exec(job)?.[1] ?? '';
  // A job without a status function is skipped whenever any ancestor is skipped, and the macOS jobs are skipped
  // by a four-target selection, so the condition must test the results it needs explicitly.
  assert.match(condition, /!cancelled\(\)/);
  for (const need of ['publish', 'verify-release', 'verify-install']) {
    assert.match(condition, new RegExp(`needs\\.${need}\\.result == 'success'`));
  }
});
