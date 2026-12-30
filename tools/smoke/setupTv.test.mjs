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
  // The values of docs/bluetooth-setup.md, the last one with a number that starts with zeros.
  const row = (first, size) => Buffer.from(Array.from({length: size}, (_, i) => first + i));
  for (const [name, size, proof, number] of [
    ['Pixel', 58, '4bd8cd7979a57014351882b31e3ee2ebde02cf98251b22cfa48ee5791869b677', '4467'],
    ['K\u00fcche \u{1f4f1}', 64, '161f08873bc12fee68d1f7a463b75a0943e14ac504cdaf8dd32d1175be758d6f', '1929'],
    ['Phone 121', 62, '3c26ab0581c495fff7ad8b7d5327a95edc84a9756aca5e9928a1b26a5f223755', '0002'],
  ]) {
    const all = bind(row(0x20, 32), 'lumo-remote-test', name);
    assert.equal(all.length, size);
    assert.equal(proofOf(row(0, 16), all), proof);
    assert.equal(numberOf(row(0, 16), all), number);
  }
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
  assert.equal(result(value.request(link(2), undefined, prove(link(2)))), 'BLOCKED');
  assert.equal(result(value.request(phone, undefined, say('WAIT'))), 'ASKING'); // The question stays open.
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
    (value, clock, phone) => {
      for (let second = 0; second < 60; second++) {
        assert.equal(result(value.request(phone, undefined, say('WAIT'))), 'ASKING');
        clock.time += 1000;
      }
    },
    value => value.answer(false),
  ]) {
    const [value, clock] = rules();
    const phone = link(1);
    value.request(phone, undefined, prove(phone));
    end(value, clock, phone);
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

test('five seconds without a sign of the phone end the question', () => {
  const [value, clock] = rules();
  const phone = link(1);
  value.request(phone, undefined, prove(phone));
  clock.time += 5000;
  assert.equal(value.open, false);
  assert.equal(value.answer(true), false);
  assert.equal(result(value.request(phone, undefined, say('WAIT'))), 'BLOCKED');
});

test('an earlier key works until the first ordinary request with the new one', () => {
  const [value] = rules();
  const pair = () => {
    const phone = link(1);
    value.showCode(secret);
    value.request(phone, undefined, prove(phone));
    value.answer(true);
    const key = value.request(phone, undefined, say('WAIT')).item.AUTH_TOKEN;
    value.request(phone, key, say('FINISH'));
    return key;
  };
  const old = pair();
  assert.equal(value.admit(old), null);
  const unused = pair();
  const next = pair();
  assert.equal(value.admit(old), null);
  assert.equal(value.admit(unused).result, 'REQUIRES_PAIRING');
  assert.equal(value.admit(next), null);
  assert.equal(value.admit(old).result, 'REQUIRES_PAIRING');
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
