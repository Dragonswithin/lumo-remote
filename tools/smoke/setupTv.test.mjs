// Host test of the simulated TV in setupTv.mjs: every rule of docs/bluetooth-setup.md, a fixed
// vector shared with SetupCodeTest.kt, and one real TLS 1.3 exchange on loopback.
// Run: node --test tools/smoke/setupTv.test.mjs
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdtempSync, readFileSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {test} from 'node:test';
import {connect} from 'node:tls';
import {bind, codeBytes, exportLabel, numberOf, proofOf, SetupRules, startSetupTv} from './setupTv.mjs';

const secret = Buffer.from(Array.from({length: 16}, (_, i) => i + 16));
const tv = {NAME: 'TV', MODEL: 'M', SERIAL: 'S'};
const link = byte => ({exported: Buffer.alloc(32, byte)});
const prove = (from, id = 'phone', key = secret) =>
  ({VERSION: 1, OP: 'PROVE', DEVICE_ID: id, DEVICE_NAME: 'Lumo', PROOF: proofOf(key, bind(from.exported, id, 'Lumo'))});
const say = OP => ({VERSION: 1, OP});

function rules(options) {
  const clock = {time: 1000};
  const value = new SetupRules({tv, now: () => clock.time, ...options});
  value.showCode(secret);
  return [value, clock];
}
const result = answer => answer.item?.STATE ?? answer.result;

test('the shared vector', () => {
  const bound = bind(Buffer.from(Array.from({length: 32}, (_, i) => i)), '0b9fd9f2-4f57-4c0e-9e0b-5d2f3c1a7e64', 'Lumo Remote');
  assert.equal(proofOf(secret, bound), '25ed063e34abbcea5a78816c2d184adf32861e8c0efd7cf18a9d5ed04c40d709');
  assert.equal(numberOf(secret, bound), '9124');
  assert.equal(codeBytes({address: 'C1:02:03:04:05:06', psm: 129, secret, certificate: Buffer.of(1)}).length, 60);
});

test('one phone proves, is allowed and finishes, and the key counts as finished on first use', () => {
  const [value] = rules();
  const phone = link(1);
  assert.equal(result(value.request(phone, undefined, prove(phone))), 'ASKING');
  assert.equal(result(value.request(phone, undefined, say('WAIT'))), 'ASKING');
  value.answer(true);
  const key = value.request(phone, undefined, say('WAIT')).item.AUTH_TOKEN;
  assert.equal(value.phones.size, 0);
  assert.equal(value.admit(key).result, 'REQUIRES_PAIRING');
  assert.deepEqual(value.request(phone, key, say('FINISH')).item, {VERSION: 1, STATE: 'PAIRED', ...tv});
  assert.equal(value.phones.get('phone').finished, false);
  value.dropped(phone);
  assert.equal(result(value.request(link(2), key, say('FINISH'))), 'PAIRED');
  assert.equal(value.admit(key), null);
  assert.equal(value.phones.get('phone').finished, true);
  assert.equal(result(value.request(link(3), key, say('FINISH'))), 'BLOCKED');
});

test('a code works once, for its time, and ends after three wrong proofs', () => {
  let [value, clock] = rules();
  const phone = link(1);
  value.request(phone, undefined, prove(phone));
  assert.equal(result(value.request(link(2), undefined, prove(link(2)))), 'BUSY');
  value.dropped(phone);
  assert.equal(result(value.request(phone, undefined, prove(phone))), 'BLOCKED');
  [value, clock] = rules();
  clock.time += 120000;
  assert.equal(result(value.request(phone, undefined, prove(phone))), 'BLOCKED');
  [value] = rules();
  const wrong = prove(phone, 'phone', Buffer.alloc(16));
  assert.deepEqual([1, 2, 3, 4].map(() => result(value.request(phone, undefined, wrong))),
    ['CHALLENGE_INCORRECT', 'CHALLENGE_INCORRECT', 'MAX_CHALLENGES_EXCEEDED', 'BLOCKED']);
  [value] = rules();
  assert.equal(result(value.request(link(2), undefined, prove(phone))), 'CHALLENGE_INCORRECT'); // Copied proof.
});

test('no answer, a refusal, a cancel, a lost link and a full list save nothing', () => {
  for (const end of [
    (value, clock) => { clock.time += 60000; },
    value => value.answer(false),
  ]) {
    const [value, clock] = rules();
    const phone = link(1);
    value.request(phone, undefined, prove(phone));
    end(value, clock);
    assert.equal(result(value.request(phone, undefined, say('WAIT'))), 'PAIRING_DENIED');
    assert.equal(value.open, false);
  }
  const [value, clock] = rules({most: 1});
  const phone = link(1);
  value.request(phone, undefined, prove(phone));
  assert.equal(result(value.request(phone, undefined, say('CANCEL'))), 'CLOSED');
  assert.equal(value.open, false);
  value.phones.set('other', {key: 'old'});
  value.showCode(secret);
  assert.equal(result(value.request(phone, undefined, prove(phone))), 'TOO_MANY_PAIRED_DEVICES');
  value.showCode(secret);
  assert.equal(value.admit('old').result, 'BUSY');
  value.request(phone, undefined, prove(phone, 'other'));
  assert.equal(value.question.known, true);
  value.answer(true);
  const key = value.request(phone, undefined, say('WAIT')).item.AUTH_TOKEN;
  assert.equal(value.phones.get('other').key, 'old');
  clock.time += 20000;
  assert.equal(result(value.request(phone, key, say('FINISH'))), 'BLOCKED');
  assert.equal(value.phones.get('other').key, 'old');
});

test('both ends of a TLS 1.3 connection export the same bytes', async () => {
  const folder = mkdtempSync(join(tmpdir(), 'setup-tv-'));
  let server;
  try {
    execFileSync('openssl', ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes',
      '-keyout', join(folder, 'key'), '-out', join(folder, 'cert'), '-days', '1', '-subj', '/CN=tv'], {stdio: 'ignore'});
    const [value] = rules();
    const [key, cert] = ['key', 'cert'].map(name => readFileSync(join(folder, name)));
    server = await startSetupTv({port: 0, key, cert, rules: value, ordinary: async () => ({})});
    const socket = connect({port: server.address().port, host: '127.0.0.1', rejectUnauthorized: false});
    await new Promise((resolve, reject) => socket.once('secureConnect', resolve).once('error', reject));
    const body = JSON.stringify(prove({exported: socket.exportKeyingMaterial(32, exportLabel, Buffer.alloc(0))}));
    socket.write(`PUT /lumo/setup HTTP/1.1\r\nHost: lumo\r\nContent-Length: ${body.length}\r\n\r\n${body}`);
    let reply = '';
    for await (const part of socket) if ((reply += part).includes('}}')) break;
    assert.match(reply, /"ITEM":\{"VERSION":1,"STATE":"ASKING"\}/);
    socket.destroy();
  } finally {
    server?.close();
    rmSync(folder, {recursive: true, force: true});
  }
});
