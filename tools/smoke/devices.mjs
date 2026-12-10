// Loopback-only SmartCast and Jellyfin fixtures for the Android Emulator’s host alias.
import https from 'node:https';
import http from 'node:http';
import { randomBytes } from 'node:crypto';

export async function startDevices(tls) {
  const token = randomBytes(16).toString('hex');
  const keys = [];
  const launched = [];
  const picture = {brightness: 50};
  let foreground = {NAME_SPACE: 5, APP_ID: '1', MESSAGE: null};
  const settings = { smart_interactivity: 'On', limit_ad_tracking: 'Off', ad_replacement: 'On' };
  const servers = [];
  const jellyfinKey = randomBytes(16).toString('hex');
  let jellyfinPort;
  const sessionRequests = [];
  function reply(bar, path, method, body, auth) {
    const items = (...ITEMS) => ({ ITEMS });
    const value = VALUE => items({ VALUE });
    if (path === '/state/device/deviceinfo') return value({
      SETTINGS_ROOT: bar ? 'audio_settings' : 'tv_settings',
      MODEL_NAME: bar ? 'Test Speaker' : 'Test Display',
      SERIAL_NUMBER: bar ? 'fixture-b' : 'fixture-a'
    });
    if (path === '/pairing/start') return { ITEM: { CHALLENGE_TYPE: 1, PAIRING_REQ_TOKEN: 42 } };
    if (path === '/pairing/pair') {
      if (body.RESPONSE_VALUE !== '0123' || body.PAIRING_REQ_TOKEN !== 42) throw Error('WRONG_PIN');
      return { ITEM: { AUTH_TOKEN: token } };
    }
    if (!bar && auth !== token) throw Error('UNAUTHORIZED');
    if (path === '/key_command/') {
      for (const key of body.KEYLIST) keys.push([bar ? 'bar' : 'tv', key.CODESET, key.CODE]);
      return {};
    }
    if (path === '/state/device/power_mode') return items({ CNAME: 'power_mode', VALUE: 1 });
    if (path.endsWith('/current_inputs')) return value([{ CNAME: 'hdmi1', NAME: 'HDMI-1', ENABLED: true, SELECTED: true }]);
    if (path === '/app/current') return {ITEM: {VALUE: foreground}};
    if (path === '/app/launch' && method === 'PUT') {
      launched.push(body.VALUE);
      foreground = body.VALUE;
      return {};
    }
    if (path.includes('/tv_settings/picture')) {
      const brightness = {CNAME:'brightness', NAME:'Brightness', TYPE:'T_VALUE_V1', VALUE:picture.brightness,
        MINIMUM:0, MAXIMUM:100, INCREMENT:1, HASHVAL:43};
      const mode = {CNAME:'picture_mode', NAME:'Picture mode', TYPE:'T_LIST_V1', VALUE:'Standard', ELEMENTS:['Standard'], HASHVAL:44};
      if (path.endsWith('/picture')) return items(mode,brightness);
      if (path.endsWith('/picture_mode')) return items(mode);
      if (path.endsWith('/brightness')) {
        if (method === 'PUT') {
          if (body.HASHVAL !== brightness.HASHVAL || !Number.isInteger(body.VALUE)) throw Error('INVALID_PARAMETER');
          picture.brightness = body.VALUE;
        }
        return items({...brightness, VALUE:picture.brightness});
      }
    }
    if (path.includes('/system/reset_and_admin')) {
      const advertised = path.includes('/advertising') ? ['ad_replacement','limit_ad_tracking'] : ['smart_interactivity'];
      const leaf = path.split('/').at(-1);
      const names = leaf in settings ? advertised.filter(name => name === leaf) : advertised;
      if (method === 'PUT') {
        if (!names.includes(leaf) || body.HASHVAL !== 41 || !['On','Off'].includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        settings[leaf] = body.VALUE;
      }
      return items(...names.map(CNAME => ({ CNAME, NAME: CNAME, TYPE: 'T_LIST_V1', HASHVAL: 41,
        ELEMENTS: ['Off','On'], VALUE: settings[CNAME] })));
    }
    if (path.endsWith('/connection_type')) return value('Ethernet');
    if (path.endsWith('/connection_status')) return value('Connected');
    if (path.endsWith('/current_input')) return value('Optical');
    if (path.endsWith('/input')) return items({ CNAME: 'opt', NAME: 'Optical' });
    if (path.includes('/audio')) {
      const values = { volume: 10 + keys.filter(([kind,set,code]) => kind === (bar ? 'bar' : 'tv') && set === 5 && code === 1).length, mute: 'Off', tv_speakers: 'On' };
      return items(...Object.entries(values).filter(([name]) => path.endsWith('/audio') || path.endsWith('/'+name))
        .map(([CNAME,VALUE]) => ({ CNAME, VALUE, TYPE: 'T_LIST_V1', ELEMENTS: ['Off','On'], HASHVAL: 42 })));
    }
    return items();
  }
  try {
    for (const bar of [false,true]) {
      const server = https.createServer(tls, async (req,res) => {
        let result;
        try {
          const chunks = [];
          for await (const chunk of req) chunks.push(chunk);
          const data = JSON.parse(Buffer.concat(chunks).toString() || '{}');
          result = { STATUS: { RESULT:'SUCCESS' }, ...reply(bar,req.url,req.method,data,req.headers.auth) };
        } catch { result = { STATUS: { RESULT:'INVALID_PARAMETER' } }; }
        res.setHeader('Content-Type','application/json');
        res.end(JSON.stringify(result));
      });
      await new Promise((resolve,reject) => server.once('error',reject).listen(bar ? 9000 : 7345,'127.0.0.1',resolve));
      servers.push(server);
    }
    const jellyfin = http.createServer((req,res) => {
      const valid = req.method === 'GET' && req.url.startsWith('/Sessions?') &&
        req.headers.authorization === 'MediaBrowser Client="lumo-remote", Token="' + jellyfinKey + '"';
      sessionRequests.push(valid);
      res.writeHead(valid ? 200 : 401, {'Content-Type':'application/json'});
      res.end(valid ? '[]' : '{}');
    });
    await new Promise((resolve,reject) => jellyfin.once('error',reject).listen(0,'127.0.0.1',resolve));
    servers.push(jellyfin);
    jellyfinPort = jellyfin.address().port;
  } catch (e) { for (const server of servers) server.close(); throw e; }
  return { keys, settings, picture, launched, sessionRequests, jellyfinPort, jellyfinKey, close() { for (const server of servers) { server.close(); server.closeAllConnections(); } } };
}
