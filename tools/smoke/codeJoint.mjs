// The phone's half of the joint pairing test: the app on a disposable emulator against the real TV
// programs in the closed guest of the Lumo TV project. The guest's script leads. It listens on
// $JOINT/air.sock for the virtual radio (setup_radio.py) and sends its orders here, one JSON line
// each, to $JOINT/phone.sock. Every order except "end" gets one JSON line back, in order:
//   {"do":"scan","picture":"/tv.png","address":"C1:...","psm":129}  {"number":"4821"} or {"says":"..."}
//   {"do":"see","text":"code_ready","seconds":30}                   {"ok":true} or {"ok":false,"shown":[...]}
//   {"do":"saved"}                                                  {"count":1,"host":"0.0.0.0"}
//   {"do":"open"}, {"do":"volume","up":3}                           {"ok":true}
//   {"do":"end"}, or the end of the connection, stops everything. A failure is {"failed":"..."}.
// The emulator reaches nothing but the guest, over these two sockets. Prepare it as for codeSetup.mjs.
// Prints only the orders and how long they took, never a number, code, key or address.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {existsSync} from 'node:fs';
import {createServer} from 'node:net';
import {join} from 'node:path';
import {createInterface} from 'node:readline';
import {
  back, draw, here, keep, offline, openScan, ready, saved, scratch, scrollTo, see, show, startApp, stopApp, tap, texts,
  ui, until,
} from './setupPhone.mjs';

const folder = process.env.JOINT;
assert(folder?.startsWith('/var/tmp/'));
let radio, address;

function startRadio(wanted, psm) {
  assert(/^[C-F][0-9A-F](:[0-9A-F]{2}){5}$/i.test(wanted) && psm === 129);
  if (radio) return assert.equal(wanted, address);
  address = wanted;
  radio = spawn('python3', ['-I', '-B', '-u', here('./setup_radio.py')],
    {stdio: 'inherit', env: {...process.env, SETUP_AIR: join(folder, 'air.sock'), SETUP_ADDRESS: address}});
  return until('the virtual radio', () => existsSync(join(scratch, 'setup-radio-ready')));
}

const shown = nodes => nodes.map(row => row.text || row['content-desc']).filter(Boolean);

/** Opens the camera anew, wherever the app is, so that it sees the new picture. */
async function toCamera() {
  let words = shown(await ui());
  if (words.includes(texts.code_point)) {
    await back();
    await see(texts.code_scan);
    words = [texts.code_scan];
  }
  if (words.includes(texts.code_scan)) return tap(texts.code_scan);
  await stopApp();
  await startApp();
  // The app opens the remote or, if the viewer never opened it, the list of paired devices.
  const first = await see(/^(Settings|Add a TV)$/);
  if (first['content-desc'] === 'Settings' || first.text === 'Settings') {
    await tap('Settings');
    await scrollTo('Paired devices');
  }
  await scrollTo('Add a TV');
  await scrollTo(texts.code_scan);
}

const ends = ['ended', 'unreachable', 'lost', 'denied', 'full', 'other_tv', 'newer', 'camera_failed']
  .map(name => texts['code_' + name]);

const orders = {
  async scan({picture, address, psm}) {
    await startRadio(address, psm);
    await draw('joint', 'screen:' + picture);
    await show('joint');
    await toCamera();
    let again = false;
    for (const end = Date.now() + 60000; Date.now() < end;) {
      const words = shown(await ui());
      const number = words.find(word => /^\d{4}$/.test(word));
      if (number && words.includes(texts.code_compare)) return {number};
      const says = words.find(word => ends.includes(word));
      if (says) return {says};
      if (words.includes(texts.code_known) && !again) again = !(await tap('Pair again'));
    }
    throw Error('The app neither asked nor stopped.');
  },
  async see({text, seconds = 20}) {
    assert(texts[text]);
    for (const end = Date.now() + seconds * 1000; ;) {
      const words = shown(await ui());
      if (words.includes(texts[text])) return {ok: true};
      if (Date.now() >= end) return {ok: false, shown: words};
    }
  },
  async saved() {
    const rows = await saved();
    return {count: rows.length, host: rows[0]?.host};
  },
  async open() {
    await tap('Open TV remote');
    await see(/^Volume up$/i, 40000);
    return {ok: true};
  },
  async volume({up}) {
    assert(up >= 1 && up <= 10);
    for (let i = 0; i < up; i++) await tap(/^Volume up$/i);
    return {ok: true};
  },
};

await ready();
await offline();
await openScan();
const server = createServer();
await new Promise((resolve, reject) => server.once('error', reject).listen(join(folder, 'phone.sock'), resolve));
console.log('ready for orders');
// Only an "end" order after orders that all worked counts as a pass.
let failed = true;
try {
  let problems = 0;
  const leader = await new Promise(resolve => server.once('connection', resolve));
  leader.on('error', () => {});
  for await (const line of createInterface({input: leader})) {
    const order = JSON.parse(line);
    if (order.do === 'end') {
      failed = problems > 0;
      break;
    }
    const began = performance.now();
    let reply;
    try {
      assert(Object.hasOwn(orders, order.do), 'Unknown order');
      reply = await orders[order.do](order);
    } catch (error) {
      problems++;
      reply = {failed: error.message};
      await keep('joint-failed').catch(() => {});
    }
    console.log(reply.failed ? 'failed' : 'done', order.do, Math.round(performance.now() - began), 'ms');
    leader.write(JSON.stringify(reply) + '\n');
  }
  leader.destroy();
  if (failed) console.log(problems ? 'orders failed: ' + problems : 'the other side left without an end order');
} finally {
  radio?.kill('SIGTERM');
  server.close();
}
process.exit(failed ? 1 : 0);
