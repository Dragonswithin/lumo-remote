// Operates Scan Code in the app on a disposable, already booted emulator, as a person would: taps,
// permission dialogs and the text on the screen. codeSetup.mjs and codeJoint.mjs decide what the TV
// does. Texts come from the app's own resources. SETUP_PICTURES=DIR keeps screenshots.
import assert from 'node:assert/strict';
import {execFile} from 'node:child_process';
import {copyFile, readFile, writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';
import {promisify} from 'node:util';
import {dismissFullScreenTip} from './resilience.mjs';

const exec = promisify(execFile);
const pkg = 'app.lumoremote';
export const scratch = process.env.TMPDIR;
assert(scratch?.startsWith('/var/tmp/'));
export const here = name => fileURLToPath(new URL(name, import.meta.url));
/** What the virtual camera shows the next time that the app opens it. */
const picture = join(scratch, 'setup-code.png');

/** `content` is the code in hex, "text:" and another code's text, or "screen:" and a TV picture. */
export async function draw(name, content) {
  const file = join(scratch, `setup-${name}.png`);
  await exec('java', ['-Djava.awt.headless=true', '-cp', process.env.ZXING_JAR,
    here('./SetupPicture.java'), file, content]);
  return file;
}
export const show = name => copyFile(join(scratch, `setup-${name}.png`), picture);

const run = async (...args) => (await exec(join(process.env.ANDROID_HOME, 'platform-tools/adb'),
  ['-s', 'emulator-5584', ...args], {timeout: 20000, encoding: 'buffer', maxBuffer: 16 << 20})).stdout;
export const shell = async (...args) => (await run('shell', ...args)).toString().trim();
export let api;

const dump = '/data/local/tmp/lumo-code-setup.xml';
export async function ui() {
  await shell('rm', '-f', dump);
  await shell('uiautomator', 'dump', dump).catch(() => {});
  const xml = await shell('cat', dump).catch(() => '');
  return [...xml.matchAll(/<node\b[^>]+>/g)].map(([tag]) =>
    Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([, name, value]) => [name, value])));
}
const matches = (node, label) => label instanceof RegExp ? label.test(node.text) || label.test(node['content-desc'])
  : node.text === label || node['content-desc'] === label;
export async function see(label, limit = 20000) {
  const end = Date.now() + limit;
  let nodes;
  do {
    nodes = await ui();
    if (await dismissFullScreenTip(nodes, touch)) continue;
    const node = nodes.find(row => matches(row, label));
    if (node) return node;
  } while (Date.now() < end);
  const words = nodes.map(row => row.text || row['content-desc']).filter(Boolean);
  console.error('Shown instead:', words.map(word => /^\d{4}$/.test(word) ? '(number)' : word).join(' | '));
  throw Error('Timeout waiting for ' + label);
}
async function touch(node) {
  const [left, top, right, bottom] = node.bounds.match(/\d+/g).map(Number);
  await shell('input', 'tap', String((left + right) >> 1), String((top + bottom) >> 1));
}
export const tap = async (label, limit) => touch(await see(label, limit));
/** Also finds a row further down a long page. */
export async function scrollTo(label) {
  for (let i = 0; i < 6; i++) {
    await delay(500);
    const node = (await ui()).find(row => matches(row, label));
    if (node) return touch(node);
    await shell('input', 'swipe', '540', '1700', '540', '900', '300');
  }
  return tap(label);
}
export async function keep(name) {
  const folder = process.env.SETUP_PICTURES;
  if (folder) await writeFile(join(folder, `${api}-${name}.png`), await run('exec-out', 'screencap', '-p'));
}

export const texts = Object.fromEntries([...(await readFile(here('../../app/src/main/res/values/code_setup.xml'), 'utf8'))
  .matchAll(/<string name="(\w+)">([^<]*)/g)].map(([, name, value]) => [name, value]));
export const until = async (label, check, limit = 20000) => {
  for (const end = Date.now() + limit; Date.now() < end; await delay(50)) if (await check()) return;
  throw Error('Timeout waiting for ' + label);
};
/** Compare opaque files on the disposable emulator. Never ask the app for its saved credentials. */
export async function pairingStamp() {
  assert.equal(await shell('getprop', 'ro.kernel.qemu'), '1');
  const file = 'files/remote.json';
  assert.equal(await shell('run-as', pkg, 'head', '-c', '11', file), 'LumoRemote\x01');
  const stamp = (await shell('run-as', pkg, 'sha256sum', file)).split(' ')[0];
  assert.match(stamp, /^[0-9a-f]{64}$/);
  return stamp;
}

/** The code fixture has at most one TV, always offline. A Bluetooth row means NO_ADDRESS. */
export async function saved() {
  await pairingStamp();
  await stopApp();
  await startApp();
  const first = await see(/^(Settings|Add a TV)$/);
  if (matches(first, 'Settings')) {
    await tap('Settings');
    await scrollTo('Paired devices');
    await see('Add a TV');
  }
  const rows = (await ui()).filter(n => matches(n, / · Open remote$/));
  if (!rows.length) {
    await see('Connect your first device');
    return {count: 0};
  }
  assert.equal(rows.length, 1);
  assert(matches(rows[0], /Bluetooth( · Active)? · Open remote$/));
  return {count: 1, host: '0.0.0.0'};
}

export const startApp = () => shell('am', 'start', '-W', '-n', pkg + '/.MainActivity');
export const stopApp = () => shell('am', 'force-stop', pkg);

/** Neither the TV nor the phone has a network in this flow. */
export async function offline() {
  await shell('svc', 'wifi', 'disable');
  await shell('svc', 'data', 'disable');
  await until('Wi-Fi to end', async () => !(await shell('ip', 'route')));
}

export async function online() {
  await shell('svc', 'wifi', 'enable');
  await until('Wi-Fi', async () => await shell('ip', 'route'), 40000);
}

/** Linux connects 0.0.0.0 to itself. Listens on the TV's port in the emulator and expects no visitor. */
export async function hits(action) {
  const mark = '/data/local/tmp/lumo-hit';
  const visited = async () => (await shell(`[ -e ${mark} ] && echo yes || echo no`)) === 'yes';
  await shell(`rm -f ${mark}; toybox nc -s 127.0.0.1 -p 7345 -L touch ${mark} >/dev/null 2>&1 & echo $! > ${mark}.pid`);
  try {
    await delay(500);
    await shell('echo | toybox nc -w 2 0.0.0.0 7345 >/dev/null 2>&1; true');
    await until('the listener to notice a visitor', visited, 5000);
    await shell('rm', '-f', mark);
    await action();
    assert.equal(await visited(), false);
  } finally {
    await shell(`kill $(cat ${mark}.pid); rm -f ${mark} ${mark}.pid`).catch(() => {});
  }
}

export const back = () => tap(/^(Back|←).*/);

/** From the first start of a new app to the camera picture. Refuses the camera once before allowing it. */
export async function openScan(shown = async () => {}) {
  await startApp();
  await tap('Add a TV');
  if (api >= 37) {
    await tap('Allow nearby devices');
    await tap('Allow');
  }
  await see(texts.code_scan);
  const granted = await shell('dumpsys', 'package', pkg);
  assert(!/CAMERA: granted=true/.test(granted));
  await shown();
  await tap(texts.code_scan);
  await tap(/^Don.t allow$/i);
  if (api < 37) await tap(/^Don.t allow$/i);
  await see(texts.code_access);
  await tap(texts.code_allow);
  await tap(/^While using the app$/i);
  if (api < 37) await tap(/^Allow$/i);
  await see(texts.code_point);
}

/** Checks that this is an emulator, before anything else touches it. */
export async function ready() {
  assert.equal(await shell('getprop', 'ro.kernel.qemu'), '1');
  api = Number(await shell('getprop', 'ro.build.version.sdk'));
}
