// Use synthetic archive paths and in-memory strings to check privacy failures without reading user data.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { checkContents } from './check-release-privacy.mjs';

const entries = ['classes.dex', 'resources.arsc', 'res/raw/cast_roots.pem', 'assets/LICENSE'];
const safe = Buffer.from('remote.json app-catalog.json https://example.org 127.0.0.1 192.0.2.2');

test('storage names in code and public certificates are allowed, packaged local files are not', () => {
  checkContents(entries, safe);
  for (const name of [
    'assets/remote.json', 'base/assets/app-catalog.json', 'assets/app-icons/icon.png', 'local.properties',
    'assets/.env.test', 'base/assets/release.p12', 'base/res/raw/store.jks', 'assets/settings.db',
  ]) assert.throws(() => checkContents([...entries, name], safe), /private file/);
});

test('private release inputs fail without repeating matched data', () => {
  for (const text of [
    '/home/example/build', 'C:\\Users\\example\\build', 'Claude-Session: example', 'https://chatgpt.com/c/example',
    'https://example:example@example.org', '-----BEGIN PRIVATE KEY-----', '-----BEGIN RSA PRIVATE KEY-----',
    '10.0.0.1', '172.31.255.1', '192.168.0.1',
  ]) {
    const utf16 = Buffer.from(text, 'utf16le');
    for (const bytes of [Buffer.from(text), utf16, Buffer.concat([Buffer.alloc(1), utf16])]) {
      assert.throws(() => checkContents(entries, bytes),
        error => /private data/.test(error.message) && !error.message.includes(text));
    }
  }
});
