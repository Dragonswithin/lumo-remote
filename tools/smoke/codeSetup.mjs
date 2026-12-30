// Runs Scan Code on a disposable, already booted emulator against the simulated TV in setupTv.mjs,
// over netsim's virtual radio. Every row of "When something goes wrong" in docs/bluetooth-setup.md
// is a step here. The virtual camera shows the code, so the app's real camera, reader, Bluetooth and
// TLS code runs. Nothing leaves loopback. Android 14 or newer, both APKs installed, no permission
// granted. bluetooth_hci.md explains the namespace and the emulator options. Also needed:
//   -camera-back imagefile:$TMPDIR/setup-code.png, drawn by `node codeSetup.mjs --draw` before boot
//   ZXING_JAR, the ZXing core jar from the Gradle cache
// SETUP_PICTURES=DIR keeps screenshots of the main steps.
import assert from 'node:assert/strict';
import {execFile, spawn} from 'node:child_process';
import {existsSync} from 'node:fs';
import {copyFile, readFile, rm, writeFile} from 'node:fs/promises';
import {request} from 'node:https';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';
import {promisify} from 'node:util';
import {createHash, X509Certificate} from 'node:crypto';
import {startDevices} from './devices.mjs';
import {dismissFullScreenTip} from './resilience.mjs';
import {codeBytes, SetupRules, startSetupTv} from './setupTv.mjs';

const exec = promisify(execFile);
const pkg = 'app.lumoremote';
const scratch = process.env.TMPDIR;
assert(scratch?.startsWith('/var/tmp/'));
const here = name => fileURLToPath(new URL(name, import.meta.url));
const picture = join(scratch, 'setup-code.png');
const radioOff = join(scratch, 'setup-radio-off');
// Synthetic and the same for every Show Code, because the virtual camera shows a fixed picture.
const secret = createHash('sha256').update('synthetic setup secret').digest().subarray(0, 16);
const address = 'C1:02:03:04:05:06';

async function certificate(name) {
  const [key, cert] = ['key', 'crt'].map(end => join(scratch, `setup-${name}.${end}`));
  if (!existsSync(cert)) await exec('openssl', ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
    '-nodes', '-days', '1', '-subj', '/CN=Lumo TV', '-keyout', key, '-out', cert]);
  return {key: await readFile(key), cert: await readFile(cert)};
}

async function draw(name, content) {
  const file = join(scratch, `setup-${name}.png`);
  await exec('java', ['-cp', process.env.ZXING_JAR, here('./SetupPicture.java'), file, content]);
  return file;
}

const tls = await certificate('tv');
const der = new X509Certificate(tls.cert).raw;
if (process.argv[2] === '--draw') {
  const code = {address, psm: 129, secret, certificate: der};
  await draw('good', codeBytes(code).toString('hex'));
  await draw('newer', codeBytes({...code, version: 2}).toString('hex'));
  await draw('other', 'text:https://example.com/');
  await copyFile(join(scratch, 'setup-other.png'), picture);
  process.exit(0);
}

const run = async (...args) => (await exec(join(process.env.ANDROID_HOME, 'platform-tools/adb'),
  ['-s', 'emulator-5584', ...args], {timeout: 20000, encoding: 'buffer', maxBuffer: 16 << 20})).stdout;
const shell = async (...args) => (await run('shell', ...args)).toString().trim();
assert.equal(await shell('getprop', 'ro.kernel.qemu'), '1');
const api = Number(await shell('getprop', 'ro.build.version.sdk'));

const dump = '/data/local/tmp/lumo-code-setup.xml';
async function ui() {
  await shell('rm', '-f', dump);
  await shell('uiautomator', 'dump', dump).catch(() => {});
  const xml = await shell('cat', dump).catch(() => '');
  return [...xml.matchAll(/<node\b[^>]+>/g)].map(([tag]) =>
    Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([, name, value]) => [name, value])));
}
const matches = (node, label) => label instanceof RegExp ? label.test(node.text) || label.test(node['content-desc'])
  : node.text === label || node['content-desc'] === label;
async function see(label, limit = 20000) {
  const end = Date.now() + limit;
  let nodes;
  do {
    nodes = await ui();
    if (await dismissFullScreenTip(nodes, touch)) continue;
    const node = nodes.find(row => matches(row, label));
    if (node) return node;
  } while (Date.now() < end);
  console.error('Shown instead:', nodes.map(row => row.text || row['content-desc']).filter(Boolean).join(' | '));
  throw Error('Timeout waiting for ' + label);
}
async function touch(node) {
  const [left, top, right, bottom] = node.bounds.match(/\d+/g).map(Number);
  await shell('input', 'tap', String((left + right) >> 1), String((top + bottom) >> 1));
}
const tap = async (label, limit) => touch(await see(label, limit));
/** Also finds a row further down a long page. */
async function scrollTo(label) {
  for (let i = 0; i < 6; i++) {
    await delay(500);
    const node = (await ui()).find(row => matches(row, label));
    if (node) return touch(node);
    await shell('input', 'swipe', '540', '1700', '540', '900', '300');
  }
  return tap(label);
}
async function keep(name) {
  const folder = process.env.SETUP_PICTURES;
  if (folder) await writeFile(join(folder, `${api}-${name}.png`), await run('exec-out', 'screencap', '-p'));
}

const devices = await startDevices(tls, {tv: 17345, bar: 0});
devices.saveTestWifi('tv');
const agent = (method, path, body, auth) => new Promise((resolve, reject) => {
  const call = request({host: '127.0.0.1', port: 17345, method, path, rejectUnauthorized: false,
    headers: {AUTH: auth, 'Content-Type': 'application/json', 'X-Virtual-LE': '1'}}, async reply => {
    let answer = '';
    for await (const part of reply) answer += part;
    resolve(answer);
  });
  call.once('error', reject).end(body || undefined);
});
// The ordinary remote answers come from the shared TV simulator with its own key.
const start = JSON.parse(await agent('PUT', '/pairing/start', '{"DEVICE_ID":"x","DEVICE_NAME":"x"}', ''));
const paired = JSON.parse(await agent('PUT', '/pairing/pair', JSON.stringify({DEVICE_ID: 'x', DEVICE_NAME: 'x',
  CHALLENGE_TYPE: 1, PAIRING_REQ_TOKEN: start.ITEM.PAIRING_REQ_TOKEN, RESPONSE_VALUE: '0123'}), ''));
const ordinary = (method, path, body) => path === '/lumo/bluetooth'
  ? JSON.stringify({STATUS: {RESULT: 'SUCCESS'}, ITEM: {ENABLED: true, ADDRESS: address, ADDRESS_TYPE: 'random', PSM: 129, VERSION: 1}})
  : agent(method, path, body, paired.ITEM.AUTH_TOKEN);

const rules = new SetupRules({tv: {NAME: 'Living room', MODEL: 'Test Display', SERIAL: 'fixture-a'}});
const faults = {};
let seen = [];
const server = await startSetupTv({port: 17347, ...tls, rules, ordinary, faults,
  seen: (op, answer) => seen.push(op ? `${op}:${answer}` : answer)});
const radio = spawn('python3', ['-I', '-B', '-u', here('./setup_radio.py')], {stdio: 'inherit'});

const texts = Object.fromEntries([...(await readFile(here('../../app/src/main/res/values/code_setup.xml'), 'utf8'))
  .matchAll(/<string name="(\w+)">([^<]*)/g)].map(([, name, value]) => [name, value]));
const until = async (label, check, limit = 20000) => {
  for (const end = Date.now() + limit; Date.now() < end; await delay(50)) if (await check()) return;
  throw Error('Timeout waiting for ' + label);
};
const saved = async () => JSON.parse(await shell('run-as', pkg, 'cat', 'files/remote.json').catch(() => '') || '{}').devices ?? [];
const steps = [];
async function step(name, action) {
  seen = [];
  faults.next = null;
  const began = performance.now();
  await action();
  steps.push(name);
  console.log(`ok ${name} ${Math.round(performance.now() - began)} ms`);
}
/** The TV shows its code, the phone reads it, and an ended attempt shows `text`. */
async function attempt(text, limit) {
  await tap(texts.code_scan, limit);
  if (text) await see(text, 40000);
}
const asked = () => until('the question', () => rules.question && !rules.question.answer);

let failed = false;
try {
  await until('the virtual radio', () => existsSync(join(scratch, 'setup-radio-ready')));
  // The whole flow has to work on a phone without any network.
  await shell('svc', 'wifi', 'disable');
  await shell('svc', 'data', 'disable');
  await until('Wi-Fi to end', async () => !(await shell('ip', 'route')));
  await shell('am', 'start', '-W', '-n', pkg + '/.MainActivity');
  await step('camera and Nearby devices are asked for only after Scan Code', async () => {
    await tap('Add a TV');
    if (api >= 37) {
      await tap('Allow nearby devices');
      await tap('Allow');
    }
    const row = await see(texts.code_scan);
    assert(row);
    const grants = async () => (await shell('dumpsys', 'package', pkg)).match(/(CAMERA|BLUETOOTH_CONNECT): granted=true/g) ?? [];
    assert(!(await grants()).some(line => line.startsWith('CAMERA')));
    await keep('add');
    await tap(texts.code_scan);
    await tap(/^Don.t allow$/i);
    if (api < 37) await tap(/^Don.t allow$/i);
    await see(texts.code_access);
    await tap(texts.code_allow);
    await tap(/^While using the app$/i);
    if (api < 37) await tap(/^Allow$/i);
    await see(texts.code_point);
  });
  await step('another QR code keeps the camera open', async () => {
    await see(texts.code_other);
    await see(texts.code_point);
    await keep('other');
    assert.deepEqual(seen, []);
  });
  const show = async name => {
    await copyFile(join(scratch, `setup-${name}.png`), picture);
    await tap(/^(Back|←).*/);
  };
  await step('a later version asks for an update', async () => {
    await show('newer');
    await attempt(texts.code_newer);
  });
  await step('a closed code', async () => {
    await copyFile(join(scratch, 'setup-good.png'), picture);
    await attempt(texts.code_ended);
    assert.deepEqual(seen, ['PROVE:BLOCKED']);
  });
  await step('another certificate stops before any request', async () => {
    rules.showCode(secret);
    server.setSecureContext(await certificate('else'));
    await attempt(texts.code_other_tv);
    server.setSecureContext(tls);
    assert.deepEqual(seen, []);
  });
  await step('three wrong proofs end the code', async () => {
    rules.showCode(Buffer.alloc(16));
    for (const answer of ['CHALLENGE_INCORRECT', 'CHALLENGE_INCORRECT', 'MAX_CHALLENGES_EXCEEDED']) {
      seen = [];
      await attempt(texts.code_ended);
      assert.deepEqual(seen, ['PROVE:' + answer]);
    }
    assert.equal(rules.live(), null);
  });
  await step('another phone was faster', async () => {
    rules.showCode(secret);
    rules.question = {link: {}, number: '0000', until: Date.now() + 60000, answer: null};
    rules.code = null;
    await attempt(texts.code_busy);
    rules.close();
    seen = [];
    await attempt(texts.code_ended);
    assert.deepEqual(seen, ['PROVE:BLOCKED']);
  });
  await step('no link for 15 s', async () => {
    rules.showCode(secret);
    await writeFile(radioOff, '');
    await attempt(texts.code_unreachable);
    await rm(radioOff);
    assert.deepEqual(seen, []);
  });
  await step('a full device list', async () => {
    rules.showCode(secret);
    rules.most = 0;
    await attempt(texts.code_full);
    rules.most = 100;
  });
  await step('a link lost before the proof is replaced, then Don’t Allow', async () => {
    rules.showCode(secret);
    let first = true;
    faults.next = message => message.OP === 'PROVE' && first ? (first = false, 'drop') : null;
    await attempt();
    await asked();
    await see(rules.question.number);
    await see(texts.code_compare.replace('%1$s', rules.question.number));
    await keep('number');
    rules.answer(false);
    await see(texts.code_denied);
    assert.equal(first, false);
  });
  await step('a minute without an answer', async () => {
    rules.showCode(secret);
    rules.questionMs = 5000;
    await attempt(texts.code_denied);
    rules.questionMs = 60000;
  });
  await step('a link lost during the question', async () => {
    rules.showCode(secret);
    await attempt();
    await asked();
    faults.next = message => message.OP === 'WAIT' ? 'drop' : null;
    await see(texts.code_lost);
    await until('the question to close', () => !rules.question);
  });
  await step('Back on the phone closes the question', async () => {
    rules.showCode(secret);
    await attempt();
    await asked();
    await shell('input', 'keyevent', 'KEYCODE_BACK');
    await until('CANCEL', () => seen.at(-1) === 'CANCEL:CLOSED');
    assert.equal(rules.open, false);
  });
  await step('leaving the app closes the question', async () => {
    rules.showCode(secret);
    await attempt();
    await asked();
    await shell('input', 'keyevent', 'KEYCODE_HOME');
    await until('CANCEL', () => seen.at(-1) === 'CANCEL:CLOSED');
    await shell('am', 'start', '-W', '-n', pkg + '/.MainActivity');
    await see(texts.code_lost);
  });
  assert.equal(rules.phones.size, 0);
  assert.equal((await saved()).length, 0);
  await step('Allow, with a busy TV and the answer to FINISH lost once', async () => {
    rules.showCode(secret);
    await attempt();
    await asked();
    // The first WAIT and the second FINISH meet a busy TV. The first FINISH is applied without an answer.
    const plan = {WAIT: ['busy'], FINISH: ['mute', 'busy']};
    faults.next = message => plan[message.OP]?.shift();
    await until('the busy answer', () => !plan.WAIT.length);
    rules.answer(true);
    await see(texts.code_ready);
    await keep('ready');
    assert.deepEqual(seen.filter(line => line.startsWith('FINISH')), ['FINISH:PAIRED', 'FINISH:BUSY', 'FINISH:PAIRED']);
    const [tv, ...others] = await saved();
    assert.equal(others.length, 0);
    assert.equal(tv.host, '0.0.0.0');
    assert.equal(tv.auth, [...rules.phones.values()][0].key);
    assert.equal(tv.pin, createHash('sha256').update(der).digest('hex'));
  });
  await step('the new remote works without Wi-Fi and finishes the key', async () => {
    await tap('Open TV remote');
    await until('the first ordinary request', () => [...rules.phones.values()][0].finished);
    const before = devices.keys.length;
    await tap('Info');
    await until('the key', () => devices.keys.length > before);
    await keep('remote');
  });
  await step('a paired phone gets BUSY during setup and returns afterwards', async () => {
    rules.showCode(secret);
    seen = [];
    await until('BUSY', () => seen.includes('BUSY'), 30000);
    rules.close();
    seen = [];
    await until('its return', () => seen.includes('SUCCESS'), 30000);
  });
  await step('pairing again asks first and replaces the key only at the end', async () => {
    const old = [...rules.phones.values()][0].key;
    await shell('am', 'force-stop', pkg);
    await shell('am', 'start', '-W', '-n', pkg + '/.MainActivity');
    await until('the saved pairing', () => seen.includes('SUCCESS'), 30000);
    await tap('Settings');
    await scrollTo('Paired devices');
    await scrollTo('Add a TV');
    await scrollTo(texts.code_scan);
    await see(texts.code_known);
    await keep('known');
    rules.showCode(secret);
    await tap('Pair again');
    await asked();
    assert.equal(rules.question.known, true);
    assert.equal([...rules.phones.values()][0].key, old);
    rules.answer(true);
    await see(texts.code_ready);
    const rows = await saved();
    assert.equal(rows.length, 1);
    assert.equal(rows[0].auth, [...rules.phones.values()][0].key);
    assert.notEqual(rows[0].auth, old);
  });
  console.log(`PASS ${steps.length} steps on API ${api}`);
} catch (error) {
  failed = true;
  console.error('FAIL after', steps.at(-1) ?? 'start', '-', error.message, 'seen', seen.slice(-6).join(' '));
  await keep('failed');
} finally {
  radio.kill('SIGTERM');
  server.close();
  devices.close();
}
process.exit(failed ? 1 : 0);
