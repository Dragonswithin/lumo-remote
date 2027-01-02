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
import {readFile, rm, writeFile} from 'node:fs/promises';
import {request} from 'node:https';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {promisify} from 'node:util';
import {createHash, X509Certificate} from 'node:crypto';
import {startDevices} from './devices.mjs';
import {
  api, back, draw, here, hits, keep, offline, online, openScan, pairingStamp, ready, saved, scratch, scrollTo, see, shell, show,
  startApp, stopApp, tap, texts, ui, until,
} from './setupPhone.mjs';
import {codeBytes, SetupRules, startSetupTv} from './setupTv.mjs';

const exec = promisify(execFile);
const radioOff = join(scratch, 'setup-radio-off');
// Synthetic and the same for every Show Code, because the virtual camera shows a fixed picture.
const secret = createHash('sha256').update('synthetic setup secret').digest().subarray(0, 16);
const address = 'C1:02:03:04:05:06';
const pairAgain = 'Pair this device again to restore access.';
const shows = async label => (await ui()).some(node => node.text === label);

async function certificate(name) {
  const [key, cert] = ['key', 'crt'].map(end => join(scratch, `setup-${name}.${end}`));
  if (!existsSync(cert)) await exec('openssl', ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
    '-nodes', '-days', '1', '-subj', '/CN=Lumo TV', '-keyout', key, '-out', cert]);
  return {key: await readFile(key), cert: await readFile(cert)};
}

const tls = await certificate('tv');
const der = new X509Certificate(tls.cert).raw;
if (process.argv[2] === '--draw') {
  const code = {address, psm: 129, secret, certificate: der};
  await draw('good', codeBytes(code).toString('hex'));
  await draw('newer', codeBytes({...code, version: 2}).toString('hex'));
  await draw('other', 'text:https://example.com/');
  await show('other');
  process.exit(0);
}
await ready();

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
const phone = () => [...rules.phones.values()][0];
const asked = () => until('the question', () => rules.question && !rules.question.answer);

let failed = false;
try {
  await until('the virtual radio', () => existsSync(join(scratch, 'setup-radio-ready')));
  // The whole flow has to work on a phone without any network.
  await offline();
  await step('camera and Nearby devices are asked for only after Scan Code', () => openScan(() => keep('add')));
  const initial = await pairingStamp();
  await step('another QR code keeps the camera open', async () => {
    await see(texts.code_other);
    await see(texts.code_point);
    await keep('other');
    assert.deepEqual(seen, []);
  });
  await step('a later version asks for an update', async () => {
    await show('newer');
    await back();
    await attempt(texts.code_newer);
  });
  await step('a closed code', async () => {
    await show('good');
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
    await attempt(texts.code_ended);
    assert.deepEqual(seen, ['PROVE:BLOCKED']);
    assert(rules.asking());
    rules.close();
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
    await see(texts.code_compare);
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
    await startApp();
    await see(texts.code_lost);
  });
  assert.equal(rules.phones.size, 0);
  assert.equal(await pairingStamp(), initial, 'A failed attempt must not change saved remotes');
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
    assert.notEqual(await pairingStamp(), initial);
    await see(/ · Bluetooth$/);
    // The app claims the key on the same link, before the viewer opens the remote.
    assert(phone().finished);
    assert.deepEqual(seen.slice(seen.lastIndexOf('FINISH:PAIRED') + 1).slice(0, 1), ['SUCCESS']);
  });
  await step('the new remote works without Wi-Fi', async () => {
    await tap('Open TV remote');
    const before = devices.keys.length;
    await tap('Info');
    await until('the key', () => devices.keys.length > before);
    await keep('remote');
  });
  await step('Wi-Fi without a known address leads to no connection, not even to the phone itself', async () => {
    const before = devices.keys.length;
    await hits(async () => {
      await online();
      await delay(8000);
      await tap('Info');
      await until('the key', () => devices.keys.length > before);
      await delay(8000);
    });
    await offline();
  });
  await step('a paired phone gets BUSY during setup and returns after 30 s', async () => {
    await until('its link', () => seen.includes('SUCCESS'));
    seen = [];
    rules.showCode(secret);
    await until('BUSY', () => seen.includes('BUSY'), 30000);
    const busy = performance.now();
    await delay(20000);
    assert.deepEqual(seen, ['BUSY']);
    assert(!await shows(pairAgain));
    rules.close();
    await until('its return', () => seen.includes('SUCCESS'), 30000);
    assert(performance.now() - busy > 28000);
  });
  await step('a phone that the TV has removed asks once in 30 s and leads to pairing', async () => {
    const phones = [...rules.phones];
    // After its pause the app reads the power last, up to 30 s later.
    await until('the power state', async () => !await shows('Unknown'), 40000);
    seen = [];
    rules.phones.clear();
    await until('the refusal', () => seen.includes('REQUIRES_PAIRING'), 30000);
    const refused = performance.now();
    await see(pairAgain);
    assert(!await shows('Unknown') && !await shows('Info'));
    await keep('removed');
    await delay(20000 - (performance.now() - refused));
    assert.deepEqual(seen, ['REQUIRES_PAIRING']);
    phones.forEach(([id, row]) => rules.phones.set(id, row));
    seen = [];
    await until('its return', () => seen.includes('SUCCESS'), 30000);
    assert(performance.now() - refused > 28000);
    await see('Info', 40000);
    assert(!await shows(pairAgain));
    rules.phones.clear();
    await tap(pairAgain);
    await see(texts.code_scan);
    phones.forEach(([id, row]) => rules.phones.set(id, row));
  });
  await step('pairing again asks first and replaces the key only at the end', async () => {
    const old = phone().key;
    await stopApp();
    await startApp();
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
    assert.equal(phone().key, old);
    rules.answer(true);
    await see(texts.code_ready);
    assert.notEqual(phone().key, old);
    assert(phone().finished && !phone().earlier);
    assert.deepEqual(await saved(), {count: 1, host: '0.0.0.0'});
    seen = [];
    await tap(/Bluetooth( · Active)? · Open remote$/);
    await until('the new approval works after restart', () => seen.includes('SUCCESS'), 30000);
  });
  console.log(`PASS ${steps.length} steps on API ${api}`);
} catch (error) {
  failed = true;
  console.error('FAIL after', steps.at(-1) ?? 'start', '-', error.message, 'seen', seen.slice(-6).join(' '));
  await keep('failed').catch(() => {});
} finally {
  radio.kill('SIGTERM');
  server.close();
  devices.close();
}
process.exit(failed ? 1 : 0);
