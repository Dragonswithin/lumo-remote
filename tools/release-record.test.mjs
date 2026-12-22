// Exercise release selection and signer reporting with synthetic tool output. No APK is signed or installed.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { identity, packagedPolicy, releaseOutput, signing } from './release-record.mjs';

const apk = { type: 'SINGLE', versionCode: 7, versionName: '1.0.0', outputFile: 'app-release.apk' };
const metadata = {
  artifactType: { type: 'APK' }, applicationId: 'app.lumoremote', variantName: 'release', elements: [apk]
};
const badge = [
  "package: name='app.lumoremote' versionCode='7' versionName='1.0.0'",
  "minSdkVersion:'37'",
  "targetSdkVersion:'37'",
  "application-label:'Lumo Remote'",
  "launchable-activity: name='app.lumoremote.MainActivity'  label='' icon=''",
].join('\n');

test('only one release artifact can be selected', () => {
  assert.equal(releaseOutput(metadata), apk);
  for (const changed of [
    { variantName: 'debug' }, { applicationId: 'example.old' }, { elements: [apk, apk] },
    { elements: [{ ...apk, outputFile: '../old.apk' }] }
  ]) assert.throws(() => releaseOutput({ ...metadata, ...changed }));
});

test('rejects old IDs and launcher names even at the right version', () => {
  assert.equal(identity(apk, badge).applicationId, metadata.applicationId);
  for (const candidate of [
    badge.replace('app.lumoremote', 'example.old'), badge.replace('Lumo Remote', 'Old Remote'),
    badge.replace("label=''", "label='Old Remote'"), badge.replace('MainActivity', 'OtherActivity'),
    badge.replace('37', '29'), badge.replace('1.0.0', '1.4'), badge.replace("'7'", "'6'"),
    badge + '\napplication-debuggable'
  ]) assert.throws(() => identity(apk, candidate));
});

test('unsigned and failed verification are distinct and a signed APK must match the expected certificate', () => {
  const unsigned = { ...apk, outputFile: 'app-release-unsigned.apk' };
  const absent = { status: 1, stderr: 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF', stdout: '' };
  const fingerprint = 'ab'.repeat(32);
  const signed = { status: 0, stdout: 'Number of signers: 1\nSigner #1 certificate SHA-256 digest: ' + fingerprint };
  assert.equal(signing(unsigned, absent).signingStatus, 'unsigned');
  assert.throws(() => signing(unsigned, absent, fingerprint));
  assert.throws(() => signing(unsigned, { ...absent, stderr: 'Unknown error' }));
  assert.throws(() => signing(apk, absent));
  assert.throws(() => signing(apk, signed));
  assert.throws(() => signing(apk, signed, 'cd'.repeat(32)));
  assert.throws(() => signing(apk, { ...signed, stdout: signed.stdout + '\n' + signed.stdout }, fingerprint));
  assert.equal(signing(apk, signed, fingerprint.toUpperCase()).signerSha256, fingerprint);
  const scheme = 'V2 Signer: certificate SHA-256 digest: ' + fingerprint;
  const verify = stdout => signing(apk, { status: 0, stdout }, fingerprint);
  const single = 'Number of signers: 1\n' + scheme;
  assert.equal(verify(single).signerSha256, fingerprint);
  assert.equal(verify(single + '\n' + scheme.replace('V2', 'V3.1')).signerSha256, fingerprint);
  assert.throws(() => verify(single.replace('signers: 1', 'signers: 2')));
  assert.throws(() => verify(single + '\n' + scheme));
  assert.throws(() => verify(single + '\n' + scheme.replace('V2', 'V3').replace(fingerprint, 'cd'.repeat(32))));
  assert.throws(() => verify(scheme));
});

const receiver = 'app.lumoremote.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION';
const permission = name => 'E: uses-permission (line=1)\n  A: android:name(0x01)="' + name + '"';
const manifest = [
  ...['INTERNET', 'ACCESS_NETWORK_STATE', 'CHANGE_NETWORK_STATE', 'ACCESS_LOCAL_NETWORK',
    'FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_CONNECTED_DEVICE', 'FOREGROUND_SERVICE_MEDIA_PROJECTION',
    'POST_NOTIFICATIONS'].map(name => permission('android.permission.' + name)),
  permission(receiver), 'E: permission (line=2)', '  A: android:name(0x01)="' + receiver + '"',
  '  A: android:protectionLevel(0x09)=0x00000002',
  'E: application (line=3)', '  A: android:allowBackup(0x02)=false',
  '  A: android:fullBackupContent(0x03)=false', '  A: android:networkSecurityConfig(0x04)=@0xabc',
  '  E: service (line=4)', '    A: android:exported(0x10)=false',
  '  E: activity (line=5)', '    A: android:name(0x01)="app.lumoremote.MainActivity"',
  '    A: android:exported(0x10)=true',
  '  E: service (line=6)', '    A: android:name(0x01)="app.lumoremote.AssistantService"',
  '    A: android:permission(0x06)="android.permission.BIND_APP_FUNCTION_SERVICE"',
  '    A: android:exported(0x10)=true',
].join('\n');
const resources = 'resource 0xabc xml/network_security_config\n  () (file) res/renamed.xml type=XML';
const network = [
  'E: network-security-config (line=1)', '  E: base-config (line=2)', '    A: cleartextTrafficPermitted=false',
].join('\n');

test('release permissions include only the expected platform features and signature-protected receiver', () => {
  const policy = packagedPolicy(manifest, resources, file => {
    assert.equal(file, 'res/renamed.xml');
    return network;
  });
  assert.equal(policy.permissions.length, 9);
  assert.deepEqual(policy.exported, ['app.lumoremote.MainActivity', 'app.lumoremote.AssistantService']);
  for (const changed of [
    manifest + '\n' + permission('android.permission.CHANGE_WIFI_MULTICAST_STATE'),
    manifest.replace('ACCESS_LOCAL_NETWORK', 'RECORD_AUDIO'),
    manifest.replace('0x00000002', '0x00000000'),
    manifest.replace('exported(0x10)=false', 'exported(0x10)=true'),
    manifest.replace('allowBackup(0x02)=false', 'allowBackup(0x02)=true'),
    manifest.replace('BIND_APP_FUNCTION_SERVICE', 'INTERNET'),
    manifest.replace('AssistantService', 'OtherService'),
  ]) assert.throws(() => packagedPolicy(changed, resources, () => network));
});

test('network policy is read from the manifest-selected file and denies every cleartext exception', () => {
  assert.throws(() => packagedPolicy(manifest, resources.replace('0xabc', '0xdef'), () => network));
  for (const changed of [
    '', network.replace('false', 'true'),
    network + '\n  E: domain-config (line=3)\n    A: cleartextTrafficPermitted=true',
    network.replace('base-config', 'domain-config'),
  ]) assert.throws(() => packagedPolicy(manifest, resources, () => changed));
});
