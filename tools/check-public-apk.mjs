// Check an Android download against GitHub's latest public release and the project certificate.
// Only public release and tag metadata is requested. No upload, device access, signing or installation.
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkApkRevision, signing } from './release-record.mjs';

const repository = 'Dragonswithin/lumo-remote';
const certificate = '48a0b6ccda6a341b38a09485e068f0195a97651b401db983f804853761e1b106';

export function publishedApk(release, bytes, verification) {
  const files = release.assets.filter(asset => asset.name === 'Lumo-Remote.apk');
  const digest = createHash('sha256').update(bytes).digest('hex');
  if (release.isDraft !== false || release.isPrerelease !== false || !/^v\d+\.\d+\.\d+$/.test(release.tagName) ||
      files.length !== 1 || files[0].state !== 'uploaded' || files[0].size !== bytes.length ||
      files[0].digest !== 'sha256:' + digest) {
    throw new Error('The file does not match the latest public Lumo Remote APK on GitHub.');
  }
  signing({ outputFile: 'app-release.apk' }, verification, certificate);
  return { tag: release.tagName, sha256: digest };
}

function check() {
  const sdk = process.env.ANDROID_HOME;
  if (process.argv.length !== 3 || !sdk) {
    throw new Error('Set ANDROID_HOME and run node tools/check-public-apk.mjs PATH_TO_APK.');
  }
  const path = resolve(process.argv[2]);
  const release = JSON.parse(execFileSync('gh', [
    'release', 'view', '--repo', repository, '--json', 'tagName,isDraft,isPrerelease,assets',
  ], { encoding: 'utf8', timeout: 30000 }));
  const bytes = readFileSync(path);
  const verification = spawnSync(join(sdk, 'build-tools', '37.0.0', 'apksigner'),
    ['verify', '--verbose', '--print-certs', path], { encoding: 'utf8', timeout: 30000 });
  const { tag, sha256 } = publishedApk(release, bytes, verification);
  const revision = execFileSync('gh', [
    'api', 'repos/' + repository + '/commits/refs/tags/' + tag, '--jq', '.sha',
  ], { encoding: 'utf8', timeout: 30000 }).trim();
  checkApkRevision(path, revision);
  if (!readFileSync(path).equals(bytes)) throw new Error('APK changed during verification.');
  console.log('Verified signed APK source revision ' + revision);
  console.log(`Verified public Lumo Remote ${tag}, SHA-256 ${sha256}`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) check();
