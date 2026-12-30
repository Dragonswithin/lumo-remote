// The TV side of docs/bluetooth-setup.md for tests: the rules for /lumo/setup and a TLS 1.3 server
// that applies them. SetupRules has no I/O and takes its clock from the caller. The server listens
// on loopback only, hands ordinary requests of a paired phone to `ordinary`, and never logs keys.
import {createHash, createHmac, randomBytes, timingSafeEqual} from 'node:crypto';
import {createServer} from 'node:tls';

export const setupPath = '/lumo/setup';
export const exportLabel = 'EXPERIMENTAL lumo setup 1';

const text = value => {
  const bytes = Buffer.from(value);
  const size = Buffer.alloc(2);
  size.writeUInt16BE(bytes.length);
  return Buffer.concat([size, bytes]);
};
const mac = (secret, purpose, bound) => createHmac('sha256', secret).update(purpose).update(bound).digest();
export const bind = (exported, id, name) => Buffer.concat([Buffer.of(0), exported, text(id), text(name)]);
export const proofOf = (secret, bound) => mac(secret, 'lumo setup proof 1', bound).toString('hex');
export const numberOf = (secret, bound) =>
  String(mac(secret, 'lumo setup number 1', bound).readUInt32BE() % 10000).padStart(4, '0');

/** The 60 bytes of the code. `address` is written as C1:02:... */
export const codeBytes = ({address, psm, secret, certificate, version = 1}) => Buffer.concat([
  Buffer.from('LUMO'), Buffer.of(version, psm), Buffer.from(address.replaceAll(':', ''), 'hex'), secret,
  createHash('sha256').update(certificate).digest(),
]);

const done = item => ({result: 'SUCCESS', item: {VERSION: 1, ...item}, end: false});
const refuse = result => ({result, end: true});

export class SetupRules {
  constructor({tv, now = Date.now, codeMs = 120000, questionMs = 60000, claimMs = 20000, silenceMs = 5000,
    most = 100} = {}) {
    Object.assign(this, {tv, now, codeMs, questionMs, claimMs, silenceMs, most});
    /** Called by showCode, which ends the link of a phone that controls the TV. */
    this.shown = () => {};
    /**
     * Saved phones by DEVICE_ID. `finished` stays false until the first ordinary request with `key`.
     * Until then `earlier` holds the key that this one will replace.
     */
    this.phones = new Map();
    this.code = this.question = this.pending = null;
  }

  get open() {
    return !!(this.live() || this.asking());
  }

  live() {
    if (this.code && this.now() >= this.code.until) this.code = null;
    return this.code;
  }

  asking() {
    const quiet = this.question && !this.question.answer && this.now() - this.question.heard >= this.silenceMs;
    if (quiet) this.question = null;
    if (this.question && !this.question.answer && this.now() >= this.question.until) this.question.answer = 'deny';
    return this.question;
  }

  showCode(secret = randomBytes(16)) {
    this.close();
    this.shown();
    this.code = {secret, tries: 0, until: this.now() + this.codeMs};
    return secret;
  }

  /** Close, Back, Screen Off, standby, another input or a restart. A saved key stays. */
  close() {
    this.code = this.question = this.pending = null;
  }

  answer(allow) {
    const question = this.asking();
    if (!question || question.answer) return false;
    question.answer = allow ? 'allow' : 'deny';
    if (allow) this.pending = {
      key: randomBytes(16).toString('hex'), id: question.id, name: question.name, until: this.now() + this.claimMs,
    };
    return true;
  }

  /** A lost link closes an open question. An allowed phone may come back and finish. */
  dropped(link) {
    if (this.question?.link === link) this.question = null;
  }

  request(link, auth, body) {
    if (body?.VERSION !== 1) return refuse('INVALID_PARAMETER');
    switch (body.OP) {
      case 'PROVE': return this.prove(link, body);
      case 'WAIT': return this.wait(link);
      case 'FINISH': return this.finish(auth);
      case 'CANCEL':
        if (this.question?.link === link) this.question = this.pending = null;
        return {...done({STATE: 'CLOSED'}), end: true};
      default: return refuse('INVALID_PARAMETER');
    }
  }

  prove(link, {DEVICE_ID: id, DEVICE_NAME: name, PROOF: proof}) {
    const code = this.live(); // Null also while the TV asks, because the first proof used the code up.
    if (!code) return refuse('BLOCKED');
    if (![id, name].every(value => typeof value === 'string' && value)) return refuse('INVALID_PARAMETER');
    const bound = bind(link.exported, id, name);
    const given = Buffer.from(typeof proof === 'string' ? proof : '');
    const right = Buffer.from(proofOf(code.secret, bound));
    if (given.length !== right.length || !timingSafeEqual(given, right)) {
      if (++code.tries < 3) return refuse('CHALLENGE_INCORRECT');
      this.code = null;
      return refuse('MAX_CHALLENGES_EXCEEDED');
    }
    this.code = null; // Used up, whatever happens next.
    if (this.phones.size >= this.most && !this.phones.has(id)) return refuse('TOO_MANY_PAIRED_DEVICES');
    this.question = {
      link, id, name, number: numberOf(code.secret, bound), known: this.phones.has(id),
      until: this.now() + this.questionMs, heard: this.now(), answer: null,
    };
    return done({STATE: 'ASKING'});
  }

  wait(link) {
    const question = this.asking();
    if (question?.link !== link) return refuse('BLOCKED');
    question.heard = this.now();
    if (!question.answer) return done({STATE: 'ASKING'});
    if (question.answer === 'allow') return done({STATE: 'ALLOWED', AUTH_TOKEN: this.pending.key});
    this.question = null;
    return refuse('PAIRING_DENIED');
  }

  finish(auth) {
    const pending = this.pending;
    if (!pending || auth !== pending.key || this.now() >= pending.until) return refuse('BLOCKED');
    this.question = null;
    const before = this.phones.get(pending.id);
    if (before?.key !== pending.key) this.phones.set(pending.id, {
      key: pending.key, name: pending.name, finished: false, earlier: before?.finished ? before.key : before?.earlier,
    });
    return done({STATE: 'PAIRED', ...this.tv});
  }

  /** An ordinary request with a saved key. Null means that the phone may go on. */
  admit(auth) {
    const phone = auth && [...this.phones.values()].find(row => row.key === auth || row.earlier === auth);
    if (!phone) return refuse('REQUIRES_PAIRING');
    if (this.open) return refuse('BUSY');
    if (phone.key === auth) {
      Object.assign(phone, {finished: true, earlier: undefined});
      this.pending = null;
    }
    return null;
  }
}

/**
 * Serves one TV on 127.0.0.1. `faults.next` may hold a function that sees each setup request first
 * and returns 'drop' to end the link without an answer, 'mute' to apply it and then end the link, or
 * 'busy' to answer BUSY without applying it. As on the TV, only WAIT then keeps its link.
 */
export async function startSetupTv({port, key, cert, rules, ordinary, faults = {}, seen = () => {}}) {
  const controlled = new Set();
  rules.shown = () => controlled.forEach(socket => socket.destroy());
  const server = createServer({key, cert, minVersion: 'TLSv1.3', maxVersion: 'TLSv1.3'}, socket => {
    const link = {exported: socket.exportKeyingMaterial(32, exportLabel, Buffer.alloc(0))};
    let input = Buffer.alloc(0);
    let work = Promise.resolve();
    socket.on('error', () => {});
    socket.on('close', () => {
      controlled.delete(socket);
      rules.dropped(link);
    });
    const handle = async (first, headers, body) => {
      const [method, path] = first.split(' ');
      let answer, payload;
      if (path === setupPath) {
        const message = method === 'PUT' && headers.host === 'lumo' ? JSON.parse(body) : null;
        const fault = faults.next?.(message);
        if (fault === 'drop') return socket.destroy();
        answer = fault === 'busy' ? {result: 'BUSY', end: message.OP !== 'WAIT'}
          : rules.request(link, headers.auth, message);
        seen(message?.OP, answer.item?.STATE ?? answer.result);
        if (fault === 'mute') return socket.destroy();
        payload = {STATUS: {RESULT: answer.result}, ...(answer.item && {ITEM: answer.item})};
      } else {
        answer = rules.admit(headers.auth);
        if (!answer) controlled.add(socket);
        seen(null, answer?.result ?? 'SUCCESS');
        payload = answer ? {STATUS: {RESULT: answer.result}} : await ordinary(method, path, body);
      }
      const bytes = Buffer.from(typeof payload === 'string' ? payload : JSON.stringify(payload));
      // Like the TV, this gives no notice in the headers. The link just ends after the answer.
      socket.write(`HTTP/1.1 200 OK\r\nContent-Length: ${bytes.length}\r\n\r\n`);
      socket.write(bytes);
      if (answer?.end) socket.end();
    };
    socket.on('data', part => {
      input = Buffer.concat([input, part]);
      while (true) {
        const split = input.indexOf('\r\n\r\n');
        if (split < 0) return;
        const [first, ...lines] = input.subarray(0, split).toString('latin1').split('\r\n');
        const headers = Object.fromEntries(lines.map(line => {
          const colon = line.indexOf(':');
          return [line.slice(0, colon).toLowerCase(), line.slice(colon + 1).trim()];
        }));
        const size = Number(headers['content-length'] ?? 0);
        if (input.length < split + 4 + size) return;
        const body = input.subarray(split + 4, split + 4 + size).toString();
        input = input.subarray(split + 4 + size);
        work = work.then(() => handle(first, headers, body)).catch(() => socket.destroy());
      }
    });
  });
  await new Promise((resolve, reject) => server.once('error', reject).listen(port, '127.0.0.1', resolve));
  return server;
}
