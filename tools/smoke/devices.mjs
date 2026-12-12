// Loopback-only SmartCast and Jellyfin fixtures for the Android Emulator’s host alias.
import https from 'node:https';
import http from 'node:http';
import { randomBytes } from 'node:crypto';

const tvInputs = ['HDMI-1', 'HDMI-2', 'HDMI-3', 'SmartCast'];
const barInputs = ['AUX 1', 'AUX 2', 'Digital', 'Optical', 'Bluetooth', 'USB'];
const privacyDefaults = {smart_interactivity:'On', limit_ad_tracking:'Off', ad_replacement:'On'};
const barDefaults = {vizio_tv_remote:'On', eco_power:'On'};
export const networkNames = {home:'Test Wi-Fi', tv:'VIZIO TV Setup', bar:'VIZIO Soundbar Setup'};
export const homePassword = 'fixture-only';
const toggle = value => value === 'On' ? 'Off' : 'On';
const next = (options, current) => options[(options.indexOf(current) + 1) % options.length];

export async function startDevices(tls, ports = {tv:7345, bar:9000}) {
  const boundPorts = {};
  let token = randomBytes(16).toString('hex');
  const keys = [];
  const pairing = [];
  const launched = [];
  const tvAudio = {volume: 6, mute: 'Off', tv_speakers: 'Off'};
  const barAudio = {volume: 12, mute: 'Off'};
  const audioWrites = [];
  const picture = {brightness: 50, mode: 'Standard'};
  const hdmiColor = {hdmi1:'On', hdmi3:'Off'};
  let source = 'HDMI-1', pairedPhone, pendingPin = false, tvPower = 1, barPower = 1;
  let otherPhones = [{'DEVICE ID':'another', 'DEVICE NAME':'Tablet'}];
  let powerMode = 'Eco Mode', barInput = 'Optical', barMessage = '';
  let phoneNetwork = 'home', setupScreen = '', demoAt = 0, confirmUntil = 0;
  const newNetwork = () => ({ethernet:false, wifi:true, savedSsid:'', selected:''});
  const networks = {tv:newNetwork(), bar:newNetwork()};
  let barHotspotRequested = false;
  const barSystem = {...barDefaults};
  let foreground = {NAME_SPACE: 5, APP_ID: '1', MESSAGE: null};
  const settings = {...privacyDefaults};
  const servers = [];
  const jellyfinKey = randomBytes(16).toString('hex');
  const secondKey = randomBytes(16).toString('hex');
  const secondSessionRequests = [];
  let jellyfinPort, paused = false;
  const sessionRequests = [];
  function networkStatus(kind) {
    const {ethernet, wifi, savedSsid} = networks[kind];
    const awake = (kind === 'tv' ? tvPower : barPower) !== 0;
    const canUseHome = awake || kind === 'bar' || powerMode === 'Quick Start';
    const homeLink = ethernet ? 'Ethernet' : wifi && savedSsid ? 'Wireless' : '';
    const hotspot = awake && wifi && (!homeLink || (kind === 'bar' && barHotspotRequested));
    return {ethernet, wifi, savedSsid, active:canUseHome ? homeLink : '', hotspot};
  }
  function checkPhoneConnection() {
    if (Object.hasOwn(networks, phoneNetwork) && !networkStatus(phoneNetwork).hotspot) phoneNetwork = 'none';
  }
  function reachable(kind) {
    const {active, hotspot} = networkStatus(kind);
    return phoneNetwork === 'home' ? Boolean(active) : phoneNetwork === kind && hotspot;
  }
  function setLink(kind, link, enabled) {
    if (!Object.hasOwn(networks, kind) || !['ethernet','wifi'].includes(link) || typeof enabled !== 'boolean')
      throw Error('Unknown device link');
    networks[kind][link] = enabled;
    if (kind === 'bar') barHotspotRequested = false;
    checkPhoneConnection();
  }
  function saveWifi(kind, ssid, password) {
    if (ssid !== networkNames.home || password !== homePassword) throw Error('INVALID_PARAMETER');
    networks[kind].savedSsid = ssid;
    if (kind === 'bar') {
      barHotspotRequested = false;
      barMessage = '';
    }
    checkPhoneConnection();
  }
  function forgetWifi(kind) {
    networks[kind].savedSsid = '';
    networks[kind].selected = '';
    checkPhoneConnection();
  }
  function tvOverlay() {
    if (setupScreen === 'language' && Date.now() >= demoAt) setupScreen = 'demo';
    return Date.now() < confirmUntil ? 'reset' : setupScreen;
  }
  function factoryReset(kind) {
    if (phoneNetwork === kind) phoneNetwork = 'none';
    networks[kind] = {...newNetwork(), ethernet:networks[kind].ethernet};
    if (kind === 'bar') {
      barHotspotRequested = false;
      Object.assign(barSystem, barDefaults);
      Object.assign(barAudio, {volume:12, mute:'Off'});
      barPower = 1;
      barInput = 'Optical';
      barMessage = 'Factory settings restored';
    } else {
      pairedPhone = undefined;
      otherPhones = [];
      pendingPin = false;
      token = randomBytes(16).toString('hex');
      powerMode = 'Eco Mode';
      tvPower = 1;
      source = tvInputs[0];
      setupScreen = 'language';
      demoAt = Date.now() + 60000;
      confirmUntil = 0;
      foreground = {NAME_SPACE:5, APP_ID:'1', MESSAGE:null};
      Object.assign(settings, privacyDefaults);
      Object.assign(tvAudio, {volume:6, mute:'Off', tv_speakers:'On'});
      Object.assign(picture, {brightness:50, mode:'Standard'});
      Object.assign(hdmiColor, {hdmi1:'Off', hdmi3:'Off'});
    }
  }
  function adjustVolume(bar, louder) {
    if (!bar && tvAudio.tv_speakers === 'Off') return;
    const audio = bar ? barAudio : tvAudio;
    audio.volume = Math.max(0, Math.min(bar ? 35 : 100, audio.volume + (louder ? 1 : -1)));
  }
  function press(kind, key) {
    const bar = kind === 'bar';
    if (!bar && kind !== 'tv') throw Error('Unknown device');
    if (key === 'power') {
      if (bar) { barPower = barPower ? 0 : 1; barMessage = ''; }
      else { tvPower = tvPower ? 0 : 1; confirmUntil = 0; }
      checkPhoneConnection();
      return;
    }
    if (!(bar ? barPower : tvPower)) return;
    if (bar) barMessage = '';
    if (key === 'volume-up' || key === 'volume-down') adjustVolume(bar, key === 'volume-up');
    else if (key === 'input') {
      if (bar) barInput = next(barInputs, barInput);
      else if (!tvOverlay()) source = next(tvInputs, source);
    } else if (!bar) {
      if (key === 'input-volume-up') {
        if (['language','demo'].includes(tvOverlay())) setupScreen = '';
      } else if (key === 'input-volume-down') confirmUntil = Date.now() + 15000;
      else if (key === 'hold-input') {
        if (tvOverlay() === 'reset') factoryReset('tv');
        else if (setupScreen === 'demo') setupScreen = '';
      } else throw Error('Unknown TV button');
    } else {
      switch (key) {
        case 'bluetooth': barInput = 'Bluetooth'; break;
        case 'hold-bluetooth': barInput = 'Bluetooth'; barMessage = 'Bluetooth pairing'; break;
        case 'hold-power': barMessage = 'Subwoofer pairing'; break;
        case 'hold-input': barInput = 'Optical'; barMessage = 'Detected optical input'; break;
        case 'bluetooth-volume-down': factoryReset('bar'); break;
        case 'power-volume-up': barSystem.vizio_tv_remote = toggle(barSystem.vizio_tv_remote); break;
        case 'power-volume-down': barSystem.eco_power = toggle(barSystem.eco_power); break;
        default: throw Error('Unknown soundbar button');
      }
    }
  }
  function reply(bar, path, method, body, auth) {
    const items = (...ITEMS) => ({ ITEMS });
    const value = VALUE => items({ VALUE });
    const audio = bar ? barAudio : tvAudio;
    if (path === '/state/device/deviceinfo') return value({
      SETTINGS_ROOT: bar ? 'audio_settings' : 'tv_settings',
      MODEL_NAME: bar ? 'Test Soundbar' : 'Test Display',
      SERIAL_NUMBER: bar ? 'fixture-b' : 'fixture-a'
    });
    if (path === '/pairing/start' || path === '/pairing/cancel') {
      if (bar) throw Error('URI_NOT_FOUND');
      pairing.push(path);
      pendingPin = path === '/pairing/start';
      return path === '/pairing/start' ? { ITEM: { CHALLENGE_TYPE: 1, PAIRING_REQ_TOKEN: pairing.length } } : {};
    }
    if (path === '/pairing/pair') {
      if (bar || !pendingPin || tvOverlay() || !tvPower || body.RESPONSE_VALUE !== '0123' ||
          body.PAIRING_REQ_TOKEN !== pairing.length) throw Error('WRONG_PIN');
      pendingPin = false;
      pairedPhone = {'DEVICE ID': body.DEVICE_ID, 'DEVICE NAME': body.DEVICE_NAME};
      return { ITEM: { AUTH_TOKEN: token } };
    }
    if (!bar && auth !== token) throw Error('UNAUTHORIZED');
    const reset = {CNAME:bar ? 'reset_defaults' : 'factory_reset', NAME:'Factory reset',
      TYPE:'T_ACTION_V1', HASHVAL:67, VALUE:1};
    const resetPath = bar ? '/audio_settings/system/reset_defaults' : '/tv_settings/system/reset_and_admin/factory_reset';
    if (path.endsWith(resetPath)) {
      if (method === 'PUT') {
        if (!path.startsWith('/menu_native/dynamic/') || body.REQUEST !== 'ACTION' ||
            body.HASHVAL !== reset.HASHVAL || body.VALUE !== reset.VALUE) throw Error('INVALID_PARAMETER');
        factoryReset(bar ? 'bar' : 'tv');
      }
      return items(reset);
    }
    if (path === '/key_command/') {
      for (const key of body.KEYLIST) {
        keys.push([bar ? 'bar' : 'tv', key.CODESET, key.CODE]);
        if (key.CODESET === 11 && [0,1].includes(key.CODE)) {
          if (bar) barPower = key.CODE;
          else tvPower = key.CODE;
          checkPhoneConnection();
        }
        if (key.CODESET !== 5 || (!bar && tvAudio.tv_speakers === 'Off')) continue;
        if ([0,1].includes(key.CODE)) adjustVolume(bar, key.CODE === 1);
        if (key.CODE === 4) audio.mute = toggle(audio.mute);
      }
      return {};
    }
    if (path === '/state/device/power_mode') {
      if (!bar && tvPower === null) throw Error('UNAVAILABLE');
      return items({ CNAME: 'power_mode', VALUE: bar ? barPower : tvPower });
    }
    if (path.endsWith('/current_inputs')) return value(tvInputs.map((name, i) => ({
      CNAME:name === 'SmartCast' ? 'cast' : 'hdmi'+(i+1), NAME:name, ENABLED:true, SELECTED:source === name
    })));
    if (path.endsWith('/devices/current_input')) {
      if (method === 'PUT') source = body.VALUE;
      return items({CNAME:'current_input', VALUE:source, HASHVAL:47});
    }
    const port = path.match(/\/tv_settings\/devices\/(hdmi\d+)(\/hdmi_color)?$/);
    if (!bar && port && Object.hasOwn(hdmiColor,port[1])) {
      const name = port[1];
      if (method === 'PUT') {
        if (!port[2] || body.HASHVAL !== 83 || !['On','Off'].includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        hdmiColor[name] = body.VALUE;
      }
      return items({CNAME:'hdmi_color', TYPE:'T_LIST_V1', ELEMENTS:['Off','On'], VALUE:hdmiColor[name], HASHVAL:83});
    }
    if (path.endsWith('/tv_settings')) return items({CNAME:'system', NAME:'System', TYPE:'T_MENU_V1'},
      {CNAME:'audio', NAME:'Audio', TYPE:'T_MENU_V1'});
    const mode = {CNAME:'power_mode', NAME:'Power Mode', TYPE:'T_LIST_V1', VALUE:powerMode,
      HASHVAL:72, ELEMENTS:['Eco Mode','Quick Start']};
    if (path.endsWith('/tv_settings/system/power_mode')) {
      if (method === 'PUT') {
        if (body.HASHVAL !== mode.HASHVAL || !mode.ELEMENTS.includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        powerMode = body.VALUE;
      }
      return items({...mode, VALUE:powerMode});
    }
    if (path.endsWith('/tv_settings/system')) return items(
      {CNAME:'mobile_devices', NAME:'Mobile Devices', TYPE:'T_MENU_V1'},
      {CNAME:'reset_and_admin', NAME:'Reset & Admin', TYPE:'T_MENU_V1'},
      mode);
    if (path.endsWith('/system/mobile_devices')) return items({CNAME:'paired_devices', NAME:'Paired devices',
      TYPE:'T_LIST_PAIRED_DEVICES_V1', VALUE:[...otherPhones, ...(pairedPhone ? [pairedPhone] : [])]});
    if (path === '/app/current') return {ITEM: {VALUE: foreground}};
    if (path === '/app/launch' && method === 'PUT') {
      launched.push(body.VALUE);
      foreground = body.VALUE;
      return {};
    }
    if (path.includes('/tv_settings/picture')) {
      const brightness = {CNAME:'brightness', NAME:'Brightness', TYPE:'T_VALUE_V1', VALUE:picture.brightness,
        MINIMUM:0, MAXIMUM:100, INCREMENT:1, HASHVAL:43};
      const mode = {CNAME:'picture_mode', NAME:'Picture mode', TYPE:'T_LIST_V1', VALUE:picture.mode, ELEMENTS:['Standard','Movie','Game'], HASHVAL:44};
      if (path.endsWith('/picture')) return items(mode,brightness);
      if (path.endsWith('/picture_mode')) {
        if (method === 'PUT') picture.mode = body.VALUE;
        return items({...mode, VALUE:picture.mode});
      }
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
      return items(...(path.endsWith('/reset_and_admin') ? [reset] : []),
        ...names.map(CNAME => ({ CNAME, NAME: CNAME, TYPE: 'T_LIST_V1', HASHVAL: 41,
        ELEMENTS: ['Off','On'], VALUE: settings[CNAME] })));
    }
    if (path.startsWith('/menu_native/dynamic/'+(bar ? 'audio_settings' : 'tv_settings')+'/network/')) {
      const name = path.split('/').at(-1);
      const kind = bar ? 'bar' : 'tv';
      const network = networks[kind];
      const link = networkStatus(kind).active;
      if (name === 'connection_type') return value(link || 'Wireless');
      if (name === 'connection_status') return value(link ? 'Connected' : 'Disconnected');
      if (name === 'current_ssid_name') return value(link === 'Wireless' ? network.savedSsid : '');
      if (name === 'wireless_access_points') return value(network.wifi ? [{NAME:networkNames.home, EM:'WPA2'}] : []);
      if (!['start_ap_search','stop_ap_search','current_access_point','set_wifi_password'].includes(name))
        throw Error('URI_NOT_FOUND');
      if (method === 'PUT') {
        if (body.HASHVAL !== 63) throw Error('INVALID_PARAMETER');
        if (name === 'current_access_point') network.selected = body.VALUE[0].NAME;
        if (name === 'set_wifi_password') {
          if (!network.wifi) throw Error('INVALID_PARAMETER');
          saveWifi(kind, network.selected, body.VALUE);
        }
      }
      return items({CNAME:name,HASHVAL:63,TYPE:'T_ACTION_V1',VALUE:1});
    }
    if (bar && path.startsWith('/menu_native/dynamic/audio_settings/cast/')) {
      const name = path.split('/').at(-1);
      if (name === 'soft_ap_status') return value(networkStatus('bar').hotspot ? 'On' : 'Off');
      if (!['start_soft_ap','stop_soft_ap'].includes(name)) throw Error('URI_NOT_FOUND');
      // On the home network the soundbar also offers an explicit setup-hotspot control.
      const enabled = networks.bar.wifi && Boolean(networkStatus('bar').active);
      if (method === 'PUT') {
        if (!enabled || body.HASHVAL !== 66 || body.REQUEST !== 'ACTION') throw Error('INVALID_PARAMETER');
        barHotspotRequested = name === 'start_soft_ap';
        checkPhoneConnection();
      }
      return items({CNAME:name, HASHVAL:66, TYPE:'T_ACTION_V1', VALUE:1, ENABLED:enabled});
    }
    if (bar && path.endsWith('/input/current_input')) {
      if (method === 'PUT') {
        if (body.HASHVAL !== 61 || !barInputs.includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        barInput = body.VALUE;
        barMessage = '';
      }
      return items({CNAME:'current_input', VALUE:barInput, HASHVAL:61});
    }
    if (bar && path.endsWith('/input')) return items(...barInputs.map((NAME, i) => ({CNAME:'input'+i, NAME})));
    if (bar && path.endsWith('/audio_settings')) return items(
      ...['audio','input','system'].map(CNAME => ({CNAME, NAME:CNAME, TYPE:'T_MENU_V1'})));
    if (bar && path.includes('/audio_settings/system')) {
      const leaf = path.split('/').at(-1);
      if (method === 'PUT') {
        if (!Object.hasOwn(barSystem, leaf) || body.HASHVAL !== 64 || !['On','Off'].includes(body.VALUE))
          throw Error('INVALID_PARAMETER');
        barSystem[leaf] = body.VALUE;
      }
      return items(...(leaf === 'system' ? [reset] : []),
        ...Object.entries(barSystem).filter(([name]) => leaf === 'system' || leaf === name)
        .map(([CNAME, VALUE]) => ({CNAME, NAME:CNAME === 'eco_power' ? 'Energy Star' : 'VIZIO TV Remote',
          TYPE:'T_LIST_V1', VALUE, ELEMENTS:['Off','On'], HASHVAL:64})));
    }
    if (path.includes('/audio')) {
      if (method === 'PUT') {
        const name = path.split('/').at(-1);
        audioWrites.push([bar ? 'bar' : 'tv', name, body.VALUE]);
        if (!(name === 'mute' || (!bar && name === 'tv_speakers')) ||
            body.HASHVAL !== 42 || !['Off','On'].includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        audio[name] = body.VALUE;
      }
      return items(...Object.entries(audio).filter(([name]) => path.endsWith('/audio') || path.endsWith('/'+name))
        .map(([CNAME,VALUE]) => ({CNAME, VALUE, HASHVAL:42, ...(CNAME === 'volume'
          ? {TYPE:'T_VALUE_V1', MINIMUM:bar ? -12 : 0, MAXIMUM:bar ? 12 : 100, INCREMENT:1}
          : {TYPE:'T_LIST_V1', ELEMENTS:['Off','On']})})));
    }
    return items();
  }
  try {
    for (const bar of [false,true]) {
      const server = https.createServer(tls, async (req,res) => {
        if (!reachable(bar ? 'bar' : 'tv')) {
          req.socket.destroy();
          return;
        }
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
      await new Promise((resolve,reject) => server.once('error',reject).listen(bar ? ports.bar : ports.tv,'127.0.0.1',resolve));
      servers.push(server);
      boundPorts[bar ? 'bar' : 'tv'] = server.address().port;
    }
    const jellyfin = http.createServer((req,res) => {
      const second = req.url.startsWith('/second/');
      const base = second ? '/second' : '';
      const listing = req.method === 'GET' && req.url.startsWith(base+'/Sessions?');
      const pause = second && req.method === 'POST' && req.url === base+'/Sessions/fixture/Playing/Pause';
      const valid = (listing || pause) &&
        req.headers.authorization === 'MediaBrowser Client="lumo-remote", Token="' + (second ? secondKey : jellyfinKey) + '"';
      (second ? secondSessionRequests : sessionRequests).push(valid);
      if (valid && pause) paused = true;
      res.writeHead(valid ? 200 : 401, {'Content-Type':'application/json'});
      const session = {Id:'fixture', RemoteEndPoint:'10.0.2.2', NowPlayingItem:{Name:'Second server movie',
        RunTimeTicks:9000000000}, PlayState:{PositionTicks:500000000, IsPaused:paused, CanSeek:true}};
      res.end(valid ? JSON.stringify(second && listing ? [session] : []) : '{}');
    });
    await new Promise((resolve,reject) => jellyfin.once('error',reject).listen(0,'127.0.0.1',resolve));
    servers.push(jellyfin);
    jellyfinPort = jellyfin.address().port;
  } catch (e) { for (const server of servers) server.close(); throw e; }
  return { ports:boundPorts, keys, pairing, settings, picture, hdmiColor, launched, tvAudio, barAudio, audioWrites, sessionRequests, jellyfinPort, jellyfinKey,
    secondKey, secondSessionRequests,
    panel() {
      return {tvPower, barPower, source, powerMode, paired:Boolean(pairedPhone),
        pinVisible:Boolean(pendingPin && tvPower && !tvOverlay()), overlay:tvOverlay(),
        tvVolume:tvAudio.volume, speakers:tvAudio.tv_speakers, barVolume:barAudio.volume, barMute:barAudio.mute,
        barInput, barMessage, barSystem:{...barSystem}, phoneNetwork, networkNames, homePassword,
        links:Object.fromEntries(Object.keys(networks).map(kind =>
          [kind, {...networkStatus(kind), reachable:reachable(kind)}]))};
    },
    setLink, press, factoryReset, forgetWifi,
    saveTestWifi(kind) { saveWifi(kind, networkNames.home, homePassword); },
    setPhoneNetwork(kind) {
      if (kind !== 'home' && kind !== 'none' && !networkStatus(kind).hotspot) return false;
      phoneNetwork = kind;
      return true;
    },
    isPaused() { return paused; },
    setTvPower(on) { tvPower = on === null ? null : Number(on); checkPhoneConnection(); },
    showSmartCastHome() {
      source = 'SmartCast';
      foreground = {NAME_SPACE:4, APP_ID:'1', MESSAGE:'http://127.0.0.1:12345/scfs/sctv/main.html#/home'};
    },
    close() { for (const server of servers) { server.close(); server.closeAllConnections(); } } };
}
