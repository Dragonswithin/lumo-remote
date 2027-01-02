// Check a locally built APK or Play bundle for accidentally packaged private data.
// Read only. Keep file contents, paths and matched values out of diagnostics.
import { spawnSync } from 'node:child_process';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const privateFiles = [
  /(?:^|\/)(?:app-icons\/|remote\.json$|app-catalog\.json$|local\.properties$|\.env(?:\.|$))/i,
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

export function checkArchive(path) {
  const unzip = mode => {
    const result = spawnSync('unzip', [mode, resolve(path)], { maxBuffer: 128 * 1024 * 1024, timeout: 30000 });
    if (result.status !== 0 || !result.stdout?.length) throw new Error('Could not inspect the release with unzip.');
    return result.stdout;
  };
  const entries = unzip('-Z1').toString('utf8').trimEnd().split(/\r?\n/);
  checkContents(entries, unzip('-p'));
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.length !== 3) throw new Error('Usage: node tools/check-release-privacy.mjs APK_OR_BUNDLE');
  checkArchive(process.argv[2]);
  console.log('Release privacy checks passed.');
}
