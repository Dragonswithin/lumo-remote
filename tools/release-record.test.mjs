// Exercise release selection and signer reporting with synthetic tool output. No APK is signed or installed.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  checkRevision, checkSigningSource, identity, packagedPolicy, releaseOutput, scansCodes, signing,
} from './release-record.mjs';

const apk = { type: 'SINGLE', versionCode: 7, versionName: '1.0.0', outputFile: 'app-release.apk' };
const metadata = {
  artifactType: { type: 'APK' }, applicationId: 'app.lumoremote', variantName: 'release', elements: [apk]
};
const badge = [
  "package: name='app.lumoremote' versionCode='7' versionName='1.0.0'",
  "minSdkVersion:'29'",
  "targetSdkVersion:'37'",
  "application-label:'Lumo Remote'",
  "launchable-activity: name='app.lumoremote.MainActivity'  label='' icon=''",
].join('\n');

test('the signed APK must carry exactly the release tag’s Git commit and no local paths', () => {
  const commit = 'fe'.repeat(20);
  const metadata = 'repositories {\n  system: GIT\n  local_root_path: "$PROJECT_DIR"\n  revision: "' + commit + '"\n}\n';
  checkRevision(metadata, commit);
  assert.throws(() => checkRevision(metadata, 'ab'.repeat(20)), /revision/);
  for (const bad of ['', metadata + metadata, metadata.replace('GIT', 'other'),
    metadata.replace('$PROJECT_DIR', '/local'), metadata.replace(commit, commit.slice(1))]) {
    assert.throws(() => checkRevision(bad, commit), /revision/);
  }
});

test('sign a new release or its exact tag, never local changes under a published version', () => {
  const gradle = '    versionName = "1.2.3"\n';
  const lookup = tag => {
    assert.equal(tag, 'v1.2.3');
    return 'released';
  };
  checkSigningSource(gradle, 'candidate', false, () => '');
  checkSigningSource(gradle, 'released', false, lookup);
  assert.throws(() => checkSigningSource(gradle, 'changed', false, lookup), /different commit/);
  assert.throws(() => checkSigningSource(gradle, 'released', true, lookup), /clean checkout/);
  for (const invalid of ['', gradle + gradle, 'versionName = "custom"']) {
    assert.throws(() => checkSigningSource(invalid, 'released', false, lookup), /version name/);
  }
});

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
    badge.replace("'29'", "'28'"), badge.replace("'37'", "'36'"), badge.replace('1.0.0', '1.4'),
    badge.replace("'7'", "'6'"),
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
  ...['INTERNET', 'ACCESS_NETWORK_STATE', 'CHANGE_NETWORK_STATE', 'ACCESS_LOCAL_NETWORK', 'BLUETOOTH_CONNECT',
    'FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_CONNECTED_DEVICE', 'FOREGROUND_SERVICE_MEDIA_PROJECTION',
    'RECORD_AUDIO', 'POST_NOTIFICATIONS'].map(name => permission('android.permission.' + name)),
  permission('android.permission.CHANGE_WIFI_MULTICAST_STATE') + '\n  A: android:maxSdkVersion(0x11)=36',
  permission('android.permission.WAKE_LOCK') + '\n  A: android:maxSdkVersion(0x11)=29',
  permission(receiver), 'E: permission (line=2)', '  A: android:name(0x01)="' + receiver + '"',
  '  A: android:protectionLevel(0x09)=0x00000002',
  'E: application (line=3)', '  A: android:allowBackup(0x02)=false',
  '  A: android:fullBackupContent(0x03)=false', '  A: android:networkSecurityConfig(0x04)=@0xabc',
  '  E: service (line=4)', '    A: android:name(0x01)="app.lumoremote.MonitorService"',
  '    A: android:exported(0x10)=false', '    A: android:foregroundServiceType(0x12)=0x00000010',
  '  E: service (line=5)', '    A: android:name(0x01)="app.lumoremote.AppCastService"',
  '    A: android:exported(0x10)=false', '    A: android:foregroundServiceType(0x12)=0x00000020',
  '  E: activity (line=5)', '    A: android:name(0x01)="app.lumoremote.MainActivity"',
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
  assert.equal(policy.permissions.length, 13);
  assert.deepEqual(policy.exported, ['app.lumoremote.MainActivity']);
  for (const changed of [
    manifest.replace(permission('android.permission.BLUETOOTH_CONNECT'), ''),
    manifest.replace(permission('android.permission.RECORD_AUDIO'), ''),
    manifest + '\n' + permission('android.permission.WAKE_LOCK'),
    manifest.replace('maxSdkVersion(0x11)=36', 'maxSdkVersion(0x11)=37'),
    manifest.replace('\n  A: android:maxSdkVersion(0x11)=36', ''),
    manifest.replace('maxSdkVersion(0x11)=29', 'maxSdkVersion(0x11)=30'),
    manifest.replace('\n  A: android:maxSdkVersion(0x11)=29', ''),
    manifest.replace('ACCESS_LOCAL_NETWORK', 'RECORD_AUDIO'),
    manifest.replace('0x00000002', '0x00000000'),
    manifest.replace('exported(0x10)=false', 'exported(0x10)=true'),
    manifest.replace('allowBackup(0x02)=false', 'allowBackup(0x02)=true'),
  ]) assert.throws(() => packagedPolicy(changed, resources, () => network));
});

test('Bluetooth control and playback capture do not authorize scanning or a microphone service', () => {
  for (const extra of ['BLUETOOTH_SCAN', 'BLUETOOTH_ADVERTISE', 'FOREGROUND_SERVICE_MICROPHONE',
    'ACCESS_FINE_LOCATION', 'CAMERA']) {
    const changed = manifest + '\n' + permission('android.permission.' + extra);
    assert.throws(() => packagedPolicy(changed, resources, () => network), /Unexpected packaged permissions/);
  }
  for (const type of ['0x00000080', '0x000000a0', '160']) {
    const changed = manifest.replace('0x00000020', type);
    assert.throws(() => packagedPolicy(changed, resources, () => network), /Unexpected foreground service type/);
  }
});

test('only a release with Scan Code has the camera, and it needs it', () => {
  const camera = manifest + '\n' + permission('android.permission.CAMERA');
  assert.equal(packagedPolicy(camera, resources, () => network, true).permissions.length, 14);
  assert.throws(() => packagedPolicy(camera, resources, () => network), /Unexpected packaged permissions/);
  assert.throws(() => packagedPolicy(manifest, resources, () => network, true), /Unexpected packaged permissions/);
  const more = camera + '\n' + permission('android.permission.BLUETOOTH_SCAN');
  assert.throws(() => packagedPolicy(more, resources, () => network, true), /Unexpected packaged permissions/);
  assert.equal(scansCodes('val codeSetupInReleases = true\n'), true);
  assert.equal(scansCodes('// text\nval codeSetupInReleases = false\n'), false);
  for (const other of ['', '// val codeSetupInReleases = true', 'val codeSetupInReleases = debug\n']) {
    assert.throws(() => scansCodes(other), /Missing the switch/);
  }
});

test('network policy is read from the manifest-selected file and denies every cleartext exception', () => {
  assert.throws(() => packagedPolicy(manifest, resources.replace('0xabc', '0xdef'), () => network));
  for (const changed of [
    '', network.replace('false', 'true'),
    network + '\n  E: domain-config (line=3)\n    A: cleartextTrafficPermitted=true',
    network.replace('base-config', 'domain-config'),
  ]) assert.throws(() => packagedPolicy(manifest, resources, () => changed));
});
