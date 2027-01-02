// Verify the phone install policy using local fixtures. No network, signing key or phone.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { publishedApk } from './check-public-apk.mjs';

const bytes = Buffer.from('public release');
const sha256 = createHash('sha256').update(bytes).digest('hex');
const asset = { name: 'Lumo-Remote.apk', state: 'uploaded', size: bytes.length, digest: 'sha256:' + sha256 };
const release = { tagName: 'v1.0.0', isDraft: false, isPrerelease: false, assets: [asset] };
const certificate = readFileSync(new URL('../README.md', import.meta.url), 'utf8')
  .match(/certificate’s SHA-256 fingerprint is\s+`([0-9a-f]{64})`/)[1];
const signed = {
  status: 0, stdout: 'Number of signers: 1\nV2 Signer: certificate SHA-256 digest: ' + certificate,
};

test('only the published bytes and documented certificate pass', () => {
  assert.deepEqual(publishedApk(release, bytes, signed), { tag: release.tagName, sha256 });
  const modified = Buffer.from(bytes);
  modified[0] = 0;
  assert.throws(() => publishedApk(release, modified, signed), /public/);
  assert.throws(() => publishedApk(release, bytes, { ...signed, status: 1 }), /signature/);
  const other = { ...signed, stdout: signed.stdout.replace(certificate, 'ab'.repeat(32)) };
  assert.throws(() => publishedApk(release, bytes, other), /signature/);
});

test('drafts, previews and missing or ambiguous release metadata fail closed', () => {
  for (const change of [
    { isDraft: true }, { isPrerelease: true }, { tagName: 'test' }, { assets: [] }, { assets: [asset, asset] },
    ...[{ name: 'preview.apk' }, { state: 'new' }, { digest: null }, { size: 1 }]
      .map(patch => ({ assets: [{ ...asset, ...patch }] })),
  ]) assert.throws(() => publishedApk({ ...release, ...change }, bytes, signed), /public/);
});
