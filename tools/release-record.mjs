// Build and identify only Gradle's release APK. The local record is outside source control.
// No passwords, keystore paths, subject names, network access or deployment in the verifier.
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkArchive } from './check-release-privacy.mjs';

const root = fileURLToPath(new URL('../', import.meta.url));
const expected = 'app.lumoremote';
const platformPermissions = new Set([
  'INTERNET', 'ACCESS_NETWORK_STATE', 'CHANGE_NETWORK_STATE', 'ACCESS_LOCAL_NETWORK',
  'BLUETOOTH_CONNECT', 'CHANGE_WIFI_MULTICAST_STATE', 'WAKE_LOCK',
  'FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_CONNECTED_DEVICE', 'FOREGROUND_SERVICE_MEDIA_PROJECTION',
  'RECORD_AUDIO', 'POST_NOTIFICATIONS',
].map(name => 'android.permission.' + name));
// Permissions only older Android versions may get, with the last API level for each. Android 17
// receives multicast for a searching app, and only Android 10 checks for a wake lock permission
// when a cast site's display gets its first window.
const lastApi = { CHANGE_WIFI_MULTICAST_STATE: 36, WAKE_LOCK: 29 };
// Scan Code (docs/bluetooth-setup.md) needs the camera. No release without it may have one.
const codePermission = 'android.permission.CAMERA';
const internalReceiver = expected + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION';

export function releaseOutput(metadata) {
  const [apk] = metadata.elements;
  if (metadata.artifactType.type !== 'APK' || metadata.applicationId !== expected ||
      metadata.variantName !== 'release' || metadata.elements.length !== 1 || apk.type !== 'SINGLE' ||
      !['app-release.apk', 'app-release-unsigned.apk'].includes(apk.outputFile)) {
    throw new Error('Expected a single Lumo Remote APK in the release output.');
  }
  return apk;
}

export function identity(apk, badging) {
  const app = /^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'/m.exec(badging);
  const label = /^application-label:'([^']+)'/m.exec(badging)?.[1];
  const launcher = /^launchable-activity: name='([^']+)'\s+label='([^']*)'/m.exec(badging);
  if (app?.[1] !== expected || label !== 'Lumo Remote' || launcher?.[1] !== expected + '.MainActivity' ||
      (launcher[2] && launcher[2] !== label) || /^application-debuggable/m.test(badging) ||
      !/^minSdkVersion:'29'$/m.test(badging) || !/^targetSdkVersion:'37'$/m.test(badging) ||
      Number(app[2]) !== apk.versionCode || app[3] !== apk.versionName) {
    throw new Error('Package, launcher, SDKs or version do not match this release.');
  }
  return { applicationId: app[1], label, buildType: 'release', versionName: app[3], versionCode: Number(app[2]) };
}

export function signing(apk, result, expectedSigner) {
  if (result.error) throw result.error;
  if (apk.outputFile === 'app-release-unsigned.apk' && !expectedSigner && result.status === 1 &&
      result.stderr.trim() === 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF') {
    return { signingStatus: 'unsigned', signerSha256: null };
  }
  // Build Tools 37 prints the signing scheme in each label. One signer can cover several schemes.
  const label = /^(Signer #1|V\d+(?:\.\d+)? Signer:) certificate SHA-256 digest: ([0-9a-f]{64})$/i;
  const lines = result.stdout.split(/\r?\n/);
  const counts = lines.filter(line => line.startsWith('Number of signers:'));
  const certificates = lines.filter(line => line.includes(' certificate SHA-256 digest:'))
    .map(line => label.exec(line));
  if (apk.outputFile !== 'app-release.apk' || result.status !== 0 ||
      counts.length !== 1 || counts[0] !== 'Number of signers: 1' || !certificates.length ||
      certificates.some(cert => !cert || cert[2].toLowerCase() !== expectedSigner?.toLowerCase()) ||
      new Set(certificates.map(cert => cert[1])).size !== certificates.length) {
    throw new Error('Expected one valid release signature matching the supplied SHA-256 fingerprint.');
  }
  return { signingStatus: 'verified', signerSha256: certificates[0][2].toLowerCase() };
}

// Whether this source builds releases with Scan Code. The switch has to be there once.
export function scansCodes(gradle) {
  const values = [...gradle.matchAll(/^val codeSetupInReleases = (true|false)$/gm)];
  if (values.length !== 1) throw new Error('Missing the switch for Scan Code.');
  return values[0][1] === 'true';
}

// Read Build Tools 37's compiled XML, including library declarations and R8-renamed resources.
export function packagedPolicy(manifest, resources, xml, withCodes = false) {
  const allowed = new Set([...platformPermissions, ...(withCodes ? [codePermission] : [])]);
  const nodes = manifest.split(/^\s*E: /m);
  const name = node => /android:name\([^)]*\)="([^"]+)"/.exec(node)?.[1];
  const permissions = nodes.filter(node => node.startsWith('uses-permission')).map(name);
  const declared = nodes.filter(node => node.startsWith('permission '));
  const internal = permissions.includes(internalReceiver);
  const limited = ([permission, api]) => new RegExp('android:maxSdkVersion\\([^)]*\\)=' + api + '\\b').test(
    nodes.find(node => node.startsWith('uses-permission') && name(node) === 'android.permission.' + permission) ?? '');
  if (permissions.length !== allowed.size + Number(internal) ||
      [...allowed].some(value => !permissions.includes(value)) ||
      permissions.some(value => !allowed.has(value) && value !== internalReceiver) ||
      !Object.entries(lastApi).every(limited) ||
      declared.length !== Number(internal) ||
      internal && (name(declared[0]) !== internalReceiver ||
        !/android:protectionLevel\([^)]*\)=0x00000002\b/.test(declared[0]))) {
    throw new Error('Unexpected packaged permissions or receiver protection.');
  }
  const components = nodes.filter(node => /^(activity|activity-alias|provider|receiver|service) /.test(node));
  // RECORD_AUDIO covers approved playback capture. Only connectedDevice (0x10) and
  // mediaProjection (0x20) are expected. Reject extra bits even on a private service.
  for (const service of components.filter(node => node.startsWith('service '))) {
    if (!service.includes('android:foregroundServiceType')) continue;
    const type = /android:foregroundServiceType\([^)]*\)=(\S+)/.exec(service)?.[1];
    if (![0x10, 0x20].includes(Number(type))) throw new Error('Unexpected foreground service type.');
  }
  const exported = components.filter(node => !/android:exported\([^)]*\)=false\b/.test(node));
  if (exported.length !== 1 || name(exported[0]) !== expected + '.MainActivity' ||
      !/android:exported\([^)]*\)=true\b/.test(exported[0])) {
    throw new Error('Only the launcher may be exported.');
  }
  const app = nodes.find(node => node.startsWith('application ')) ?? '';
  if (!/android:allowBackup\([^)]*\)=false\b/.test(app) || !/android:fullBackupContent\([^)]*\)=false\b/.test(app)) {
    throw new Error('App backup must be disabled.');
  }
  const config = /android:networkSecurityConfig\([^)]*\)=@(0x[0-9a-f]+)/.exec(app)?.[1];
  const files = [...resources.matchAll(/resource (0x[0-9a-f]+) xml\/network_security_config\s+\(\) \(file\) (\S+)/g)];
  if (files.length !== 1 || files[0][1] !== config) throw new Error('Missing network security configuration.');
  const network = xml(files[0][2]);
  const bases = network.split(/^\s*E: /m).filter(node => /^base-config\b/.test(node));
  if (bases.length !== 1 || !/cleartextTrafficPermitted=false\b/.test(bases[0]) ||
      /cleartextTrafficPermitted=true\b/.test(network)) {
    throw new Error('Cleartext traffic must be disabled.');
  }
  return { permissions, exported: exported.map(name), allowBackup: false, cleartextTrafficPermitted: false };
}

// AGP embeds the commit in the signed APK. A checkout without Git metadata cannot establish it.
export function checkRevision(text, expectedRevision) {
  const expected = 'repositories { system: GIT local_root_path: "$PROJECT_DIR" revision: "' + expectedRevision + '" }';
  if (!/^[0-9a-f]{40}$/.test(expectedRevision) || text.trim().replace(/\s+/g, ' ') !== expected) {
    throw new Error('APK source revision is missing or does not match the release commit.');
  }
}

export function checkApkRevision(path, expectedRevision) {
  const text = execFileSync('unzip', ['-p', path, 'META-INF/version-control-info.textproto'], {
    encoding: 'utf8', maxBuffer: 4096, timeout: 10000,
  });
  checkRevision(text, expectedRevision);
}

// Run before Gradle so a local edit cannot be signed as a release we already shipped.
export function checkSigningSource(gradle, revision, dirty, taggedRevision) {
  if (dirty) throw new Error('Sign only a clean checkout of the public release source.');
  const names = [...gradle.matchAll(/^\s*versionName\s*=\s*"(\d+\.\d+\.\d+)"\s*$/gm)];
  if (names.length !== 1) throw new Error('Expected one release version name.');
  const released = taggedRevision('v' + names[0][1]);
  if (released && released !== revision) {
    throw new Error('This version already has a release tag on a different commit.');
  }
}

function build() {
  const expectedSigner = process.argv[2];
  if (process.argv.length > 3 || (expectedSigner !== undefined && !/^[0-9a-f]{64}$/i.test(expectedSigner))) {
    throw new Error('Usage: node tools/release-record.mjs [expected-certificate-sha256]');
  }
  const sdk = process.env.ANDROID_HOME;
  if (!sdk) throw new Error('Set ANDROID_HOME to the Android SDK directory.');
  const tools = join(sdk, 'build-tools', '37.0.0');
  const read = (command, ...args) => execFileSync(command, args, { cwd: root, encoding: 'utf8' }).trim();
  const revision = read('git', 'rev-parse', 'HEAD');
  const dirty = () => read('git', 'status', '--porcelain').length !== 0;
  const startedDirty = dirty();
  const gradle = readFileSync(join(root, 'app/build.gradle.kts'), 'utf8');
  if (process.env.REMOTE_RELEASE_STORE_FILE && !expectedSigner) {
    throw new Error('Provide the expected certificate fingerprint for a signed build.');
  }
  if (expectedSigner) {
    checkSigningSource(gradle, revision, startedDirty, tag =>
      read('git', 'tag', '--list', tag) && read('git', 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}'));
  }
  execFileSync('./gradlew', ['assembleRelease'], { cwd: root, stdio: 'inherit' });
  const folder = join(root, 'app/build/outputs/apk/release');
  const apk = releaseOutput(JSON.parse(readFileSync(join(folder, 'output-metadata.json'), 'utf8')));
  const path = join(folder, apk.outputFile);
  if (realpathSync(path) !== path) throw new Error('Unexpected release artifact location.');
  const digest = () => createHash('sha256').update(readFileSync(path)).digest('hex');
  const sha256 = digest();
  checkArchive(path);
  const dump = (...args) => read(join(tools, 'aapt2'), 'dump', ...args, path);
  const xml = file => dump('xmltree', '--file', file);
  const info = identity(apk, dump('badging'));
  const withCodes = scansCodes(gradle);
  const policy = packagedPolicy(xml('AndroidManifest.xml'), dump('resources'), xml, withCodes);
  const signer = signing(apk, spawnSync(join(tools, 'apksigner'),
    ['verify', '--verbose', '--print-certs', path], { encoding: 'utf8' }), expectedSigner);
  if (expectedSigner) checkApkRevision(path, revision);
  if (digest() !== sha256 || read('git', 'rev-parse', 'HEAD') !== revision || (expectedSigner && dirty())) {
    throw new Error('APK or source revision changed during verification.');
  }
  const record = {
    ...info, ...policy, ...signer, revision, dirty: startedDirty || dirty(), file: apk.outputFile, sha256,
  };
  const reports = join(root, 'app/build/reports/release');
  mkdirSync(reports, { recursive: true });
  writeFileSync(join(reports, sha256 + '.json'), JSON.stringify(record, null, 2) + '\n');
  console.log(JSON.stringify(record, null, 2));
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) build();
