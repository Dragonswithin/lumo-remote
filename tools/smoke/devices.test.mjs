// Exercises virtual devices, the Jellyfin player and Android routing on loopback fixtures.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import https from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { before, test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { networkNames, startDevices } from './devices.mjs';
import { layoutHub } from './playbackLayout.mjs';
import { startWizardWifi } from './wizardWifi.mjs';

let tls;
before(async () => {
  const dir = await mkdtemp(join(tmpdir(), 'lumo-fixture-test-'));
  try {
    const key = join(dir, 'key'), cert = join(dir, 'cert');
    execFileSync('openssl', ['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
      '-addext','subjectAltName=IP:127.0.0.1','-keyout',key,'-out',cert], {stdio:'ignore'});
    tls = {key:await readFile(key), cert:await readFile(cert)};
  } finally { await rm(dir, {recursive:true, force:true}); }
});

async function fixture(t) {
  const devices = await startDevices(tls, {tv:0, bar:0});
  t.after(() => devices.close());
  function request(kind, path, body, auth = '') {
    return new Promise((resolve, reject) => {
      const req = https.request({hostname:'127.0.0.1', port:devices.ports[kind], path, ca:tls.cert,
        agent:false, headers:{auth}, method:body ? 'PUT' : 'GET', timeout:2000}, res => {
        let data = '';
        res.setEncoding('utf8').on('data', chunk => data += chunk).on('end', () => resolve(JSON.parse(data)));
      }).on('error', reject).on('timeout', () => req.destroy(Error('Timed out')));
      req.end(body && JSON.stringify(body));
    });
  }
  return {devices, request};
}

test('only the current home Wi-Fi network ID gets internet and each hotspot exposes one device', async t => {
  const {devices} = await fixture(t);
  assert.equal(new Set(Object.values(networkNames)).size, 3);
  let associated = 'home', id = 101, reportedName = networkNames.home;
  const commands = [], routes = [];
  const sync = async () => ({associated, changed:false});
  const shell = async (...args) => {
    const command = args.join(' ');
    if (command.startsWith('dumpsys connectivity')) {
      return `NetworkAgentInfo{network{${id}} InterfaceName: wlan0 0.0.0.0/0 SSID: "${reportedName}"`;
    }
    if (command.startsWith('cmd wifi connect-network')) {
      assert.deepEqual(routes, [], 'The old route must close before switching radios');
    }
    commands.push(command);
    if (command.includes('-F LumoRoute')) routes.length = 0;
    if (command.includes('-A LumoRoute')) routes.push(command);
  };
  const update = await startWizardWifi({shell, devices, identity:'10001', sync});
  assert(commands.includes('svc data disable'));
  assert(commands.some(cmd => cmd.includes('ip6tables') && cmd.endsWith('-I OUTPUT ! -o lo -j REJECT')));
  assert(commands.some(cmd => cmd.endsWith('-A LumoWifi -j REJECT')));
  assert(routes.some(rule => rule.endsWith('--mark 101/65535 -j LumoHome')));
  assert.equal(await update('tv'), 'Connecting to ' + networkNames.tv + '…');
  assert.equal(devices.panel().phoneNetwork, 'none');
  assert(commands.some(cmd => cmd.startsWith('cmd wifi connect-network')));
  for (const kind of ['tv','bar']) {
    associated = kind;
    await update();
    assert.equal(devices.panel().phoneNetwork, kind);
    assert.equal(routes.length, 1);
    assert(routes[0].endsWith('--dports ' + devices.ports[kind] + ' -j ACCEPT'));
  }
  associated = undefined;
  await update();
  assert.equal(devices.panel().phoneNetwork, 'none');
  assert.deepEqual(routes, []);

  // The radio reconnects before Android publishes the corresponding IP route.
  associated = 'home';
  id = 104;
  reportedName = networkNames.bar;
  await update();
  assert.deepEqual(routes, []);
  assert.equal(devices.panel().phoneNetwork, 'none');
  reportedName = networkNames.home;
  await update();
  assert.equal(devices.panel().phoneNetwork, 'home');
  assert(routes.some(rule => rule.includes('--mark 104/65535')));
  assert(!routes.some(rule => rule.includes('--mark 101/65535')));
});

test('each device independently chooses Ethernet, remembered Wi-Fi, setup hotspot, or offline', async t => {
  const {devices, request} = await fixture(t);
  for (const kind of ['tv','bar']) {
    const peer = kind === 'tv' ? 'bar' : 'tv';
    devices.setLink(peer, 'ethernet', true);
    for (const saved of [false,true]) {
      if (saved) devices.saveTestWifi(kind);
      else devices.forgetWifi(kind);
      for (const radio of [false,true]) {
        devices.setLink(kind, 'wifi', radio);
        for (const cable of [true,false]) {
          devices.setLink(kind, 'ethernet', cable);
          const active = cable ? 'Ethernet' : radio && saved ? 'Wireless' : '';
          const hotspot = !cable && radio && !saved;
          assert.deepEqual(devices.panel().links[kind], {ethernet:cable, wifi:radio,
            savedSsid:saved ? 'Test Wi-Fi' : '', active, hotspot, reachable:Boolean(active)});
          const info = () => request(kind,'/state/device/deviceinfo');
          if (active) assert.equal((await info()).STATUS.RESULT, 'SUCCESS');
          else await assert.rejects(info(), {code:'ECONNRESET'});
          assert.equal((await request(peer,'/state/device/deviceinfo')).STATUS.RESULT, 'SUCCESS');
          assert.equal(devices.setPhoneNetwork(kind), hotspot);
          if (hotspot) {
            assert.equal((await info()).STATUS.RESULT, 'SUCCESS');
            await assert.rejects(request(peer,'/state/device/deviceinfo'), {code:'ECONNRESET'});
            devices.setPhoneNetwork('home');
          }
        }
      }
    }
  }
});

test('a held SmartCast reply leaves other connections and devices responsive', async t => {
  const {devices, request} = await fixture(t);
  for (const kind of ['tv', 'bar']) devices.setLink(kind, 'ethernet', true);
  const path = '/state/device/deviceinfo';
  const read = devices.holdReply('tv',path);
  let completed = false;
  const first = request('tv',path).then(result => { completed = true; return result; });
  try {
    for (let i = 0; i < 50 && !read.waiting; i++) await delay(10);
    assert(read.waiting);
    for (const kind of ['tv','bar']) assert.equal((await request(kind,path)).STATUS.RESULT,'SUCCESS');
    assert(!completed);
  } finally { read.release(); }
  assert(!read.waiting);
  assert.equal((await first).STATUS.RESULT,'SUCCESS');
});

test('the fixture shares an address between a desktop and a TV browsing, playing and losing the API', async t => {
  const {devices} = await fixture(t);
  const headers = {Authorization:'MediaBrowser Client="lumo-remote", Token="' + devices.secondKey + '"'};
  const call = (method, path) => new Promise((resolve, reject) => {
    https.request({hostname:'127.0.0.1', port:devices.jellyfinPort, path:'/second/Sessions'+path, ca:tls.cert,
      agent:false, headers, method}, res => {
      let data = '';
      res.setEncoding('utf8').on('data', chunk => data += chunk)
        .on('end', () => resolve({status:res.statusCode, sessions:data && JSON.parse(data)}));
    }).on('error', reject).end();
  });
  const read = () => call('GET','?Active=true');
  const send = (id,action) => call('POST','/'+id+'/Playing/'+action);
  const [desktop,tv] = (await read()).sessions;
  assert.equal(tv.RemoteEndPoint,desktop.RemoteEndPoint);
  assert.equal(tv.NowPlayingItem,null);
  assert(desktop.NowPlayingItem && tv.DeviceId !== desktop.DeviceId);
  devices.setPlaying(true);
  devices.setApiOnline(false);
  assert.equal((await read()).status,503);
  devices.setApiOnline(true);
  assert.equal((await send(desktop.Id,'Stop')).status,401);
  assert.equal((await send(tv.Id,'PlayPause')).status,200);
  for (const canSeek of [false,true]) {
    devices.setCanSeek(canSeek);
    const response = await read();
    assert.equal(response.status,200);
    const player = response.sessions.find(s => s.Id === tv.Id);
    assert(player.NowPlayingItem);
    assert.equal(player.PlayState.CanSeek,canSeek);
    assert.equal((await send(tv.Id,'Seek?seekPositionTicks=600000000')).status,canSeek ? 200 : 401);
    assert.equal(devices.playerPosition(),canSeek ? 60 : 50);
    assert(devices.isPaused());
  }
  assert.equal((await send(tv.Id,'Stop')).status,200);
  assert(!devices.isPlaying());
  assert((await read()).sessions[1].NowPlayingItem);
  assert.equal((await read()).sessions[1].NowPlayingItem,null);
});

test('antenna tunes direct channels, toggles previous and ignores keys on other inputs', async t => {
  const {devices, request} = await fixture(t);
  devices.setLink('tv','ethernet',true);
  const challenge = await request('tv','/pairing/start',{});
  const session = await request('tv','/pairing/pair',{RESPONSE_VALUE:'0123',
    PAIRING_REQ_TOKEN:challenge.ITEM.PAIRING_REQ_TOKEN, DEVICE_NAME:'Phone', DEVICE_ID:'phone'});
  const token = session.ITEM.AUTH_TOKEN;
  const send = async (...codes) => {
    const body = {KEYLIST:codes.map(([CODESET, CODE]) => ({CODESET,CODE,ACTION:'KEYPRESS'}))};
    const reply = await request('tv','/key_command/',body,token);
    assert.equal(reply.STATUS.RESULT,'SUCCESS');
    return devices.panel().channel;
  };
  const select = source => request('tv','/menu_native/dynamic/tv_settings/devices/current_input',
    {VALUE:source, HASHVAL:47}, token);
  const up = [8,1], down = [8,0], previous = [8,2], dash = [0,45], ok = [3,2];
  assert.equal(await send(up,down,[0,55]),'');
  await select('tuner');
  assert.equal(devices.panel().channel,'5-1');
  assert.equal(await send(previous),'5-1');
  assert.equal(await send(down,down),'23-1');
  assert.equal(await send(up),'2-1');
  assert.equal(await send([0,55],dash,dash,[0,50]),'7-2');
  assert.equal(await send(ok,previous),'2-1');
  assert.equal(await send(previous),'7-2');
  assert.equal(await send([0,49],[0,51],[0,8],[0,50],ok),'12-1');
  assert.equal(await send([0,50],[4,0]),'12-1');
  assert.equal(await send([0,57],[4,3]),'12-1');
  assert.equal(await send([0,55],dash,ok),'12-1');
  assert.equal(await send([0,57]),'9');
  await select('hdmi2');
  assert.equal(await send(up),'');
  await select('tuner');
  assert.equal(devices.panel().channel,'12-1');
  devices.press('tv','power');
  devices.press('tv','power');
  assert.equal(devices.panel().channel,'12-1');
  devices.factoryReset('tv');
  devices.press('tv','input-volume-up');
  for (let i = 0; i < 3; i++) devices.press('tv','input');
  assert.equal(devices.panel().channel,'5-1');
});

test('TV reset is two-stage, revokes pairing, and masks PINs until first-time setup is cleared', async t => {
  const {devices, request} = await fixture(t);
  const start = () => request('tv','/pairing/start', {});
  const pair = challenge => request('tv','/pairing/pair', {RESPONSE_VALUE:'0123',
    PAIRING_REQ_TOKEN:challenge.ITEM.PAIRING_REQ_TOKEN, DEVICE_NAME:'Phone', DEVICE_ID:'phone'});
  devices.setLink('tv','ethernet',true);
  devices.saveTestWifi('tv');
  const token = (await pair(await start())).ITEM.AUTH_TOKEN;
  devices.press('tv','input');
  const input = await request('tv','/menu_native/dynamic/tv_settings/devices/current_input',undefined,token);
  assert.equal(input.ITEMS[0].VALUE, 'HDMI-2');
  devices.press('tv','input-volume-down');
  assert.equal(devices.panel().overlay, 'reset');
  assert(devices.panel().paired);
  devices.press('tv','hold-input');
  assert.equal(devices.panel().overlay, 'language');
  assert(!devices.panel().paired);
  assert(devices.panel().links.tv.ethernet && !devices.panel().links.tv.savedSsid);
  assert.equal((await request('tv','/state/device/power_mode',undefined,token)).STATUS.RESULT,'INVALID_PARAMETER');
  const challenge = await start();
  assert(!devices.panel().pinVisible);
  assert.equal((await pair(challenge)).STATUS.RESULT,'INVALID_PARAMETER');
  devices.press('tv','input-volume-up');
  assert(devices.panel().pinVisible);
  assert.equal((await pair(challenge)).STATUS.RESULT,'SUCCESS');
  devices.press('tv','volume-up');
  assert.equal(devices.tvAudio.volume,7);
  devices.press('tv','power');
  await assert.rejects(request('tv','/state/device/deviceinfo'), {code:'ECONNRESET'});
  devices.press('tv','power');
  assert.equal((await request('tv','/state/device/deviceinfo')).STATUS.RESULT,'SUCCESS');
  assert.equal(devices.panel().barVolume,12);
  devices.press('tv','input-volume-down');
  devices.press('tv','hold-input');
  const later = Date.now() + 61000;
  t.mock.method(Date, 'now', () => later);
  assert.equal(devices.panel().overlay,'demo');
  devices.press('tv','hold-input');
  assert.equal(devices.panel().overlay,'');
});

test('soundbar identity can be read from Speaker Information when device info omits it', async t => {
  const {devices, request} = await fixture(t);
  devices.setLink('bar','ethernet',true);
  const info = (await request('bar','/state/device/deviceinfo')).ITEMS[0].VALUE;
  assert.equal(info.SETTINGS_ROOT,'audio_settings');
  assert(!('SERIAL_NUMBER' in info));
  const path = '/menu_native/dynamic/audio_settings/system/system_information/speaker_information/serial_number';
  assert.equal((await request('bar',path)).ITEMS[0].VALUE,'fixture-b');
});

test('soundbar controls work offline and share inputs, volume and system settings with Lumo', async t => {
  const {devices, request} = await fixture(t);
  const read = async leaf => (await request('bar','/menu_native/dynamic/audio_settings/'+leaf)).ITEMS[0].VALUE;
  devices.setLink('bar','ethernet', false);
  devices.press('bar','power-volume-up');
  devices.press('bar','power-volume-down');
  devices.press('bar','volume-up');
  devices.press('bar','hold-bluetooth');
  assert.equal(devices.panel().barMessage,'Bluetooth pairing');
  devices.saveTestWifi('bar');
  assert.equal(await read('audio/volume'),13);
  assert.equal(await read('system/vizio_tv_remote'),'Off');
  assert.equal(await read('system/eco_power'),'Off');
  assert.equal(await read('input/current_input'),'Bluetooth');
  devices.press('bar','hold-power');
  assert.equal(devices.panel().barMessage,'Subwoofer pairing');
  devices.press('bar','hold-input');
  assert.equal(await read('input/current_input'),'Optical');
  devices.press('bar','input');
  assert.equal(await read('input/current_input'),'Bluetooth');
  devices.setLink('bar','ethernet',true);
  devices.press('bar','bluetooth-volume-down');
  assert(!devices.panel().links.bar.savedSsid);
  assert.equal(await read('system/vizio_tv_remote'),'On');
  assert.equal(await read('system/eco_power'),'On');
  assert.equal(await read('audio/volume'),12);
  assert.equal(devices.panel().source,'HDMI-1');
});

test('soundbar input names use per-port metadata, survive reads and leave the current input alone', async t => {
  const {devices, request} = await fixture(t);
  devices.setLink('bar','ethernet',true);
  const input = (leaf, body) => request('bar','/menu_native/dynamic/audio_settings/input'+leaf,body);
  const source = devices.panel().barInput;
  const port = (await input('/input1')).ITEMS[0];
  const rename = name => ({REQUEST:'MODIFY', HASHVAL:port.HASHVAL, VALUE:{...port.VALUE, NAME:name}});
  assert.equal((await input('/input1',{...rename('Wrong'),HASHVAL:0})).STATUS.RESULT,'INVALID_PARAMETER');
  assert.equal((await input('/input1',rename('Radio'))).STATUS.RESULT,'SUCCESS');
  assert.equal((await input('')).ITEMS[1].VALUE.NAME,'Radio');
  assert.equal((await input('/input1',rename(''))).STATUS.RESULT,'SUCCESS');
  assert.equal(devices.barNames[1],'');
  assert.equal(devices.panel().barInput,source);
});

test('soundbar tuning has independent ranges and choices and resets to its own defaults', async t => {
  const {devices,request} = await fixture(t);
  devices.setLink('bar','ethernet',true);
  const put = (leaf,VALUE) => request('bar','/menu_native/dynamic/audio_settings/audio/'+leaf,
    {REQUEST:'MODIFY', HASHVAL:42, VALUE});
  const initial = {...devices.barAudio};
  for (const change of [['bass',-4], ['eq','Movie'], ['trusurround','On']]) {
    assert.equal((await put(...change)).STATUS.RESULT,'SUCCESS');
    assert.equal(devices.barAudio[change[0]],change[1]);
  }
  for (const change of [['bass',6], ['treble','2'], ['eq','On'], ['volume',99]]) {
    assert.equal((await put(...change)).STATUS.RESULT,'INVALID_PARAMETER');
  }
  devices.factoryReset('bar');
  assert.deepEqual(devices.barAudio,initial);
});

test('provisioning Wi-Fi on a setup hotspot brings only the selected device onto the home LAN', async t => {
  const {devices, request} = await fixture(t);
  for (const kind of ['tv','bar']) {
    devices.setLink(kind,'ethernet',false);
    assert(devices.setPhoneNetwork(kind));
    let auth;
    if (kind === 'tv') {
      const start = await request(kind,'/pairing/start',{});
      const pair = await request(kind,'/pairing/pair',
        {RESPONSE_VALUE:'0123', PAIRING_REQ_TOKEN:start.ITEM.PAIRING_REQ_TOKEN});
      auth = pair.ITEM.AUTH_TOKEN;
    }
    const network = (leaf, body) => request(kind,
      '/menu_native/dynamic/'+(kind === 'tv' ? 'tv_settings' : 'audio_settings')+'/network/'+leaf, body, auth);
    assert.equal((await network('connection_status')).ITEMS[0].VALUE,'Disconnected');
    await network('current_access_point', {HASHVAL:63, VALUE:[{NAME:'Test Wi-Fi'}]});
    assert.equal((await network('set_wifi_password',{HASHVAL:63,VALUE:'incorrect'})).STATUS.RESULT,'INVALID_PARAMETER');
    assert(!devices.panel().links[kind].savedSsid);
    assert(devices.panel().links[kind].hotspot);
    assert.equal((await network('set_wifi_password',{HASHVAL:63,VALUE:'fixture-only'})).STATUS.RESULT,'SUCCESS');
    assert.equal(devices.panel().phoneNetwork, 'none');
    assert.equal(devices.panel().links[kind].hotspot, false);
    await assert.rejects(network('connection_status'), {code:'ECONNRESET'});
    devices.setPhoneNetwork('home');
    assert.equal((await network('connection_type')).ITEMS[0].VALUE,'Wireless');
    assert.equal((await network('current_ssid_name')).ITEMS[0].VALUE,'Test Wi-Fi');
  }
});

test('factory reset and cable or power changes release only the affected hotspot', async t => {
  const {devices} = await fixture(t);
  for (const kind of ['tv','bar']) {
    const peer = kind === 'tv' ? 'bar' : 'tv';
    devices.saveTestWifi(peer);
    const before = devices.panel().links[peer];
    for (const interrupt of ['power','radio','cable','reset']) {
      assert(devices.setPhoneNetwork(kind));
      if (interrupt === 'power') devices.press(kind,'power');
      if (interrupt === 'radio') devices.setLink(kind,'wifi',false);
      if (interrupt === 'cable') devices.setLink(kind,'ethernet',true);
      if (interrupt === 'reset') devices.factoryReset(kind);
      assert.equal(devices.panel().phoneNetwork,'none');
      devices.setPhoneNetwork('home');
      if (interrupt === 'power') devices.press(kind,'power');
      if (interrupt === 'radio') devices.setLink(kind,'wifi',true);
      if (interrupt === 'cable') devices.setLink(kind,'ethernet',false);
    }
    devices.saveTestWifi(kind);
    devices.setLink(kind,'ethernet',true);
    devices.press(kind,'power');
    devices.press(kind,'power');
    devices.setLink(kind,'ethernet',false);
    assert.equal(devices.panel().links[kind].active,'Wireless');
    devices.setLink(kind,'ethernet',true);
    devices.setLink(kind,'wifi',false);
    devices.factoryReset(kind);
    assert.deepEqual(devices.panel().links[kind],
      {ethernet:true, wifi:true, savedSsid:'', active:'Ethernet', hotspot:false, reachable:true});
    assert.deepEqual(devices.panel().links[peer],before);
    devices.setLink(kind,'ethernet',false);
    assert(devices.panel().links[kind].hotspot);
    devices.forgetWifi(peer);
  }
});

test('Lumo reads and controls the soundbar setup hotspot from the home network', async t => {
  const {devices, request} = await fixture(t);
  const cast = (leaf, body) => request('bar','/menu_native/dynamic/audio_settings/cast/'+leaf,body);
  const action = {REQUEST:'ACTION', HASHVAL:66, VALUE:1};
  devices.setLink('bar','ethernet',true);
  assert.equal((await cast('soft_ap_status')).ITEMS[0].VALUE,'Off');
  assert.equal((await cast('start_soft_ap',action)).STATUS.RESULT,'SUCCESS');
  assert.equal((await cast('soft_ap_status')).ITEMS[0].VALUE,'On');
  assert.equal(devices.panel().links.bar.active,'Ethernet');
  assert(devices.setPhoneNetwork('bar'));
  assert.equal((await cast('stop_soft_ap',action)).STATUS.RESULT,'SUCCESS');
  assert.equal(devices.panel().phoneNetwork,'none');
  devices.setPhoneNetwork('home');
  devices.setLink('bar','ethernet',false);
  assert(devices.setPhoneNetwork('bar'));
  assert.equal((await cast('soft_ap_status')).ITEMS[0].VALUE,'On');
});

test('advertised reset actions clear only the target and require the firmware action request', async t => {
  const {devices, request} = await fixture(t);
  devices.saveTestWifi('bar');
  devices.saveTestWifi('tv');
  const start = await request('tv','/pairing/start',{});
  const credentials = {RESPONSE_VALUE:'0123', PAIRING_REQ_TOKEN:start.ITEM.PAIRING_REQ_TOKEN};
  const pair = await request('tv','/pairing/pair',credentials);
  for (const [kind, endpoint] of [
    ['tv', 'tv_settings/system/reset_and_admin/factory_reset'],
    ['bar', 'audio_settings/system/reset_defaults'],
  ]) {
    const path = '/menu_native/dynamic/' + endpoint, auth = kind === 'tv' ? pair.ITEM.AUTH_TOKEN : '';
    const {HASHVAL, VALUE} = (await request(kind, path, undefined, auth)).ITEMS[0];
    const rejected = await request(kind, path, {REQUEST:'MODIFY', HASHVAL, VALUE}, auth);
    assert.equal(rejected.STATUS.RESULT, 'INVALID_PARAMETER');
    assert.equal(devices.panel().links[kind].active,'Wireless');
    assert.equal((await request(kind, path, {REQUEST:'ACTION', HASHVAL, VALUE}, auth)).STATUS.RESULT, 'SUCCESS');
    assert(devices.panel().links[kind].hotspot);
    if (kind === 'tv') assert.equal(devices.panel().links.bar.active,'Wireless');
  }
});

async function pairedTvMenu({devices, request}) {
  devices.saveTestWifi('tv');
  const start = await request('tv','/pairing/start',{});
  const pair = await request('tv','/pairing/pair',{
    RESPONSE_VALUE:'0123', PAIRING_REQ_TOKEN:start.ITEM.PAIRING_REQ_TOKEN
  });
  return (key, body, view = 'dynamic') =>
    request('tv', '/menu_native/'+view+'/tv_settings/'+key, body, pair.ITEM.AUTH_TOKEN);
}

test('the mixed remote check restores the original inputs even after a Lumo Player failure', async t => {
  const target = await fixture(t);
  const tv = await pairedTvMenu(target);
  const inputs = async () => (await tv('devices/current_inputs')).ITEMS[0].VALUE;
  const original = await inputs();
  const hub = layoutHub();
  await assert.rejects(target.devices.withLumoHub(hub,async () => {
    const selected = (await inputs()).filter(i => i.SELECTED);
    assert.deepEqual(selected.map(i => i.NAME),['Lumo Hub']);
    await assert.rejects(target.devices.withLumoHub(hub,async () => {}),/already has a player/);
    throw Error('Interrupted playback');
  }),/Interrupted playback/);
  assert.deepEqual(await inputs(),original);
});

test('a TV can have accepted Cast terms and an independent Google privacy choice', async t => {
  const target = await fixture(t);
  const tv = await pairedTvMenu(target);
  const {devices,request} = target;
  devices.controls.active = true;
  devices.setLink('bar','ethernet',true);
  const field = 'cast/google_privacy_policy';
  const read = async () => [
    (await tv('cast/tos_accepted')).ITEMS[0].VALUE,
    (await tv(field)).ITEMS[0].VALUE,
    (await request('bar','/menu_native/dynamic/audio_settings/'+field)).ITEMS[0].VALUE,
  ];
  assert.deepEqual(await read(),['true','FALSE','On']);
  devices.requireTerms();
  assert.deepEqual(await read(),['false','FALSE','On']);
  assert.deepEqual(devices.controls.writes,[]);
});

test('the simulated Google opt-in is one TV write and leaves terms and the soundbar alone', async t => {
  const target = await fixture(t);
  const tv = await pairedTvMenu(target);
  const {devices,request} = target;
  devices.controls.active = true;
  devices.setLink('bar','ethernet',true);
  const field = 'cast/google_privacy_policy';
  const bar = body => request('bar','/menu_native/dynamic/audio_settings/'+field,body);
  const body = {REQUEST:'MODIFY',VALUE:'TRUE',HASHVAL:(await tv(field)).ITEMS[0].HASHVAL};
  assert.notEqual((await tv('cast/tos_accepted',body)).STATUS.RESULT,'SUCCESS');
  assert.notEqual((await bar({...body,HASHVAL:(await bar()).ITEMS[0].HASHVAL})).STATUS.RESULT,'SUCCESS');
  for (const change of [{VALUE:'FALSE'}, {VALUE:true}, {REQUEST:'ACTION'}, {HASHVAL:-1}])
    assert.notEqual((await tv(field,{...body,...change})).STATUS.RESULT,'SUCCESS');
  assert.equal((await tv(field,body)).STATUS.RESULT,'SUCCESS');
  assert.notEqual((await tv(field,body)).STATUS.RESULT,'SUCCESS');
  assert.equal((await tv(field)).ITEMS[0].VALUE,'TRUE');
  assert.equal((await tv('cast/tos_accepted')).ITEMS[0].VALUE,'true');
  assert.equal((await bar()).ITEMS[0].VALUE,'On');
  assert.deepEqual(devices.controls.writes,[['tv',field]]);
});

test('a TV setup broadcast can stop without changing the soundbar or the wired link', async t => {
  const target = await fixture(t);
  const {devices,request} = target;
  const tv = await pairedTvMenu(target);
  const bar = (name,body) => request('bar','/menu_native/dynamic/audio_settings/cast/'+name,body);
  for (const kind of ['tv','bar']) devices.setLink(kind,'ethernet',true);
  const read = async () => [
    (await tv('cast/soft_ap_status')).ITEMS[0].VALUE,
    (await bar('soft_ap_status')).ITEMS[0].VALUE
  ];
  const action = {REQUEST:'ACTION', HASHVAL:67, VALUE:1};
  assert.deepEqual(await read(),['Off','Off']);
  assert.equal((await tv('cast/start_soft_ap',action)).STATUS.RESULT,'SUCCESS');
  assert.deepEqual(await read(),['On','Off']);
  assert.equal((await bar('start_soft_ap',{...action,HASHVAL:66})).STATUS.RESULT,'SUCCESS');
  assert.equal((await tv('cast/stop_soft_ap',{...action,HASHVAL:66})).STATUS.RESULT,'INVALID_PARAMETER');
  assert.deepEqual(await read(),['On','On']);
  assert.equal((await tv('cast/stop_soft_ap',action)).STATUS.RESULT,'SUCCESS');
  assert.deepEqual(await read(),['Off','On']);
  devices.restartTvBroadcast();
  devices.ignoreNextTvStop();
  assert.equal((await tv('cast/stop_soft_ap',action)).STATUS.RESULT,'SUCCESS');
  assert.deepEqual(await read(),['On','On']);
  assert.equal((await tv('cast/soft_ap_status',action)).STATUS.RESULT,'INVALID_PARAMETER');
  assert.deepEqual(await read(),['On','On']);
  assert.equal((await tv('cast/stop_soft_ap',action)).STATUS.RESULT,'SUCCESS');
  assert.deepEqual(await read(),['Off','On']);
  assert.equal(devices.broadcastActions.filter(([kind,name])=>kind==='tv' && name==='stop_soft_ap').length,3);
  for (const kind of ['tv','bar']) assert.equal(devices.panel().links[kind].active,'Ethernet');
});

test('timer shortcuts share the advertised values and the simulated TV clears both on reset', async t => {
  const tv = await fixture(t);
  const call = await pairedTvMenu(tv);
  const read = async menu => (await menu('timers')).ITEMS.map(row => row.VALUE);
  const rows = (await call('timers', undefined, 'static')).ITEMS;
  assert.deepEqual(rows.map(row => row.CNAME), ['sleep_timer','auto_power_off_timer']);
  assert.deepEqual(await read(call), ['Off','Off']);
  for (const {CNAME, HASHVAL, ELEMENTS} of rows) {
    const set = (hash, value) =>
      call('timers/'+CNAME, {REQUEST:'MODIFY', HASHVAL:hash, VALUE:value});
    assert.equal((await set(HASHVAL+1, ELEMENTS[1])).STATUS.RESULT,'INVALID_PARAMETER');
    assert.equal((await set(HASHVAL, 'invalid')).STATUS.RESULT,'INVALID_PARAMETER');
    assert.equal((await set(HASHVAL, ELEMENTS[1])).ITEMS[0].VALUE, ELEMENTS[1]);
  }
  assert.deepEqual(await read(call), ['30 minutes','10 minutes']);
  tv.devices.factoryReset('tv');
  tv.devices.press('tv','input-volume-up');
  assert.deepEqual(await read(await pairedTvMenu(tv)), ['Off','Off']);
});

test('picture comparison reads live signal flags, respects locked controls and restores latency', async t => {
  const {devices, request} = await fixture(t);
  const call = await pairedTvMenu({devices, request});
  const info = 'system/system_information/tv_information';
  const more = 'picture/more_picture';
  const change = (HASHVAL, VALUE) => ({REQUEST:'MODIFY', HASHVAL, VALUE});
  Object.assign(devices.picture, {resolution:'1080p', latency:'On', colorSpace:'Auto', colorDisabled:true});
  const signal = async () => Object.fromEntries((await call(info)).ITEMS.map(i => [i.CNAME, i.VALUE]));
  assert.deepEqual(await signal(), {source_type:'HDMI', resolution:'1080p', vertical_frequency:'120', hdr:'No'});
  const read = async name => (await call(more+'/'+name)).ITEMS[0];
  assert.deepEqual((await call(more+'/color_space', undefined, 'static')).ITEMS[0].ELEMENTS,['Auto','YCbCr','RGB']);
  assert.equal((await read('color_space')).ENABLED,'FALSE');
  assert.equal((await call(more+'/color_space',change(45,'RGB'))).STATUS.RESULT, 'INVALID_PARAMETER');
  assert.equal((await read('color_space')).VALUE, 'Auto');
  assert.equal((await read('reduce_judder')).HIDDEN, 'TRUE');
  const modes = (await request('tv','/state/device/deviceinfo')).ITEMS[0].VALUE.SYSTEM_PICTURE_MODES;
  for (const mode of [...modes, modes[0]]) {
    assert.equal((await call('picture/picture_mode',change(44,mode))).ITEMS[0].VALUE,mode);
    for (const latency of ['Off','On']) {
      const response = await call(more+'/game_low_latency',change(46,latency));
      assert.equal(response.ITEMS[0].VALUE, latency);
      assert.equal((await read('reduce_judder')).ENABLED === 'FALSE', latency === 'On');
    }
  }
  assert.equal((await call(more+'/game_low_latency',change(45,'Off'))).STATUS.RESULT, 'INVALID_PARAMETER');
  assert.equal((await read('game_low_latency')).VALUE, 'On');
  await call('devices/current_input',change(47,'cast'));
  assert.deepEqual(await signal(), {source_type:'CAST'});
  await call('devices/current_input',change(47,'hdmi1'));
  assert.equal((await signal()).resolution,'1080p');
  devices.factoryReset('tv');
  assert.equal(devices.picture.latency, null);
});

test('TV terms are read-only, survive pairing and block launches until a user decides on TV', async t => {
  const {devices, request} = await fixture(t);
  devices.setLink('tv','ethernet',true);
  devices.factoryReset('tv');
  devices.press('tv','input-volume-up');
  const challenge = await request('tv','/pairing/start',{});
  const token = (await request('tv','/pairing/pair',{RESPONSE_VALUE:'0123',
    PAIRING_REQ_TOKEN:challenge.ITEM.PAIRING_REQ_TOKEN, DEVICE_NAME:'Phone', DEVICE_ID:'phone'})).ITEM.AUTH_TOKEN;
  const command = (path, body) => request('tv',path,body,token);
  const path = '/menu_native/dynamic/tv_settings/cast/tos_accepted';
  assert.equal((await command('/app/list')).STATUS.RESULT,'URI_NOT_FOUND');
  await devices.withLumoHub(layoutHub(),async () => {
    assert.deepEqual(await command('/app/list'),{STATUS:{RESULT:'SUCCESS'},COMPLETE:false,ITEMS:[]});
  });
  const read = async () => (await command(path)).ITEMS[0].VALUE;
  assert.equal(await read(),'false');
  assert.equal((await command(path,{VALUE:true})).STATUS.RESULT,'INVALID_PARAMETER');
  assert.equal(await read(),'false');
  const launch = () => command('/app/launch',{VALUE:{APP_ID:'17',NAME_SPACE:4,MESSAGE:'https://player.example.org/'}});
  const foreground = async () => (await command('/app/current')).ITEM.VALUE.APP_ID;
  await launch();
  assert.equal(await foreground(),'1');
  const key = (CODESET,CODE) => command('/key_command/',{KEYLIST:[{CODESET,CODE,ACTION:'KEYPRESS'}]});
  for (const accept of [false,true]) {
    await key(4,15);
    await key(4,8);
    assert.match(devices.panel().termsScreen,/Network/);
    await key(3,2);
    await key(3,2);
    assert.match(devices.panel().termsScreen,/Skip/);
    if (accept) await key(3,1);
    assert.equal(await read(),'false');
    await key(3,2);
    assert.equal(await read(),String(accept));
    await launch();
    assert.equal(await foreground(),accept ? '17' : '1');
  }
  devices.factoryReset('bar');
  assert.equal(await read(),'true');
  devices.factoryReset('tv');
  assert.equal(devices.panel().termsAccepted,false);
});
