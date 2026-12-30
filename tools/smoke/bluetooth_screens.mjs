// Run on a disposable, already booted API 37 AVD in a loopback-only namespace.
// Wait for $TMPDIR/bluetooth-screens-ready before capturing. SIGTERM closes the fixtures.
// LUMO_BLUETOOTH_BAR=1 keeps the paired Wi-Fi soundbar as the saved volume route.
// Set $TMPDIR/bluetooth-volume-target to TV, SOUNDBAR, UNREPORTED or NONE. Remove for missing.
import assert from 'node:assert/strict';
import {execFile, spawn} from 'node:child_process';
import {readFileSync} from 'node:fs';
import {mkdtemp, readFile, realpath, rm, writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';
import {promisify} from 'node:util';
import {startDevices} from './devices.mjs';
import {startPaired} from './pairedStart.mjs';
import {dismissFullScreenTip} from './resilience.mjs';

const exec = promisify(execFile);
const pkg = 'app.lumoremote';
const pairedBar = process.env.LUMO_BLUETOOTH_BAR === '1';
const bluetooth = {ENABLED:true,ADDRESS:'C1:02:03:04:05:06',ADDRESS_TYPE:'random',PSM:128,VERSION:1};
const serial = 'emulator-5584';
const owner = process.ppid;
const xml = '/data/local/tmp/lumo-bluetooth-screens-'+process.pid+'.xml';
const controller = new AbortController();
const {signal} = controller;
for (const event of ['SIGTERM','SIGINT','SIGHUP']) process.once(event, () => controller.abort());
const adb = async (...args) => (await exec(join(process.env.ANDROID_HOME,'platform-tools/adb'),
  ['-s',serial,...args], {timeout:20000,signal})).stdout.trim();
const shell = (...args) => adb('shell',...args);
const labelMatches = (node,label) => node.text === label || node['content-desc'] === label;

async function until(label, check, timeout = 30000) {
  const end = Date.now()+timeout;
  do {
    signal.throwIfAborted();
    const value = await check();
    if (value) return value;
    await delay(300);
  } while (Date.now() < end);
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

async function prepare(temp, devices, identity, volumeFile) {
  // The same simulated TV answers both the virtual LAN and the pinned LE stream.
  const {request,extend} = devices.controls;
  devices.controls.request = function(bar,path,method,body) {
    if (!bar && path === '/lumo/bluetooth' && method === 'GET') return {ITEM:bluetooth};
    if (!bar && path === '/lumo/volume' && method === 'GET') return volumeReply(volumeFile);
    return request.call(this,bar,path,method,body);
  };
  devices.controls.extend = function(bar,path,items) {
    const rows = extend.call(this,bar,path,items);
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
    if (!bar && path.endsWith('/system/system_information/tv_information'))
      rows.push({CNAME:'software',TYPE:'T_STRING_V1',VALUE:'Lumo TV'});
    return rows;
  };
  devices.saveTestWifi('tv');
  if (pairedBar) devices.saveTestWifi('bar');
  devices.selectSource('HDMI-1');
  devices.picture.resolution = '1080p';
  devices.tvAudio.volume = 18;
  const shortcuts = [
    {app:'44',label:'YouTube'}, {app:'33',label:'Prime Video'}, {app:'local:cast-app',label:'Cast an app'},
  ];
  // Customize the generated pairing before its first and only transfer to the disposable app.
  const push = async (command,file,target) => {
    assert.equal(command,'push');
    assert.equal(file,join(temp,'remote.json'));
    const state = JSON.parse(await readFile(file,'utf8'));
    const tv = state.devices.find(row => row.id === state.selected);
    Object.assign(tv,{model:'Living Room TV', bluetooth_control:bluetooth});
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
  };
  await shell('am','force-stop',pkg);
  await shell('su',identity,'mkdir','-p','/data/data/'+pkg+'/files');
  await shell('input','keyevent','KEYCODE_WAKEUP');
  await shell('wm','dismiss-keyguard');
  try {
    await startPaired({adb:push,shell,api:37,pkg,devices,identity,temp,ui,until,labelMatches},
      {shortcuts,channels:false,fullScreen:true});
    await until('HDMI signal',async () => {
      const nodes = await ui();
      return nodes.some(node => labelMatches(node,'HDMI-1')) && nodes.some(node => node.text?.startsWith('1080p'));
    });
  } finally {
    await shell('rm','-f',xml,'/data/local/tmp/lumo-test-remote.json').catch(() => {});
  }
}

async function main() {
  const scratch = await realpath(process.env.TMPDIR);
  assert(scratch.startsWith('/var/tmp/'));
  const net = await readFile('/proc/self/net/dev','utf8');
  assert.deepEqual([...net.matchAll(/^\s*([^\s:]+):/gm)].map(match => match[1]),['lo']);
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  assert.match(await shell('getprop','ro.hardware'),/^(ranchu|goldfish)$/);
  assert.equal(await shell('getprop','ro.build.version.sdk'),'37');
  assert.match(await shell('pm','path',pkg+'.test'),/^package:/);
  const identity = await shell('run-as',pkg,'id','-u');
  assert.match(identity,/^[1-9]\d{4,}$/);
  const ready = join(scratch,'bluetooth-screens-ready');
  const temp = await mkdtemp(join(scratch,'bluetooth-screens-'));
  let devices, peer, stopped, published = false;
  try {
    try {
      const key = join(temp,'key'), cert = join(temp,'cert');
      await exec('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=Sample TV',
        '-addext','subjectAltName=IP:127.0.0.1','-keyout',key,'-out',cert],{timeout:15000,signal});
      const tls = {key:await readFile(key),cert:await readFile(cert)};
      devices = await startDevices(tls,{tv:17345,bar:pairedBar ? 9000 : 0},tls,{player:() => ({ITEM:{state:'idle'}})});
      await prepare(temp,devices,identity,join(scratch,'bluetooth-volume-target'));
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
    } finally {
      await rm(temp,{recursive:true,force:true});
    }
    await writeFile(ready,'ready\n',{flag:'wx'});
    published = true;
    console.log('Ready for virtual remote screenshots.');
    while (!signal.aborted && process.ppid === owner) {
      assert(peer.exitCode === null && !peer.signalCode);
      await delay(300);
    }
  } finally {
    if (peer?.pid && peer.exitCode === null && !peer.signalCode) peer.kill('SIGTERM');
    await stopped;
    devices?.close();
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
