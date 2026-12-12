// Exercises the virtual hardware's loopback endpoints and the wizard's Android routing decisions.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import https from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { before, test } from 'node:test';
import { networkNames, startDevices } from './devices.mjs';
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
