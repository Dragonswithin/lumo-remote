// A loopback-only stand-in for a Samsung TV's remote channel: the Allow prompt, the token, keys,
// typing and the app list, over a WebSocket it implements itself, and the TV's web requests about
// itself and its apps. With TLS options it serves wss and https as a TV from about 2018 does;
// without them it serves plain ws and http for the tests. State stays in memory. Its behaviour
// follows published clients and no TV has confirmed it.
import http from 'node:http';
import https from 'node:https';
import { createHash, randomBytes } from 'node:crypto';

const CHANNEL = '/api/v2/channels/samsung.remote.control';
const MAX_MESSAGE = 256 * 1024;
export const samsungApps = [
  {appId:'111299001912', app_type:2, name:'Video', is_lock:0},
  {appId:'org.example.browser', app_type:4, name:'Browser', is_lock:0},
];

// A newer TV keeps its list to itself and answers only about apps it is asked for by ID.
export const newerApps = ['111299001912', '3201907018807'];

function textFrame(text) {
  const payload = Buffer.from(text);
  const head = payload.length < 126 ? Buffer.from([0x81, payload.length])
    : payload.length < 65536 ? Buffer.from([0x81, 126, payload.length >> 8, payload.length & 255])
    : Buffer.concat([Buffer.from([0x81, 127, 0, 0, 0, 0]), Buffer.from([payload.length >>> 24, payload.length >>> 16, payload.length >>> 8, payload.length].map(n => n & 255))]);
  return Buffer.concat([head, payload]);
}

// Yields {opcode, payload} for each whole client frame in the buffer and returns what is left.
function takeFrames(buffer, onFrame) {
  for (;;) {
    if (buffer.length < 2) return buffer;
    const masked = buffer[1] & 0x80;
    let length = buffer[1] & 0x7F, at = 2;
    if (length === 126) { if (buffer.length < 4) return buffer; length = buffer.readUInt16BE(2); at = 4; }
    else if (length === 127) { if (buffer.length < 10) return buffer; length = Number(buffer.readBigUInt64BE(2)); at = 10; }
    if (!masked || length > MAX_MESSAGE) throw Error('A client frame must be masked and bounded');
    if (buffer.length < at + 4 + length) return buffer;
    const mask = buffer.subarray(at, at + 4);
    const payload = Buffer.from(buffer.subarray(at + 4, at + 4 + length)).map((byte, i) => byte ^ mask[i & 3]);
    onFrame({opcode: buffer[0] & 0x0F, last: Boolean(buffer[0] & 0x80), payload});
    buffer = buffer.subarray(at + 4 + length);
  }
}

export async function startSamsung(tls, port = 8002) {
  const keys = [], typed = [], launched = [], names = [], readings = [];
  const tokens = new Set();
  const waiting = [];
  const sockets = new Set();
  let decision = 'allow', newer = false, renew = false, front = '', lastHost = '';
  const info = {device: {type:'Samsung SmartTV', name:'Test Samsung TV', modelName:'QN58Q88TAFXZA',
    wifiMac:'02:00:5e:10:00:ff', TokenAuthSupport:'true', PowerState:'on'}, name:'Test Samsung TV', version:'2.0.25'};
  const server = (tls ? https : http).createServer(tls ?? {}, (req, res) => {
    if (req.method === 'GET' && req.url === '/api/v2/') {
      lastHost = req.headers.host.split(':')[0];
      readings.push(req.socket.remotePort);
      return res.setHeader('Content-Type','application/json').end(JSON.stringify(info));
    }
    const app = req.url.match(/^\/api\/v2\/applications\/([\w.-]+)$/)?.[1];
    const reply = (status, body) => { res.statusCode = status; res.setHeader('Content-Type','application/json').end(JSON.stringify(body)); };
    if (!app || !(newer ? newerApps : samsungApps.map(row => row.appId)).includes(app))
      return reply(404,{code:404, message:'Not found error.', status:404});
    if (req.method === 'POST') {
      if (req.headers['content-length'] !== '0') return reply(411,{code:411});
      launched.push({id: app, action:'https'});
      // Owners report sets that accept this request and do nothing, and others that obey only this.
      if (newer) front = app;
      return reply(200,true);
    }
    reply(200,{id: app, name: app, version:'1.0', running: front === app, visible: front === app});
  });
  // Longer than the app waits between two readings, even on a busy host.
  server.keepAliveTimeout = 60000;

  function serve(socket, token) {
    const send = (event, data) => socket.write(textFrame(JSON.stringify(data === undefined ? {event} : {event, data})));
    const granted = tokens.has(token);
    let accepted = false;
    const accept = () => {
      accepted = true;
      const issueToken = granted ? renew : decision !== 'no-token';
      const fresh = issueToken ? randomBytes(4).readUInt32BE().toString() : undefined;
      if (granted && renew) {
        tokens.delete(token);
        renew = false;
      }
      if (fresh) tokens.add(fresh);
      send('ms.channel.connect', {id:'fixture', clients:[], ...(fresh ? {token:fresh} : {})});
    };
    const refuse = () => { send('ms.channel.unauthorized'); socket.end(Buffer.from([0x88, 0])); };
    // Owners report this from a set whose update stopped taking phone remotes. It asks nobody.
    if (decision === 'block') send('ms.channel.timeOut');
    else if (granted || decision === 'allow' || decision === 'no-token') accept();
    else if (decision === 'deny') refuse();
    else {
      const decide = allowed => allowed ? accept() : refuse();
      waiting.push(decide);
      socket.on('close',() => {
        const index = waiting.indexOf(decide);
        if (index !== -1) waiting.splice(index,1);
      });
    }
    let pending = Buffer.alloc(0), message = [];
    socket.on('data', chunk => {
      try {
        pending = takeFrames(Buffer.concat([pending, chunk]), ({opcode, last, payload}) => {
          if (opcode === 8) return socket.end(Buffer.from([0x88, 0]));
          if (opcode === 9) return socket.write(Buffer.concat([Buffer.from([0x8A, payload.length]), payload]));
          if (opcode !== 1 && opcode !== 0) return;
          if (!accepted) return refuse();
          message.push(payload);
          if (!last) return;
          const command = JSON.parse(Buffer.concat(message).toString());
          message = [];
          handle(command, send);
        });
      } catch { socket.destroy(); }
    });
    socket.on('error', () => {});
  }

  function handle({method, params = {}}, send) {
    if (method === 'ms.remote.control' && params.TypeOfRemote === 'SendRemoteKey' &&
        /^KEY_[A-Z0-9_]+$/.test(params.DataOfCmd) && ['Click','Press','Release'].includes(params.Cmd)) {
      if (params.DataOfCmd === 'KEY_POWER' && params.Cmd === 'Click')
        info.device.PowerState = info.device.PowerState === 'on' ? 'standby' : 'on';
      return keys.push({key: params.DataOfCmd, action: params.Cmd});
    }
    if (method === 'ms.remote.control' && params.TypeOfRemote === 'SendInputString' && params.DataOfCmd === 'base64')
      return typed.push(Buffer.from(params.Cmd, 'base64').toString());
    if (method === 'ms.remote.control' && params.TypeOfRemote === 'SendInputEnd') return typed.push(null);
    if (method === 'ms.channel.emit' && params.event === 'custom.remote.textReceived') return;
    if (method === 'ms.channel.emit' && params.event === 'ed.installedApp.get') {
      if (!newer) send('ed.installedApp.get', {data: samsungApps});
      return;
    }
    if (method === 'ms.channel.emit' && params.event === 'ed.apps.launch' && params.data?.appId) {
      launched.push({id: params.data.appId, action: params.data.action_type});
      if (!newer && samsungApps.some(app => app.appId === params.data.appId)) front = params.data.appId;
      return;
    }
    send('ms.error', {message: 'unrecognized method value : ' + method});
  }

  server.on('upgrade', (req, socket) => {
    const url = new URL(req.url, 'http://tv');
    const key = req.headers['sec-websocket-key'];
    if (url.pathname !== CHANNEL || !key || req.headers.upgrade?.toLowerCase() !== 'websocket') return socket.destroy();
    names.push(Buffer.from(url.searchParams.get('name') ?? '', 'base64').toString());
    sockets.add(socket.on('close', () => sockets.delete(socket)));
    const accept = createHash('sha1').update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
    socket.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + accept + '\r\n\r\n');
    serve(socket, url.searchParams.get('token'));
  });
  await new Promise((resolve, reject) => server.once('error', reject).listen(port, '127.0.0.1', resolve));
  return {
    port: server.address().port, model:info.device.modelName, keys, typed, launched, names, info,
    // The phone's port for each reading of the description. One port means one shared connection.
    readings,
    lastHost: () => lastHost,
    tokens: () => [...tokens],
    // 'allow', 'no-token', 'deny', 'block' or 'wait'. While waiting, answer() plays the owner's choice on the TV.
    prompt(mode) { decision = mode; },
    answer(allowed) { waiting.splice(0).forEach(decide => decide(allowed)); },
    pending: () => waiting.length,
    forget() { tokens.clear(); },
    renewNext() { renew = true; },
    // An older TV lists its apps and opens them from the channel. A newer one does neither.
    setNewer(value) { newer = value; front = ''; },
    front: () => front,
    close: () => new Promise(resolve => { sockets.forEach(socket => socket.destroy()); server.close(resolve); }),
  };
}
