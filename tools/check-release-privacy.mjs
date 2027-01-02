// Check a locally built APK or Play bundle for accidentally packaged private data.
// Read only. Keep file contents, paths and matched values out of diagnostics.
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const privateFiles = [
  /(?:^|\/)(?:app-icons\/|shared_prefs\/|local\.properties$|\.env(?:\.|$))/i,
  /(?:^|\/)(?:remote|app-catalog|tv-settings|soundbar-settings|settings-import)\.json(?:\.|$)/i,
  /(?:^|\/)(?:lumo-remote-settings-[^/]+\.json|tv_pairing\.xml)(?:\.|$)/i,
  /\.(?:jks|p12|pfx|keystore|key|kdbx|log|db|sqlite3?)$/i,
];
const privateText = [
  /-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----/,
  /(?:\/(?:home|Users)\/[\w.-]+\/|[A-Z]:\\Users\\[\w.-]+\\)/i,
  /(?:claude\.ai\/(?:code|chat)\/|chatgpt\.com\/(?:c|codex)\/|(?:Claude|Codex)-Session:)/i,
  /https?:\/\/[\w.%+-]+:[\w.%+-]+@/i,
  /\b(?:192\.168|172\.(?:1[6-9]|2\d|3[01])|10\.\d{1,3})\.\d{1,3}\.\d{1,3}\b/,
];

export function checkContents(entries, contents) {
  if (entries.length === 0 || entries.some(name => privateFiles.some(pattern => pattern.test(name)))) {
    throw new Error('Unexpected private file in the release archive.');
  }
  // Android string pools can use UTF-8 or UTF-16LE at either byte alignment.
  const matches = text => privateText.some(pattern => pattern.test(text));
  if (matches(contents.toString('latin1')) || matches(contents.toString('utf16le')) ||
      matches(contents.subarray(1).toString('utf16le'))) {
    throw new Error('Possible private data in the release archive. Review the release inputs.');
  }
}

// PackagePrivacyPolicy omits the title and strips bold markers and list prefixes.
// APK resource tables can contain either UTF-8 or UTF-16. Play bundles use protobuf.
export function checkPolicy(resources, markdown) {
  const items = markdown.split(/\r?\n/).filter(line => line.trim() && !line.startsWith('# '))
    .map(line => line.replaceAll('**', '').replace(/^- /, ''));
  if (!items.length || items.some(item =>
    !resources.includes(item, 'utf8') && !resources.includes(Buffer.from(item, 'utf16le')))) {
    throw new Error('Release resources are missing part of the source privacy policy.');
  }
}

function openArchive(path) {
  const unzip = (mode, ...files) => {
    const result = spawnSync('unzip', [mode, resolve(path), ...files], {
      maxBuffer: 128 * 1024 * 1024, timeout: 30000,
    });
    if (result.status !== 0 || !result.stdout?.length) throw new Error('Could not inspect the release with unzip.');
    return result.stdout;
  };
  const entries = unzip('-Z1').toString('utf8').trimEnd().split(/\r?\n/);
  return { entries, read: (...names) => unzip('-p', ...names) };
}

// AGP puts code and assets in different directories in a bundle. Only the APK adds dexopt profiles here.
export function checkDelivery(apk, bundle) {
  const revision = 'META-INF/version-control-info.textproto';
  const shipped = name => /^(?:classes\d*\.dex|assets\/.+|lib\/.+\.so)$/.test(name);
  const files = apk.entries.filter(name => shipped(name) && !/^assets\/dexopt\/baseline\.profm?$/.test(name));
  const bundled = bundle.entries.filter(name => /^(?:[^/]+)\/(?:dex\/.*\.dex|assets\/.+|lib\/.+\.so)$/.test(name));
  const matches = (name, other) => apk.read(name).equals(bundle.read(other));
  if (!files.includes('classes.dex') || !apk.entries.includes(revision) ||
      !bundle.entries.includes('base/root/' + revision) || !matches(revision, 'base/root/' + revision) ||
      files.length !== bundled.length || files.some(name => {
        const other = (/^classes\d*\.dex$/.test(name) ? 'base/dex/' : 'base/') + name;
        return !bundled.includes(other) || !matches(name, other);
      })) {
    throw new Error('Play bundle and APK differ in code, assets or source revision.');
  }
}

export function checkArchive(path, referenceApk) {
  const archive = openArchive(path);
  const { entries, read } = archive;
  checkContents(entries, read());
  const tables = entries.filter(name => name === 'resources.arsc' || name === 'base/resources.pb');
  if (tables.length !== 1) throw new Error('Expected one base resource table in the APK or Play bundle.');
  checkPolicy(read(tables[0]), readFileSync(new URL('../PRIVACY.md', import.meta.url), 'utf8'));
  if (referenceApk) checkDelivery(openArchive(referenceApk), archive);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (![3, 4].includes(process.argv.length)) {
    throw new Error('Usage: node tools/check-release-privacy.mjs APK_OR_BUNDLE [REFERENCE_APK_FOR_BUNDLE]');
  }
  checkArchive(process.argv[2], process.argv[3]);
  if (process.argv[3]) console.log('Play bundle matches the APK’s compiled code, assets and source revision.');
  console.log('Release privacy checks passed.');
}
