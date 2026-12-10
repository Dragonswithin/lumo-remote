// Exercises device controls and optional LAN Jellyfin on a read-only AVD with loopback fixtures.
import assert from 'node:assert/strict';
import { spawn, execFile } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';
import { promisify } from 'node:util';
import { setTimeout as delay } from 'node:timers/promises';
import { startDevices } from './devices.mjs';

const [avd, apk] = process.argv.slice(2);
assert(avd, 'Usage: node tools/smoke/emulator.mjs AVD_NAME [APK_TO_INSTALL]');
const sdk = process.env.ANDROID_HOME || join(homedir(),'Android/Sdk');
const exec = promisify(execFile);
const port = 5584;
const serial = 'emulator-' + port;
const pkg = 'app.lumoremote';
const temp = await mkdtemp(join(tmpdir(),'remote-smoke-'));
const adb = async (...args) => (await exec(join(sdk,'platform-tools/adb'),['-s',serial,...args], { timeout:30000 })).stdout.trim();
const shell = (...args) => adb('shell',...args);
async function until(label, check, timeout = 30000) {
  const end = Date.now()+timeout;
  do {
    const result = await check();
    if (result) return result;
    await delay(200);
  } while (Date.now()<end);
  throw Error('Timed out waiting for '+label);
}
async function ui() {
  await shell('uiautomator','dump','/data/local/tmp/remote-smoke-window.xml');
  const xml = await shell('cat','/data/local/tmp/remote-smoke-window.xml');
  return [...xml.matchAll(/<node\b[^>]+>/g)].map(([tag]) =>
    Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([,k,v]) => [k,v])));
}
const labelMatches = (node, label, exact) =>
  [node.text, node['content-desc'], node['resource-id']].some(value => value && (exact ? value === label : value.includes(label)));
async function reveal(label, exact = false) {
  const size = (await shell('wm','size')).match(/(\d+)x(\d+)/g).at(-1).split('x').map(Number);
  for (let attempt = 0; attempt < 6; attempt++) {
    if ((await ui()).some(node => labelMatches(node, label, exact))) return;
    const [width,height] = size;
    await shell('input','swipe',String(width >> 1),String(Math.floor(height * 0.75)),
      String(width >> 1),String(Math.floor(height * 0.33)),'260');
  }
  throw Error('Could not reveal '+label);
}
async function tap(find, exact = true) {
  const node = await until(find, async () => (await ui()).find(n => n.enabled === 'true' &&
    labelMatches(n,find,exact)));
  console.log('Tap',find);
  const [l,t,r,b] = node.bounds.match(/\d+/g).map(Number);
  await shell('input','tap',String((l+r)>>1),String((t+b)>>1));
}
async function swipeGroup(direction) {
  const volume = await until('group volume label', async () =>
    (await ui()).find(node => node.text === 'Volume'));
  const [left,top,right,bottom] = volume.bounds.match(/\d+/g).map(Number);
  const midX = (left+right)>>1, midY = (top+bottom)>>1;
  const endX = Math.round(midX * (direction === 'left' ? 0.4 : 1.6));
  await shell('input','swipe',String(midX),String(midY),String(endX),String(midY),'220');
}
async function type(field, text, append = false) {
  await tap(field);
  if (append) await shell('input','keyevent','KEYCODE_MOVE_END');
  await shell('input','text',text);
  // Dismiss a visible IME without navigating away when a hardware keyboard is active.
  if ((await shell('dumpsys','input_method')).includes('mInputShown=true')) await shell('input','keyevent','BACK');
}
let devices, emulator;
try {
  const existing = (await exec(join(sdk,'platform-tools/adb'),['devices'])).stdout;
  assert(!existing.includes(serial), 'Smoke-test emulator port already in use.');
  await exec('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=Test fixture',
    '-keyout',join(temp,'key'),'-out',join(temp,'cert')]);
  devices = await startDevices({ key: await readFile(join(temp,'key')), cert: await readFile(join(temp,'cert')) });
  emulator = spawn(join(sdk,'emulator/emulator'),['-avd',avd,'-port',String(port),'-read-only','-no-window',
    '-no-snapshot','-no-audio'],{ stdio:'ignore' });
  await until('disposable AVD boot', async () => {
    if (emulator.exitCode !== null) throw Error('Emulator exited before boot.');
    return await shell('getprop','sys.boot_completed').catch(()=>'') === '1';
  },120000);
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  if (apk) {
    // This is a fresh setup test. A disposable image can contain a build signed by another test key.
    const installed = (await shell('pm','list','packages',pkg)).split(/\r?\n/);
    if (installed.includes('package:'+pkg)) await adb('uninstall',pkg);
    await adb('install',apk);
  }
  assert.match(await shell('pm','path',pkg),/^package:/);
  if (!apk) {
    const user = await shell('am','get-current-user');
    assert.equal(await shell('pm','clear','--user',user,pkg),'Success');
  }
  // Restrict the test app’s network to this run’s fixture endpoints.
  const identity = (await shell('pm','list','packages','-U',pkg)).match(/uid:(\d+)/)[1];
  for (const tool of ['iptables','ip6tables']) {
    await shell('su','0',tool,'-I','OUTPUT','-m','owner','--uid-owner',identity,'-j','REJECT');
  }
  await shell('su','0','iptables','-I','OUTPUT','-m','owner','--uid-owner',identity,'-d','10.0.2.2',
    '-p','tcp','-m','multiport','--dports','7345,9000,' + devices.jellyfinPort,'-j','ACCEPT');
  if (Number(await shell('getprop','ro.build.version.sdk')) >= 37)
    await shell('pm','grant',pkg,'android.permission.ACCESS_LOCAL_NETWORK');
  await shell('input','keyevent','KEYCODE_WAKEUP');
  await shell('wm','dismiss-keyguard');
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await tap('Add a TV',false);
  await type('TV IP address','10.0.2.2');
  await tap('Show PIN on TV');
  await type('TV pairing PIN','0123');
  await tap('Save TV remote');
  await until('three privacy readbacks',async () =>
    (await ui()).some(n => [n.text,n['content-desc']].some(v => v?.includes('3 of 3 controls verified private'))));
  assert.deepEqual(devices.settings,{smart_interactivity:'Off',limit_ad_tracking:'On',ad_replacement:'Off'});
  await tap('Add a soundbar',false);
  await tap('On my home network');
  await type('Soundbar IP address','10.0.2.2');
  await tap('Connect by address');
  await tap('Save soundbar remote');
  await tap('Open remotes');
  await tap('Vol +');
  await until('individual soundbar volume',() => devices.keys.some(([kind,set,code]) => kind==='bar' && set===5 && code===1));
  await tap('Next remote');
  await tap('Power on all');
  await until('group power on',() => ['tv','bar'].every(kind =>
    devices.keys.some(([k,set,code]) => k===kind && set===11 && code===1)));
  const beforeVolume = devices.keys.length;
  await tap('Volume up on all devices');
  await until('group volume up',() => ['tv','bar'].every(kind =>
    devices.keys.slice(beforeVolume).some(([k,set,code]) => k===kind && set===5 && code===1)));
  await swipeGroup('right');
  await until('swipe to paired soundbar', async () => {
    const nodes = await ui();
    return nodes.some(n => n.text === 'Vol +') && nodes.some(n => n.text === 'Test Speaker');
  });
  await tap('Next remote');
  await swipeGroup('left');
  await tap('Up');
  await until('individual TV navigation',() => devices.keys.some(([kind,set,code]) => kind==='tv' && set===3 && code===8));
  console.log('PASS: TV PIN, privacy settings/readback, soundbar adoption, individual keys, group power and volume.');
  if (apk) {
    await reveal('Keyboard',true);
    await type('Keyboard','abc');
    await until('ordered live typing', () => devices.keys.filter(([kind,set]) => kind === 'tv' && set === 0)
      .map(([, ,code]) => code).join(',').includes('97,98,99'));
    await tap('Apps');
    await reveal('Add a custom shortcut',true);
    await tap('Add a custom shortcut');
    await type('Name','Cinema');
    await type('Web address','fixture.invalid/player',true);
    await tap('Save');
    await until('shortcut saved offline', async () => {
      const nodes = await ui();
      return nodes.some(n => n.text === 'Cinema') && nodes.some(n => n.text === 'Remote') &&
        nodes.some(n => n.text?.includes('https://fixture.invalid/player'));
    });
    await tap('Remote');
    await tap('Cinema');
    await until('pinned TV launch', () => devices.launched.some(p =>
      p.NAME_SPACE === 4 && p.APP_ID === '17' && p.MESSAGE === 'https://fixture.invalid/player'));
    await tap('Settings');
    await tap('Picture');
    await tap('Brightness &amp; contrast');
    await tap('+');
    await until('picture readback', () => devices.picture.brightness === 51);
    await shell('input','keyevent','BACK');
    await shell('input','keyevent','BACK');
    console.log('PASS: ordered live typing, offline shortcut editing, pinned launch and picture adjustment.');
    await tap('Privacy', false);
    await until('native privacy readback', async () => (await ui()).some(n => n.text === 'Private'));
    await tap('On');
    await until('Viewing Data enabled on the fixture', () => devices.settings.smart_interactivity === 'On');
    await tap('Make all private');
    await until('Viewing Data restored to private', () => devices.settings.smart_interactivity === 'Off');
    await shell('input','keyevent','BACK');
    await reveal('Jellyfin playback');
    await tap('Jellyfin playback',false);
    await reveal('Test connection',true);
    await tap('Test connection');
    await until('validation on an empty Jellyfin form', async () =>
      (await ui()).some(n => n.text?.includes('Jellyfin address')));
    await shell('input','keyevent','BACK');
    await reveal('Jellyfin playback');
    await tap('Jellyfin playback',false);
    const serverUrl = 'http://10.0.2.2:' + devices.jellyfinPort;
    await reveal('Server address',true);
    await type('Server address',serverUrl);
    await until('fixture URL entered', async () => (await ui()).some(n => n.text === serverUrl));
    await reveal('API key',true);
    await type('API key',devices.jellyfinKey);
    await reveal('Test connection',true);
    await tap('Test connection');
    await until('authenticated Jellyfin session request', async () => {
      if (devices.sessionRequests.at(-1) === true) return true;
      const nodes = await ui();
      // Surface validation failures without printing form contents or credentials.
      for (const reason of ['32-character hexadecimal', 'Jellyfin refused', 'valid TV IP',
        'Use HTTPS outside', 'must start with', 'Unable to resolve', 'Failed to connect']) {
        if (nodes.some(n => n.text?.includes(reason))) throw Error('Jellyfin form reported '+reason);
      }
      return false;
    });
    await reveal('Connected',true);
    await shell('input','keyevent','BACK');
    await reveal('Background controls');
    await tap('Background controls',false);
    await until('two background options default to off', async () => {
      const switches = (await ui()).filter(n => n.checkable === 'true');
      return switches.length === 2 && switches.every(n => n.checked === 'false');
    });
    await tap('Open Jellyfin on SmartCast Home',false);
    await until('automation switch saved', async () => (await ui()).some(n => n.checked === 'true'));
    await shell('input','keyevent','BACK');
    console.log('PASS: native privacy changes and readback, Jellyfin validation and authenticated LAN HTTP, monitor settings and Back.');
  }
} finally {
  if (emulator && emulator.exitCode === null) {
    const stopped = once(emulator,'exit');
    await adb('emu','kill').catch(()=>emulator.kill());
    await stopped;
  }
  devices?.close();
  await rm(temp,{recursive:true,force:true});
}
