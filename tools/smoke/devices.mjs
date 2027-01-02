// Loopback-only SmartCast and Jellyfin fixtures including TV terms, picture and HDMI controls.
// State stays in memory. Invalid commands fail without modifying the simulated device.
import https from 'node:https';
import { tvTerms } from './tvTerms.mjs';
import { startPlayers } from './players.mjs';
import { randomBytes } from 'node:crypto';
import { createTuner } from './tuner.mjs';
import { createPicture, pictureItems, picturePresets, signalInfo } from './picture.mjs';
import { controlFixture } from './controlFixture.mjs';

const inputId = (name, i) =>
  ({SmartCast:'cast', Antenna:'tuner', 'Lumo Hub':'lumohub'})[name] ?? 'hdmi'+(i+1);
const barInputs = ['AUX 1', 'AUX 2', 'Digital', 'Optical', 'Bluetooth', 'USB'];
const privacyDefaults = {smart_interactivity:'On', limit_ad_tracking:'Off', ad_replacement:'On'};
const barDefaults = {vizio_tv_remote:'On', eco_power:'On'};
const barTuning = {eq:'Music', bass:1, treble:0, subwoofer:2, trusurround:'Off', truvolume:'On'};
export const networkNames = {home:'Test Wi-Fi', tv:'VIZIO TV Setup', bar:'VIZIO Soundbar Setup'};
export const homePassword = 'fixture-only';
const toggle = value => value === 'On' ? 'Off' : 'On';
const next = (options, current) => options[(options.indexOf(current) + 1) % options.length];

// The TV and soundbar share a certificate that Lumo pins. Jellyfin has its own, because Lumo accepts only
// one that Android trusts.
export async function startDevices(tls, ports = {tv:7345, bar:9000}, webTls = tls, hub) {
  const lastHost = {tv:'',bar:''};
  const tvInputs = ['HDMI-1', 'HDMI-2', 'HDMI-3', 'Antenna', 'SmartCast'];
  if (hub) tvInputs.push('Lumo Hub');
  const boundPorts = {};
  let token = randomBytes(16).toString('hex');
  const keys = [];
  const pairing = [];
  const launched = [];
  const tvAudio = {volume: 6, mute: 'Off', tv_speakers: 'Off'};
  const barAudio = {volume:12, mute:'Off', ...barTuning};
  const barNames = barInputs.map(() => '');
  const audioWrites = [];
  const picture = createPicture();
  const controls = controlFixture();
  const timers = {sleep_timer:'Off', auto_power_off_timer:'Off'};
  let screenOffRequests = 0;
  const sizes = {hdmi1:0, hdmi3:5};
  const hdmiColor = {hdmi1:'On', hdmi3:'Off'};
  let source = 'HDMI-1', pairedPhone, pendingPin = false, tvPower = 1, barPower = 1;
  let slowStandby = false, enteringStandby = false;
  let tuner = createTuner();
  function selectSource(input, app) {
    if (!tvInputs.includes(input)) throw Error('INVALID_PARAMETER');
    tuner.cancel();
    terms.close();
    source = input;
    if (app) foreground = app;
  }
  function setTvPower(on) {
    tvPower = on === null ? null : Number(on);
    if (!tvPower) tuner.cancel();
    checkPhoneConnection();
  }
  let otherPhones = [{'DEVICE ID':'another', 'DEVICE NAME':'Tablet'}];
  let powerMode = 'Eco Mode', barInput = 'Optical', barMessage = '';
  let phoneNetwork = 'home', setupScreen = '', demoAt = 0, confirmUntil = 0;
  const newNetwork = () => ({ethernet:false, wifi:true, savedSsid:'', selected:'', broadcast:false});
  const networks = {tv:newNetwork(), bar:newNetwork()};
  let ignoreTvStop = false;
  const broadcastActions = [];
  const barSystem = {...barDefaults};
  let foreground = {NAME_SPACE: 5, APP_ID: '1', MESSAGE: null};
  function showSmartCastHome() {
    selectSource('SmartCast');
    foreground = {NAME_SPACE:4, APP_ID:'1', MESSAGE:'http://127.0.0.1:12345/scfs/sctv/main.html#/home'};
  }
  const settings = {...privacyDefaults};
  const servers = [];
  const terms = tvTerms();
  let players;
  let ignoreLaunch = false;
  let rejectedWrite;
  // Gate one reply after processing the request. Other connections must keep working.
  const delays = new Map();
  function holdReply(kind, path) {
    const id = kind + path;
    if (delays.has(id)) throw Error('Reply is already held');
    let resume;
    const gate = new Promise(resolve => { resume = resolve; });
    const hold = {
      gate, waiting: false,
      release() {
        if (delays.get(id) !== hold) return;
        delays.delete(id);
        hold.waiting = false;
        clearTimeout(timer);
        resume();
      },
    };
    const timer = setTimeout(hold.release, 15000);
    delays.set(id, hold);
    return hold;
  }
  function networkStatus(kind) {
    const {ethernet, wifi, savedSsid} = networks[kind];
    const awake = (kind === 'tv' ? tvPower : barPower) !== 0;
    const canUseHome = awake || kind === 'bar' || powerMode === 'Quick Start';
    const homeLink = ethernet ? 'Ethernet' : wifi && savedSsid ? 'Wireless' : '';
    const hotspot = awake && wifi && (!homeLink || networks[kind].broadcast);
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
    networks[kind].broadcast = false;
    checkPhoneConnection();
  }
  function saveWifi(kind, ssid, password) {
    if (ssid !== networkNames.home || password !== homePassword) throw Error('INVALID_PARAMETER');
    networks[kind].savedSsid = ssid;
    networks[kind].broadcast = false;
    if (kind === 'bar') barMessage = '';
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
      Object.assign(barSystem, barDefaults);
      Object.assign(barAudio, {volume:12, mute:'Off'}, barTuning);
      barNames.fill('');
      barPower = 1;
      barInput = 'Optical';
      barMessage = 'Factory settings restored';
    } else {
      terms.reset();
      pairedPhone = undefined;
      otherPhones = [];
      pendingPin = false;
      token = randomBytes(16).toString('hex');
      powerMode = 'Eco Mode';
      tvPower = 1;
      tuner = createTuner();
      source = tvInputs[0];
      setupScreen = 'language';
      demoAt = Date.now() + 60000;
      confirmUntil = 0;
      foreground = {NAME_SPACE:5, APP_ID:'1', MESSAGE:null};
      Object.assign(settings, privacyDefaults);
      Object.assign(tvAudio, {volume:6, mute:'Off', tv_speakers:'On'});
      Object.assign(picture, createPicture());
      timers.sleep_timer = timers.auto_power_off_timer = 'Off';
      Object.assign(sizes, {hdmi1:0, hdmi3:5});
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
      else { setTvPower(!tvPower); confirmUntil = 0; }
      if (bar) checkPhoneConnection();
      return;
    }
    if (!(bar ? barPower : tvPower)) return;
    if (bar) barMessage = '';
    if (key === 'volume-up' || key === 'volume-down') adjustVolume(bar, key === 'volume-up');
    else if (key === 'input') {
      if (bar) barInput = next(barInputs, barInput);
      else if (!tvOverlay()) selectSource(next(tvInputs, source));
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
  function reply(bar, path, method, body, auth, bluetooth) {
    const items = (...rows) => ({ ITEMS:controls.extend(bar,path,rows) });
    const value = VALUE => items({ VALUE });
    const audio = bar ? barAudio : tvAudio;
    if (path === '/state/device/deviceinfo') return value({
      SETTINGS_ROOT: bar ? 'audio_settings' : 'tv_settings',
      MODEL_NAME: bar ? 'Test Soundbar' : 'Test Display',
      ...(!bar && picture.resolution ? {SYSTEM_PICTURE_MODES:picturePresets} : {}),
      ...(!bar ? {SERIAL_NUMBER:'fixture-a'} : {})
    });
    if (bar && path === '/menu_native/dynamic/audio_settings/system/system_information/speaker_information/serial_number')
      return value('fixture-b');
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
    if (!bar && hub?.library && (path === '/lumo/player/library' || path.startsWith('/lumo/player/library?')))
      return auth === token ? hub.library(path,method,body) : {STATUS:{RESULT:'REQUIRES_PAIRING'}};
    if (!bar && auth !== token) throw Error('UNAUTHORIZED');
    if (path === '/lumo/player') {
      if (bar || !hub) throw Error('URI_NOT_FOUND');
      return hub.player(method,body);
    }
    const override = controls.request(bar,path,method,body,bluetooth);
    if (override) return override;
    if (!bar && method === 'PUT' && rejectedWrite && path.endsWith('/'+rejectedWrite)) {
      rejectedWrite = undefined;
      throw Error('INVALID_PARAMETER');
    }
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
    if (!bar && path === '/menu_native/dynamic/tv_settings/cast/tos_accepted') {
      if (method !== 'GET') throw Error('READ_ONLY');
      return value(String(terms.accepted));
    }
    if (!bar && path === '/menu_native/dynamic/tv_settings/cast/google_cast_id') {
      if (method !== 'GET') throw Error('READ_ONLY');
      return value('12345678-90ab-cdef-1234-567890abcdef');
    }
    if (path === '/key_command/') {
      for (const key of body.KEYLIST) {
        keys.push([bar ? 'bar' : 'tv', key.CODESET, key.CODE]);
        if (key.CODESET === 11 && [0,1].includes(key.CODE)) {
          if (bar && slowStandby && key.CODE === 0) enteringStandby = true;
          else if (bar) { barPower = key.CODE; checkPhoneConnection(); }
          else setTvPower(key.CODE);
        } else if (!bar && tvPower && !tvOverlay() && key.CODESET === 4 && key.CODE === 15) {
          showSmartCastHome();
        } else if (!bar && tvPower && source === 'SmartCast') {
          terms.key(key.CODESET,key.CODE);
        } else if (!bar && tvPower && !tvOverlay() && source === 'Antenna') {
          tuner.key(key.CODESET, key.CODE);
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
      CNAME:inputId(name, i),
      NAME:name, ENABLED:true, SELECTED:source === name
    })));
    if (path.endsWith('/devices/current_input')) {
      // Like current TVs, take only the fixed ID over the network.
      if (method === 'PUT') selectSource(tvInputs.find((name, i) => inputId(name, i) === body.VALUE));
      return items({CNAME:'current_input', VALUE:source, HASHVAL:47});
    }
    if (!bar && path.endsWith('/tv_settings/devices')) {
      return items({CNAME:'current_input', VALUE:source},
        ...Object.keys(sizes).map(name => ({CNAME:name, NAME:tvInputs[Number(name.slice(-1))-1], TYPE:'T_MENU_V1'})));
    }
    const size = path.match(/\/tv_settings\/devices\/(hdmi\d+)\/picture_size(\/horizontal_size)?$/);
    if (!bar && size && Object.hasOwn(sizes, size[1])) {
      if (method === 'PUT') {
        if (!size[2] || body.HASHVAL !== 86 || !Number.isInteger(body.VALUE) ||
            body.VALUE < -10 || body.VALUE > 10 || body.VALUE % 5) throw Error('INVALID_PARAMETER');
        sizes[size[1]] = body.VALUE;
      }
      return items({CNAME:'horizontal_size', TYPE:'T_VALUE_V1', VALUE:sizes[size[1]],
        MINIMUM:-10, MAXIMUM:10, INCREMENT:5, HASHVAL:86});
    }
    const port = path.match(/\/tv_settings\/devices\/(hdmi\d+)(\/hdmi_color)?$/);
    if (!bar && port && Object.hasOwn(hdmiColor,port[1])) {
      const name = port[1];
      if (method === 'PUT') {
        if (name === picture.lockedUhd || !port[2] || body.HASHVAL !== 83 || !['On','Off'].includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        hdmiColor[name] = body.VALUE;
      }
      const uhd = {CNAME:'hdmi_color', TYPE:'T_LIST_V1', ELEMENTS:['Off','On'], VALUE:hdmiColor[name], HASHVAL:83};
      if (name === picture.lockedUhd && path.startsWith('/menu_native/dynamic/'))
        Object.assign(uhd,{ENABLED:'FALSE', HIDDEN:'TRUE'});
      // Some TVs mark the folder inactive while keeping its individual size controls enabled.
      return port[2] ? items(uhd) : items(uhd, {CNAME:'picture_size', TYPE:'T_MENU_V1', ENABLED:name!=='hdmi3'});
    }
    if (path.endsWith('/tv_settings')) return items(
      ...['system','audio','timers','devices','network'].map(CNAME => ({CNAME, TYPE:'T_MENU_V1'})));
    if (!bar && path.endsWith('/tv_settings/timers/blank_screen')) {
      if (method === 'PUT') {
        if (body.REQUEST !== 'ACTION' || body.HASHVAL !== 97) throw Error('INVALID_PARAMETER');
        screenOffRequests++;
      }
      return items({CNAME:'blank_screen', TYPE:'T_ACTION_V1', ENABLED:'TRUE', HASHVAL:97, VALUE:0});
    }
    if (!bar && path.includes('/tv_settings/timers')) {
      const leaf = path.split('/').at(-1);
      const rows = Object.entries(timers).map(([CNAME,VALUE],i) => ({CNAME, VALUE, TYPE:'T_LIST_V1',
        NAME:i ? 'Auto Power Off' : 'Sleep Timer', HASHVAL:81+i, ELEMENTS:i ? ['Off','10 minutes'] : ['Off','30 minutes']}));
      if (leaf === 'timers' && method === 'GET') return items(...rows);
      const row = rows.find(r => r.CNAME === leaf);
      if (!row) throw Error('URI_NOT_FOUND');
      if (method === 'PUT') {
        if (body.HASHVAL !== row.HASHVAL || !row.ELEMENTS.includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        timers[leaf] = row.VALUE = body.VALUE;
      }
      return items(row);
    }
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
      mode, {CNAME:'system_information', NAME:'System information', TYPE:'T_MENU_V1'});
    if (!bar && path.endsWith('/system/system_information'))
      return items({CNAME:'tv_information', NAME:'TV information', TYPE:'T_MENU_V1'});
    if (path.endsWith('/system/mobile_devices')) return items({CNAME:'paired_devices', NAME:'Paired devices',
      TYPE:'T_LIST_PAIRED_DEVICES_V1', VALUE:[...otherPhones, ...(pairedPhone ? [pairedPhone] : [])]});
    // Stock SmartCast has no list. The optional Hub fixture reports no additional programs.
    if (!bar && path === '/app/list' && method === 'GET')
      return hub ? {COMPLETE:false,ITEMS:[]} : {STATUS:{RESULT:'URI_NOT_FOUND'}};
    if (path === '/app/current' && source === 'Lumo Hub')
      return {ITEM:{TYPE:'T_APP_V1', VALUE:{NAME_SPACE:3, APP_ID:'lumoplayer', MESSAGE:null}}};
    if (path === '/app/current') return {ITEM: {VALUE: foreground}};
    if (path === '/app/launch' && method === 'PUT') {
      launched.push(body.VALUE);
      if (!terms.accepted) { showSmartCastHome(); return {}; }
      if (ignoreLaunch) {
        ignoreLaunch = false;
        return {};
      }
      selectSource('SmartCast');
      foreground = body.VALUE;
      return {};
    }
    if (!bar && path.endsWith('/system/system_information/tv_information')) {
      return items(...signalInfo(picture, source).filter(i => i.VALUE !== null).map(i => ({...i, TYPE:'T_STRING_V1'})));
    }
    if (!bar && path.includes('/tv_settings/picture')) return items(...pictureItems(picture, path, method, body));
    if (path.includes('/system/reset_and_admin')) {
      const advertised = path.includes('/advertising') ? ['ad_replacement','limit_ad_tracking'] : ['smart_interactivity'];
      const leaf = path.split('/').at(-1);
      const names = advertised.filter(name => Object.hasOwn(settings,name) &&
        (!advertised.includes(leaf) || name === leaf));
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
    if (path.startsWith('/menu_native/dynamic/'+(bar ? 'audio_settings' : 'tv_settings')+'/cast/')) {
      const kind = bar ? 'bar' : 'tv';
      const name = path.split('/').at(-1);
      if (name === 'soft_ap_status') {
        if (method !== 'GET') throw Error('READ_ONLY');
        return value(networkStatus(kind).hotspot ? 'On' : 'Off');
      }
      if (!['start_soft_ap','stop_soft_ap'].includes(name)) throw Error('URI_NOT_FOUND');
      const enabled = networks[kind].wifi && Boolean(networkStatus(kind).active);
      const hash = bar ? 66 : 67;
      if (method === 'PUT') {
        if (!enabled || body.HASHVAL !== hash || body.REQUEST !== 'ACTION') throw Error('INVALID_PARAMETER');
        broadcastActions.push([kind,name]);
        if (!bar && name === 'stop_soft_ap' && ignoreTvStop) ignoreTvStop = false;
        else networks[kind].broadcast = name === 'start_soft_ap';
        checkPhoneConnection();
      }
      return items({CNAME:name, HASHVAL:hash, TYPE:'T_ACTION_V1', VALUE:1, ENABLED:enabled});
    }
    if (bar && path.endsWith('/input/current_input')) {
      if (method === 'PUT') {
        if (body.HASHVAL !== 61 || !barInputs.includes(body.VALUE)) throw Error('INVALID_PARAMETER');
        barInput = body.VALUE;
        barMessage = '';
      }
      return items({CNAME:'current_input', VALUE:barInput, HASHVAL:61});
    }
    if (bar && (path.endsWith('/input') || path.includes('/input/'))) {
      const input = i => ({
        CNAME:'input'+i, NAME:barInputs[i], TYPE:'T_DEVICE_V1', HASHVAL:70+i,
        VALUE:{NAME:barNames[i], METADATA:'port-'+i},
      });
      if (path.endsWith('/input') && method === 'GET') return items(...barInputs.map((_,i) => input(i)));
      const i = barInputs.findIndex((_,n) => path.endsWith('/input/input'+n));
      if (i < 0) throw Error('URI_NOT_FOUND');
      if (method === 'PUT') {
        if (body.REQUEST !== 'MODIFY' || body.HASHVAL !== 70+i || body.VALUE?.METADATA !== 'port-'+i ||
            typeof body.VALUE.NAME !== 'string' || [...body.VALUE.NAME].length > 24) throw Error('INVALID_PARAMETER');
        barNames[i] = body.VALUE.NAME;
      }
      return items(input(i));
    }
    if (bar && path.endsWith('/audio_settings')) return items(
      ...['audio','input','system','network'].map(CNAME => ({CNAME, NAME:CNAME, TYPE:'T_MENU_V1'})));
    if (path.endsWith('/'+(bar ? 'audio_settings' : 'tv_settings')+'/network')) return items(
      {CNAME:'connection_type', TYPE:'T_STRING_V1', VALUE:networkStatus(bar ? 'bar' : 'tv').active},
      {CNAME:'ip_address', TYPE:'T_IP_ADDRESS_V1', VALUE:bar ? '192.0.2.2' : '192.0.2.1'});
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
      const range = name => ['bass','treble','subwoofer'].includes(name);
      const choices = name => name === 'eq' ? ['Movie','Music'] : ['Off','On'];
      if (method === 'PUT') {
        const name = path.split('/').at(-1);
        audioWrites.push([bar ? 'bar' : 'tv', name, body.VALUE]);
        const allowed = name === 'mute' || (bar ? Object.hasOwn(barTuning,name) : name === 'tv_speakers');
        const valid = range(name) ? Number.isInteger(body.VALUE) && Math.abs(body.VALUE) <= 5 :
          choices(name).includes(body.VALUE);
        if (!allowed || body.HASHVAL !== 42 || !valid || body.REQUEST !== 'MODIFY') throw Error('INVALID_PARAMETER');
        audio[name] = body.VALUE;
      }
      return items(...Object.entries(audio).filter(([name]) => path.endsWith('/audio') || path.endsWith('/'+name))
        .map(([CNAME,VALUE]) => ({CNAME, VALUE, HASHVAL:42, ...(CNAME === 'volume'
          ? {TYPE:'T_VALUE_V1', MINIMUM:bar ? -12 : 0, MAXIMUM:bar ? 12 : 100, INCREMENT:1}
          : range(CNAME) ? {TYPE:'T_VALUE_ABS_V1', MINIMUM:-5, MAXIMUM:5, INCREMENT:1}
          : {TYPE:'T_LIST_V1', ELEMENTS:choices(CNAME)})})));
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
        // A monitor read proves that the remote found the new LAN address, beyond its initial probe.
        if (req.url !== '/state/device/deviceinfo' && !req.url.includes('serial_number'))
          lastHost[bar ? 'bar' : 'tv'] = req.headers.host.split(':')[0];
        let result;
        try {
          const chunks = [];
          for await (const chunk of req) chunks.push(chunk);
          const data = JSON.parse(Buffer.concat(chunks).toString() || '{}');
          const bluetooth = req.headers['x-virtual-le'] === '1';
          result = { STATUS: { RESULT:'SUCCESS' }, ...reply(bar,req.url,req.method,data,req.headers.auth,bluetooth) };
        } catch { result = { STATUS: { RESULT:'INVALID_PARAMETER' } }; }
        // A lost PLAY reply must leave the operation available to poll on a new connection.
        if (result.dropReply) {
          req.socket.destroy();
          return;
        }
        if (result.STATUS.RESULT === 'REQUIRES_PAIRING') res.statusCode = 403;
        const hold = delays.get((bar ? 'bar' : 'tv') + req.url);
        if (hold && !hold.waiting) {
          hold.waiting = true;
          await hold.gate;
        }
        res.setHeader('Content-Type','application/json');
        res.end(JSON.stringify(result));
      });
      await new Promise((resolve,reject) => server.once('error',reject).listen(bar ? ports.bar : ports.tv,'127.0.0.1',resolve));
      servers.push(server);
      boundPorts[bar ? 'bar' : 'tv'] = server.address().port;
    }
    players = await startPlayers(servers, webTls);
  } catch (e) { for (const server of servers) server.close(); throw e; }
  return { ports:boundPorts, lastHost, keys, pairing, settings, picture, hdmiColor, sizes, launched, tvAudio, barAudio, barNames,
    audioWrites, controls, timers, selectSource, get screenOffRequests() { return screenOffRequests; }, ...players,
    panel() {
      return {tvPower, barPower, source, powerMode, paired:Boolean(pairedPhone),
        termsAccepted:terms.accepted, termsScreen:source === 'SmartCast' ? terms.screen : '',
        channel:source === 'Antenna' ? tuner.display : '',
        pinVisible:Boolean(pendingPin && tvPower && !tvOverlay()), overlay:tvOverlay(),
        tvVolume:tvAudio.volume, speakers:tvAudio.tv_speakers, barVolume:barAudio.volume, barMute:barAudio.mute,
        barInput, barMessage, barSystem:{...barSystem}, phoneNetwork, networkNames, homePassword,
        links:Object.fromEntries(Object.keys(networks).map(kind =>
          [kind, {...networkStatus(kind), reachable:reachable(kind)}]))};
    },
    setLink, press, factoryReset, forgetWifi,
    // Reuse the paired display to check switching from Lumo Player to a different TV.
    async withLumoHub(player, check) {
      if (hub) throw Error('This TV already has a player');
      const previous = source;
      hub = player;
      tvInputs.push('Lumo Hub');
      try {
        selectSource('Lumo Hub');
        await check();
      } finally {
        selectSource(previous);
        tvInputs.pop();
        hub = undefined;
      }
    },
    broadcastActions,
    restartTvBroadcast() { networks.tv.broadcast = true; },
    ignoreNextTvStop() { ignoreTvStop = true; },
    saveTestWifi(kind) { saveWifi(kind, networkNames.home, homePassword); },
    setPhoneNetwork(kind) {
      if (kind !== 'home' && kind !== 'none' && !networkStatus(kind).hotspot) return false;
      phoneNetwork = kind;
      return true;
    },
    holdReply,
    ignoreNextLaunch() { ignoreLaunch = true; },
    rejectNextTvWrite(name) { rejectedWrite = name; },
    setTvPower,
    delayBarStandby(delay) {
      slowStandby = delay;
      if (!delay && enteringStandby) {
        enteringStandby = false;
        barPower = 0;
        checkPhoneConnection();
      }
    },
    showSmartCastHome, requireTerms:() => terms.reset(),
    close() {
      for (const hold of delays.values()) hold.release();
      for (const server of servers) { server.close(); server.closeAllConnections(); }
    } };
}
