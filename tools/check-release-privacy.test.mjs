// Use synthetic archive paths and in-memory strings to check privacy failures without reading user data.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { checkContents, checkDelivery, checkPolicy } from './check-release-privacy.mjs';

const entries = ['classes.dex', 'resources.arsc', 'res/raw/cast_roots.pem', 'assets/LICENSE'];
const safe = Buffer.from('remote.json app-catalog.json https://example.org 127.0.0.1 192.0.2.2');

test('the Play bundle carries the same compiled code, assets and source revision as the APK', () => {
  const archive = data => ({ entries: Object.keys(data), read: name => Buffer.from(data[name]) });
  const info = 'META-INF/version-control-info.textproto';
  const apk = archive({
    [info]: 'commit', 'classes.dex': 'code', 'assets/LICENSE': 'license',
    'assets/dexopt/baseline.prof': 'generated', 'assets/dexopt/baseline.profm': 'metadata',
  });
  const bundle = {
    ['base/root/' + info]: 'commit', 'base/dex/classes.dex': 'code', 'base/assets/LICENSE': 'license',
  };
  checkDelivery(apk, archive(bundle));
  for (const name of Object.keys(bundle)) {
    const changed = { ...bundle, [name]: 'different' };
    assert.throws(() => checkDelivery(apk, archive(changed)), /differ/);
    delete changed[name];
    assert.throws(() => checkDelivery(apk, archive(changed)), /differ/);
  }
  for (const name of ['base/dex/classes2.dex', 'base/assets/extra', 'base/lib/x86_64/libextra.so',
    'another/dex/classes.dex']) {
    assert.throws(() => checkDelivery(apk, archive({ ...bundle, [name]: 'extra' })), /differ/);
  }
});

test('a release includes every offline policy paragraph and heading from the same source', () => {
  const source = '# Privacy policy\r\n\r\n## Settings\r\n- **TV** → Details\r\nOn your phone.';
  const resources = Buffer.concat([
    Buffer.from('On your phone.\0## Settings\0'),
    Buffer.from('TV → Details', 'utf16le'),
  ]);
  checkPolicy(resources, source);
  assert.throws(() => checkPolicy(resources, '# Only a title'), /privacy policy/);
  assert.throws(() => checkPolicy(resources, source.replace('## Settings', '## Privacy')), /privacy policy/);
  assert.throws(() => checkPolicy(resources, source + '\r\nExtra notice'), /privacy policy/);
});

test('storage names in code and public certificates are allowed, packaged local files are not', () => {
  checkContents(entries, safe);
  for (const name of [
    'assets/remote.json', 'base/assets/app-catalog.json', 'assets/app-icons/icon.png', 'local.properties',
    'assets/remote.json.upgrade', 'base/assets/remote.json.upgrade.bak', 'base/assets/remote.json.new',
    'assets/tv-settings.json', 'assets/soundbar-settings.json.bak', 'assets/settings-import.json',
    'base/assets/lumo-remote-settings-2026-12-27.json', 'base/shared_prefs/setup.xml', 'assets/tv_pairing.xml',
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
