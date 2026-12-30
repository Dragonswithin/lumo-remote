// Run on a disposable, already booted API 29, 33, 34, 36 or 37 AVD in a loopback-only namespace.
// Wait for $TMPDIR/bluetooth-screens-ready before capturing. SIGTERM closes the fixtures.
// LUMO_WIFI_ONLY=1 omits the radio peer. API 29 and 33 use Wi-Fi only. API 34 and 36
// use Wi-Fi by default and support the virtual peer with LUMO_LIBRARY_BT=1.
// LUMO_PERMISSION_TEST=1 leaves Bluetooth opt-in and permission to the tester. Combine
// with LUMO_LIBRARY_BT=1 for a virtual peer, initially on HDMI with Wi-Fi enabled.
// LUMO_BLUETOOTH_BAR=1 keeps the paired Wi-Fi soundbar as the saved volume route.
// Set $TMPDIR/bluetooth-volume-target to TV, SOUNDBAR, UNREPORTED or NONE. Remove for missing.
// LUMO_POINTER=1 enables the simulated touchpad. Use pointer-old to omit the endpoint.
// LUMO_POINTER_SWITCH=1 runs the API 37 HDMI/Hub touchpad check over virtual Wi-Fi
// with TalkBack, or over virtual Bluetooth when combined with LUMO_LIBRARY_BT=1.
// LUMO_DESKTOP=1 LUMO_POINTER=1 checks the desktop on API 37 over Wi-Fi. Wait for
// $TMPDIR/desktop-ready after the layout and recovery pictures. Touch desktop-off to
// switch away or desktop-old to omit the endpoint. The paired fixture stays up.
// LUMO_WEBSITE=1 seeds a TV page and a phone link. Create stock-software in scratch,
// then reopen the remote to check original firmware with the same saved shortcuts.
// LUMO_CATALOG=1 adds stock pins next to installed programs on a Wi-Fi-only pairing.
// LUMO_LIBRARY=1 simulates a paired Wi-Fi TV. After ready, tap Player or touch
// $TMPDIR/library-open. The other library-* switches are documented in playerLibrary.mjs.
// LUMO_LIBRARY_BT=1 starts Player on the same TV with virtual Bluetooth enabled. Touch
// $TMPDIR/library-allow for consent. After ready, disable virtual Wi-Fi and open Library.
// LUMO_LIBRARY_JOINT=1 opens Player with 1,000 artists. ASK needs remote keys.
// Observe $TMPDIR/library-state.json. Touch library-revoke to withdraw access.
// Wi-Fi only: library-cut-list and library-cut-play also hold the link down after
// the selected reply drops. Remove the file to reconnect before the 30 s poll limit.
// After Home, tap Player or pulse library-open to return. See playerLibrary.mjs.
// bluetooth-old omits the Bluetooth endpoint. bluetooth-off reports the TV switch turned off.
import assert from 'node:assert/strict';
import {execFile, spawn} from 'node:child_process';
import {existsSync, readFileSync} from 'node:fs';
import {link, mkdtemp, readFile, realpath, rename, rm, writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';
import {promisify} from 'node:util';
import {startDevices} from './devices.mjs';
import {desktopKeys,checkDesktop} from './desktopKeys.mjs';
import {startPaired} from './pairedStart.mjs';
import {playerLibrary} from './playerLibrary.mjs';
import {dismissFullScreenTip} from './resilience.mjs';

const exec = promisify(execFile);
const pkg = 'app.lumoremote';
const pairedBar = process.env.LUMO_BLUETOOTH_BAR === '1';
const pointerSwitch = process.env.LUMO_POINTER_SWITCH === '1';
const pointer = pointerSwitch || process.env.LUMO_POINTER === '1' ? pointerFixture() : null;
const desktop = process.env.LUMO_DESKTOP === '1' ? desktopKeys() : null;
const websites = process.env.LUMO_WEBSITE === '1';
const catalog = process.env.LUMO_CATALOG === '1';
const libraryBluetooth = process.env.LUMO_LIBRARY_BT === '1';
const joint = process.env.LUMO_LIBRARY_JOINT === '1';
const library = process.env.LUMO_LIBRARY === '1' || libraryBluetooth || joint;
const permissionTest = process.env.LUMO_PERMISSION_TEST === '1';
const offer = {ENABLED:true,ADDRESS:'C1:02:03:04:05:06',ADDRESS_TYPE:'random',PSM:128,VERSION:1};
const serial = 'emulator-5584';
const owner = process.ppid;
const xml = '/data/local/tmp/lumo-bluetooth-screens-'+process.pid+'.xml';
const controller = new AbortController();
const {signal} = controller;
for (const event of ['SIGTERM','SIGINT','SIGHUP']) process.once(event, () => controller.abort());
const runAdb = async (timeout,...args) => (await exec(join(process.env.ANDROID_HOME,'platform-tools/adb'),
  ['-s',serial,...args], {timeout,signal})).stdout.trim();
const adb = (...args) => runAdb(20000,...args);
const shell = (...args) => adb('shell',...args);
const labelMatches = (node,label) => node.text === label || node['content-desc'] === label;

async function captureDesktop(name,width,height) {
  const {stdout} = await exec(join(process.env.ANDROID_HOME,'platform-tools/adb'),
    ['-s',serial,'exec-out','screencap','-p'], {encoding:'buffer',maxBuffer:12*1024*1024,timeout:20000,signal});
  assert(stdout.readUInt32BE(0) === 0x89504e47);
  if (stdout.readUInt32BE(16) !== width || stdout.readUInt32BE(20) !== height) {
    console.error('Display changed during capture',stdout.readUInt32BE(16),stdout.readUInt32BE(20));
    throw Error('Wrong screen size');
  }
  await writeFile(join(process.env.TMPDIR,'desktop-'+name+'.png'),stdout,{mode:0o600});
}

async function until(label, check, timeout = 30000) {
  const end = Date.now()+timeout;
  do {
    signal.throwIfAborted();
    const value = await check();
    if (value) return value;
    await delay(300);
  } while (Date.now() < end);
  console.error('Timeout waiting for',label);
  throw Error('Timeout waiting for '+label);
}

async function ui() {
  await shell('rm','-f',xml);
  await shell('uiautomator','dump',xml).catch(() => {});
  const hierarchy = await shell('cat',xml).catch(() => '');
  if (!hierarchy.endsWith('</hierarchy>')) return [];
  const nodes = [...hierarchy.matchAll(/<node\b[^>]+>/g)].map(([tag]) =>
    Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([,key,value]) => [key,value])));
  if (await dismissFullScreenTip(nodes, async node => {
    const [x,y,right,bottom] = node.bounds.match(/\d+/g).map(Number);
    await shell('input','tap',String((x+right)>>1),String((y+bottom)>>1));
  })) return [];
  return nodes;
}

function volumeTarget(file) {
  try {
    return readFileSync(file,'utf8').trim() || 'MISSING';
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    return 'MISSING';
  }
}

function volumeReply(file) {
  const value = volumeTarget(file);
  // Returning STATUS explicitly preserves URI_NOT_FOUND through the fixture's generic error handler.
  if (value === 'MISSING') return {STATUS:{RESULT:'URI_NOT_FOUND'}};
  const target = value === 'UNREPORTED' ? 'SOUNDBAR' : value;
  assert(['TV','SOUNDBAR','NONE'].includes(target));
  return {ITEM:{VERSION:1,TARGET:target}};
}

function pointerFixture() {
  const counts = {gets:0, packets:0, duplicate:0, invalid:0, starts:0, missingX:0,
    M:0, W:0, D1:0, U1:0, D2:0, U2:0, X:0, empty:0, expired:0, maxHeldGapMs:0};
  const exact = (object,...keys) => object && typeof object === 'object' && !Array.isArray(object) &&
    Object.keys(object).length === keys.length && keys.every(key => Object.hasOwn(object,key));
  function validEvent(event) {
    switch (event?.T) {
      case 'M': case 'W':
        return exact(event,'T','DX','DY') && Number.isSafeInteger(event.DX) && Number.isSafeInteger(event.DY);
      case 'D': case 'U':
        return exact(event,'T','B') && [1,2].includes(event.B);
      case 'X': return exact(event,'T');
      default: return false;
    }
  }
  // A single synthetic phone owns the display. Retain only the active visit for deduplication.
  let visit, sequence = 0, held = 0, lastX = false, previous = 0, timer;
  const snapshot = () => ({...counts, held:Number(Boolean(held)), lastX:Number(lastX)});
  function report() {
    console.log('Pointer',Object.entries(snapshot())
      .map(([name,value]) => name+'='+value).join(' '));
  }
  function invalid() {
    counts.invalid++;
    process.exitCode = 1;
    return {STATUS:{RESULT:'INVALID_PARAMETER'}};
  }
  function request(method,body,available) {
    if (method === 'GET') {
      counts.gets++;
      return {ITEM:{VERSION:1,AVAILABLE:available}};
    }
    if (method !== 'PUT' || !exact(body,'VERSION','VISIT','SEQ','EVENTS') || body.VERSION !== 1 ||
        !Number.isInteger(body.VISIT) || body.VISIT < 0 || body.VISIT > 0xffffffff ||
        !Number.isSafeInteger(body.SEQ) || body.SEQ < 1 || !Array.isArray(body.EVENTS) ||
        body.EVENTS.length > 32 || !body.EVENTS.every(validEvent)) return invalid();
    if (visit !== body.VISIT) {
      if (body.SEQ !== 1) return invalid();
      if (sequence && !lastX) counts.missingX++;
      visit = body.VISIT;
      sequence = held = 0;
      lastX = false;
      counts.starts++;
    }
    if (body.SEQ <= sequence) {
      counts.duplicate++;
      return {};
    }
    if (body.SEQ !== sequence+1) return invalid();
    sequence = body.SEQ;
    counts.packets++;
    clearTimeout(timer);
    const now = performance.now();
    if (held) counts.maxHeldGapMs = Math.max(counts.maxHeldGapMs,Math.round(now-previous));
    previous = now;
    if (!body.EVENTS.length) counts.empty++;
    for (const {T,B} of body.EVENTS) {
      counts[T+(B ?? '')]++;
      if (T === 'D') held |= B;
      if (T === 'U') held &= ~B;
      lastX = T === 'X';
      if (lastX) held = 0;
    }
    if (held) timer = setTimeout(() => { held = 0; counts.expired++; },1000).unref();
    if (lastX && body.EVENTS.length) report();
    return {};
  }
  return {request,report,counts,snapshot};
}

// The virtual peer adds a final marker only on the private loopback hop. Strip it before
// dispatch so both radios share one paired TV, one set of lists and one outstanding request.
function checkLibraryRadio(libraryRequest,counts) {
  const marker = /[?&]virtual-le$/;
  Object.assign(counts,{gets:0, polls:0, lists:0, searches:0, pages:0, maxLimit:0, art:0, wide:0});
  const report = () => console.log('Virtual LE library',
    Object.entries(counts).map(([key,value]) => key+'='+value).join(' '));
  function reject(reason) {
    counts[reason]++;
    report();
    process.exitCode = 1;
    return {STATUS:{RESULT:'INVALID_PARAMETER'}};
  }
  let wifiOnlyJob;
  return (path,method,body) => {
    const radio = marker.test(path);
    if (radio) path = path.replace(marker,'');
    const page = body.OP === 'LIST' || body.OP === 'SEARCH';
    const restricted = body.OP === 'ART' ? 'art' : page && body.LIMIT > 8 ? 'wide' : null;
    if (radio) {
      if (restricted) return reject(restricted);
      if (method === 'GET' && path.includes('?')) {
        const params = new URLSearchParams(path.slice(path.indexOf('?')+1));
        if (wifiOnlyJob && params.get('VISIT') === wifiOnlyJob.visit && Number(params.get('SEQ')) === wifiOnlyJob.seq)
          return reject(wifiOnlyJob.reason);
        counts.polls++;
      } else if (method === 'GET') counts.gets++;
      else if (page && Number.isInteger(body.LIMIT)) {
        counts[body.OP === 'LIST' ? 'lists' : 'searches']++;
        counts.maxLimit = Math.max(counts.maxLimit,body.LIMIT);
      }
    }
    const answer = libraryRequest(path,method,body);
    if (!radio && method === 'PUT' && restricted && (answer.ITEM || answer.dropReply))
      wifiOnlyJob = {visit:body.VISIT, seq:body.SEQ, reason:restricted};
    if (radio) {
      if (answer.ITEM?.STATE === 'ART') return reject('art');
      if (answer.ITEM?.STATE === 'PAGE') {
        if (answer.ITEM.ROWS.length > 8) return reject('wide');
        counts.pages++;
      }
      report();
    }
    return answer;
  };
}

async function prepare(temp, devices, identity, volumeFile, hub, api, wifiOnly) {
  // The same simulated TV answers both the virtual LAN and the pinned LE stream.
  const {request,extend} = devices.controls;
  const flag = name => existsSync(join(process.env.TMPDIR,name));
  const stock = () => wifiOnly && flag('stock-software');
  const row = (id,NAME,ENABLED = true,LOCKED = false) => ({TYPE:'T_APP_V1',NAME,ENABLED,LOCKED,
    VALUE:{NAME_SPACE:id.startsWith('web.') ? 4 : 3,APP_ID:id,MESSAGE:null}});
  const programs = () => [
    row('lumoplayer','Lumo Player'), row('web.photos','Photos',true,flag('lock-photos')),
    row('app.notes','Notes'), row('web.locked','Locked demo',true,true), row('app.off','Disabled demo',false),
  ];
  let current, heldReport;
  const back = {wifi:0, bluetooth:0};
  const report = () => console.log('Virtual TV', 'api='+api,
    'paired='+Number(devices.panel().paired), 'wifiBack='+back.wifi, 'bluetoothBack='+back.bluetooth);
  if (library) {
    let forced = false, outage;
    hub.openPlayer = () => {
      current = programs()[0].VALUE;
      devices.selectSource('Lumo Hub');
    };
    hub.sync = () => {
      if (outage && !flag(outage)) {
        devices.setPhoneNetwork('home');
        outage = undefined;
      }
      const requested = (!joint && libraryBluetooth && !permissionTest) || flag('library-open');
      if (requested === forced) return;
      forced = requested;
      if (forced) hub.openPlayer();
      else if (!joint) {
        current = undefined;
        devices.selectSource('HDMI-1');
      }
    };
    const opened = () => !stock() && devices.panel().tvPower && devices.panel().source === 'Lumo Hub' &&
      current?.APP_ID === 'lumoplayer';
    Object.assign(hub,playerLibrary(name => {
      if (name === 'joint') return joint;
      if (joint && name.startsWith('lost-')) {
        // The virtual LE bridge needs a live internal HTTPS stream. Fault the LAN only.
        return wifiOnly && (flag('library-'+name) || flag('library-cut-'+name.slice(5)));
      }
      return flag('library-'+name);
    },opened));
    if (joint && wifiOnly) {
      const request = hub.library;
      hub.library = (path,method,body) => {
        const answer = request(path,method,body);
        if (answer.dropReply) {
          const marker = body.OP === 'PLAY' ? 'library-cut-play' : 'library-cut-list';
          if (flag(marker)) {
            outage = marker;
            devices.setPhoneNetwork('none');
          }
        }
        return answer;
      };
    }
    if (libraryBluetooth && !wifiOnly) {
      hub.radio = {};
      hub.library = checkLibraryRadio(hub.library,hub.radio);
    }
  } else {
    hub.library = () => ({STATUS:{RESULT:'URI_NOT_FOUND'}});
  }
  hub.back = back;
  devices.controls.request = function(bar,path,method,body,viaBluetooth) {
    if (!bar && path === '/lumo/keyboard') {
      if (!desktop || flag('desktop-old')) return {STATUS:{RESULT:'URI_NOT_FOUND'}};
      return desktop.request(method,body,!flag('desktop-off'));
    }
    if (!bar && path === '/key_command/' && method === 'PUT') {
      if (joint) hub.keypress(body.KEYLIST,viaBluetooth);
      const presses = body.KEYLIST.filter(key => key.CODESET === 4 && key.CODE === 0 && key.ACTION === 'KEYPRESS');
      if (presses.length) {
        back[viaBluetooth ? 'bluetooth' : 'wifi'] += presses.length;
        report();
      }
    }
    if (!bar && path === '/app/list' && method === 'GET') {
      if (catalog) {
        console.log('Program report requested');
        if (flag('hold-report') && !heldReport) heldReport = devices.holdReply('tv',path);
      }
      if (stock() || flag('missing-report')) return {STATUS:{RESULT:'URI_NOT_FOUND'}};
      return {COMPLETE:!flag('partial-report'),ITEMS:programs()};
    }
    if (!bar && path === '/app/current' && devices.panel().source === 'Lumo Hub' && current)
      return {ITEM:{TYPE:'T_APP_V1',VALUE:current}};
    if (!bar && path === '/app/launch' && method === 'PUT') {
      if (stock()) console.log('Stock launch');
      else {
        const chosen = programs().find(app =>
          app.VALUE.APP_ID === body.VALUE?.APP_ID && app.VALUE.NAME_SPACE === body.VALUE.NAME_SPACE);
        if (catalog && chosen?.LOCKED && chosen.VALUE.APP_ID === 'web.photos' && body.VALUE.MESSAGE === null) {
          console.log('Rejected locked program');
          return {STATUS:{RESULT:'BLOCKED'}};
        }
        if (!chosen?.ENABLED || chosen.LOCKED || body.VALUE.MESSAGE !== null) {
          console.log('Unexpected Lumo TV launch');
          process.exitCode = 1;
          return {STATUS:{RESULT:'INVALID_PARAMETER'}};
        }
        console.log('Installed program launch');
        if (heldReport?.waiting) {
          console.log('Program launched before report');
          heldReport.release();
        }
        current = chosen.VALUE;
        devices.selectSource('Lumo Hub');
        return {};
      }
    }
    if (!bar && path === '/lumo/bluetooth' && method === 'GET') {
      if (flag('bluetooth-old')) return {STATUS:{RESULT:'URI_NOT_FOUND'}};
      return {ITEM:flag('bluetooth-off') ? {ENABLED:false} : offer};
    }
    if (!bar && path === '/lumo/volume' && method === 'GET')
      return joint ? {ITEM:{VERSION:1,TARGET:'TV'}} : volumeReply(volumeFile);
    if (!bar && path === '/lumo/pointer') {
      if (!pointer || flag('pointer-old')) return {STATUS:{RESULT:'URI_NOT_FOUND'}};
      if (joint && hub.observe().access !== 'CLOSED') {
        if (method === 'PUT') return {STATUS:{RESULT:'BLOCKED'}};
        return pointer.request(method,body,false);
      }
      return pointer.request(method,body,!pointerSwitch || devices.panel().source === 'Lumo Hub');
    }
    return request.call(this,bar,path,method,body);
  };
  devices.controls.extend = function(bar,path,items) {
    const rows = extend.call(this,bar,path,items);
    if (!bar && path.endsWith('/current_inputs') && stock())
      rows[0].VALUE = rows[0].VALUE.filter(input => input.CNAME !== 'lumohub');
    if (!bar && path === '/menu_native/dynamic/tv_settings/audio') {
      const target = volumeTarget(volumeFile);
      if (target !== 'SOUNDBAR' && target !== 'UNREPORTED') return rows;
      const unknown = target === 'UNREPORTED';
      for (const row of rows) {
        if (row.CNAME === 'volume') row.VALUE = unknown ? 18 : 35;
        if (row.CNAME === 'mute') row.VALUE = 'On';
        if (unknown && ['volume','mute'].includes(row.CNAME)) row.ENABLED = 'FALSE';
      }
    }
    if (!bar && path.endsWith('/system/system_information/tv_information') && !stock())
      rows.push({CNAME:'software',TYPE:'T_STRING_V1',VALUE:'Lumo TV'});
    return rows;
  };
  devices.saveTestWifi('tv');
  if (pairedBar) devices.saveTestWifi('bar');
  devices.selectSource('HDMI-1');
  devices.picture.resolution = '1080p';
  devices.tvAudio.volume = 18;
  if (joint) devices.tvAudio.tv_speakers = 'On';
  const shortcuts = [
    {app:'lumo:lumoplayer',label:'Player'}, {app:'lumo:web.photos',label:'Photos'},
    {app:'local:cast-app',label:'Cast an app'},
  ];
  if (catalog) shortcuts.unshift({app:'44',label:'YouTube'}, {app:'33',label:'Prime Video'});
  const customApps = websites ? ['tv','phone'].map(opens => ({
    id:'demo-'+opens, name:opens === 'tv' ? 'TV page' : 'Phone link', opens, url:'https://example.invalid/',
  })) : undefined;
  if (websites) shortcuts.splice(0,2,...customApps.map(row => ({app:row.id,label:row.name})));
  // Customize the generated pairing before its first and only transfer to the disposable app.
  const push = async (command,file,target) => {
    assert.equal(command,'push');
    assert.equal(file,join(temp,'remote.json'));
    const state = JSON.parse(await readFile(file,'utf8'));
    const tv = state.devices.find(row => row.id === state.selected);
    Object.assign(tv,{model:'Living Room TV', tv_apps_enabled:true, bluetooth_control:offer});
    if (wifiOnly || permissionTest) delete tv.bluetooth_control;
    if (pairedBar) {
      const bar = state.devices.find(row => row.kind === 'soundbar');
      Object.assign(tv,{volume_output:'SOUNDBAR', volume_bar:bar.id});
    } else {
      tv.volume_output = 'TV';
      delete tv.volume_bar;
      state.devices = [tv];
    }
    Object.assign(state,{show_all_devices:false, auto_dim:false});
    await writeFile(file,JSON.stringify(state));
    await adb(command,file,target);
    if (permissionTest && !wifiOnly) {
      // The LE simulator needs its own address. Only the private host copy gets it,
      // after adb has finished copying the unmodified opt-in state to the emulator.
      tv.bluetooth_control = offer;
      await writeFile(file,JSON.stringify(state));
    }
  };
  await shell('am','force-stop',pkg);
  if (!wifiOnly && libraryBluetooth && !permissionTest)
    await shell('pm','grant',pkg,'android.permission.BLUETOOTH_CONNECT');
  await shell('su',identity,'mkdir','-p','/data/data/'+pkg+'/files');
  await shell('input','keyevent','KEYCODE_WAKEUP');
  await shell('wm','dismiss-keyguard');
  try {
    await startPaired({adb:push,shell,api,pkg,devices,identity,temp,ui,until,labelMatches},
      {shortcuts,customApps,channels:false,fullScreen:api >= 30});
    await until('HDMI signal',async () => {
      const nodes = await ui();
      return nodes.some(node => labelMatches(node,'HDMI-1')) && nodes.some(node => node.text?.startsWith('1080p'));
    });
    if (joint) hub.openPlayer();
    else if (libraryBluetooth && !permissionTest && !pointerSwitch) hub.sync();
    assert(devices.panel().paired);
    report();
  } finally {
    await shell('rm','-f',xml,'/data/local/tmp/lumo-test-remote.json').catch(() => {});
  }
}

// Only anonymous fixture counters and fixed states. An atomic replacement avoids
// partial reads when the driver synchronizes an early OK with the simulated question.
function libraryState(scratch,hub,devices) {
  const path = join(scratch,'library-state.json'), pending = path+'.'+process.pid;
  let previous;
  return {
    async publish() {
      const {tvPower,tvVolume,phoneNetwork} = devices.panel();
      const data = JSON.stringify({...hub.observe(),power:!!tvPower,volume:tvVolume,muted:devices.tvAudio.mute === 'On',
        offline:phoneNetwork === 'none',radio:hub.radio ?? null})+'\n';
      if (data === previous) return;
      await writeFile(pending,data,{flag:'wx',mode:0o600});
      if (previous) await rename(pending,path);
      else {
        await link(pending,path);
        await rm(pending);
      }
      previous = data;
    },
    async close() {
      if (previous) await rm(path,{force:true});
      await rm(pending,{force:true});
    },
  };
}

async function main() {
  const scratch = await realpath(process.env.TMPDIR);
  assert(scratch.startsWith('/var/tmp/'));
  const net = await readFile('/proc/self/net/dev','utf8');
  assert.deepEqual([...net.matchAll(/^\s*([^\s:]+):/gm)].map(match => match[1]),['lo']);
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  assert.match(await shell('getprop','ro.hardware'),/^(ranchu|goldfish)$/);
  const api = Number(await shell('getprop','ro.build.version.sdk'));
  assert([29,33,34,36,37].includes(api));
  const wifiOnly = !!desktop || api < 34 || process.env.LUMO_WIFI_ONLY === '1' || websites || catalog ||
    (!libraryBluetooth && (api !== 37 || library || permissionTest || pointerSwitch));
  if (pointerSwitch) assert(api === 37 && !permissionTest && !pairedBar && wifiOnly !== libraryBluetooth);
  if (desktop) assert(api === 37 && pointer && !pointerSwitch && !libraryBluetooth && !pairedBar);
  assert.match(await shell('pm','path',pkg+'.test'),/^package:/);
  const identity = await shell('run-as',pkg,'id','-u');
  assert.match(identity,/^[1-9]\d{4,}$/);
  const ready = join(scratch,'bluetooth-screens-ready');
  const desktopReady = join(scratch,'desktop-ready');
  const temp = await mkdtemp(join(scratch,'bluetooth-screens-'));
  const hub = {player:() => ({ITEM:{state:'idle'}})};
  let devices, peer, stopped, state, published = false, checked = false;
  try {
    try {
      const key = join(temp,'key'), cert = join(temp,'cert');
      await exec('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=Sample TV',
        '-addext','subjectAltName=IP:127.0.0.1','-keyout',key,'-out',cert],{timeout:15000,signal});
      const tls = {key:await readFile(key),cert:await readFile(cert)};
      devices = await startDevices(tls,{tv:17345,bar:pairedBar ? 9000 : 0},tls,hub);
      await prepare(temp,devices,identity,join(scratch,'bluetooth-volume-target'),hub,api,wifiOnly);
      if (!wifiOnly) {
        const script = fileURLToPath(new URL('./bluetooth_display.py',import.meta.url));
        peer = spawn('python3',['-I','-B','-u',script,temp],{stdio:'inherit'});
        stopped = new Promise(resolve => {
          peer.once('error',resolve);
          peer.once('close',resolve);
        });
        await until('virtual Bluetooth display',async () => {
          assert(peer.pid && peer.exitCode === null && !peer.signalCode);
          return readFile(join(temp,'display-ready'),'utf8').catch(() => '');
        },10000);
      }
    } finally {
      await rm(temp,{recursive:true,force:true});
    }
    if (joint) {
      state = libraryState(scratch,hub,devices);
      await state.publish();
    }
    await writeFile(ready,'ready\n',{flag:'wx'});
    published = true;
    console.log('Ready for virtual remote screenshots.');
    if (desktop) {
      try {
        await checkDesktop({desktop,pointer,devices,shell,ui,until,pkg,capture:captureDesktop});
      } finally {
        await shell('rm','-f',xml).catch(() => {});
      }
      await writeFile(desktopReady,'ready\n',{flag:'wx'});
      checked = true;
    }
    if (pointerSwitch) {
      const {checkPointerSwitch} = await import('./pointerSwitch.mjs');
      await checkPointerSwitch({devices,pointer,shell,pkg,until,back:hub.back,radio:!wifiOnly},() =>
        runAdb(90000,'shell','am','instrument','-w','-r','-e','link','switch',pkg+'.test/'+pkg+'.testing.PointerCheck'));
      return;
    }
    if (process.env.LUMO_HANDOVER === '1') {
      assert(api === 37 && pointer && !wifiOnly && !permissionTest && libraryBluetooth);
      const {handover} = await import('./handover.mjs');
      const check = handover({devices,shell,pointer});
      await check(() => runAdb(175000,'shell','am','instrument','-w','-r','-e','link','handover',
        pkg+'.test/'+pkg+'.testing.PointerCheck'));
      return;
    }
    if (process.env.LUMO_VERSION_CHECK === '1') {
      assert(pointer && library && (api < 34 || (permissionTest && !wifiOnly)));
      const {checkVersion} = await import('./remoteVersions.mjs');
      await checkVersion({api,shell,ui,until,pkg,scratch,back:hub.back,pointer:pointer.counts,sync:hub.sync});
      return;
    }
    while (!signal.aborted && process.ppid === owner) {
      if (peer) assert(peer.exitCode === null && !peer.signalCode);
      hub.sync?.();
      if (state) await state.publish();
      await delay(state ? 50 : 300);
    }
  } finally {
    if (peer?.pid && peer.exitCode === null && !peer.signalCode) peer.kill('SIGTERM');
    await stopped;
    devices?.close();
    pointer?.report();
    hub.report?.();
    await state?.close();
    if (checked) await rm(desktopReady,{force:true});
    if (published) await rm(ready,{force:true});
  }
}

try {
  await main();
} catch (error) {
  if (!signal.aborted) {
    console.error('Screenshot fixture failed',error.name);
    process.exitCode = 1;
  }
}
