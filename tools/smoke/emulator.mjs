// Exercises device controls and optional LAN Jellyfin on a read-only AVD with loopback fixtures.
import assert from 'node:assert/strict';
import { spawn, execFile } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';
import { promisify } from 'node:util';
import { setTimeout as delay } from 'node:timers/promises';
import { checkApps, checkPlayers, checkHome } from './appChecks.mjs';
import { navigation, checkNavigation, dismissKeyboard, hasPlayback } from './navigation.mjs';
import { checkSetupTerms, checkTerms } from './termsChecks.mjs';
import { checkSettings } from './settingsChecks.mjs';
import { checkControls } from './controlChecks.mjs';
import { checkSoundbar, checkLinkedPower } from './soundbarChecks.mjs';
import { checkGroups } from './groupChecks.mjs';
import {
  checkAccess, checkChannels, checkKeys, checkFocus, checkFullScreen, checkLayout, checkDamagedFile,
  checkHandset, checkSyncPause, checkWifiRetry, dismissFullScreenTip, systemBars,
} from './resilience.mjs';
import { startAccessPoints } from './accessPoints.mjs';
import { checkMovedDevices } from './discovery.mjs';
import { homePassword, networkNames, startDevices } from './devices.mjs';

const [avd, apk, mode] = process.argv.slice(2);
const interactive = mode === '--interactive';
assert(!mode || interactive, 'Unknown emulator option');
assert(!interactive || apk, 'Supply a debug APK for the interactive wizard.');
assert(avd, 'Usage: node tools/smoke/emulator.mjs AVD_NAME [APK_TO_INSTALL]');
const sdk = process.env.ANDROID_HOME || join(homedir(),'Android/Sdk');
const exec = promisify(execFile);
const port = interactive ? 5586 : 5584;
const serial = 'emulator-' + port;
const pkg = 'app.lumoremote';
const temp = await mkdtemp(join(tmpdir(),'remote-smoke-'));
const adb = async (...args) => (await exec(join(sdk,'platform-tools/adb'),['-s',serial,...args], { timeout:30000 })).stdout.trim();
const shell = (...args) => adb('shell',...args);
async function capture(name, text) {
  if (text) await until(name+' screen rendered', async () => (await ui()).some(node => labelMatches(node,text,true)));
  if (!process.env.LUMO_SMOKE_SCREENSHOTS) return;
  await mkdir(process.env.LUMO_SMOKE_SCREENSHOTS, {recursive:true});
  const {stdout} = await exec(join(sdk,'platform-tools/adb'),['-s',serial,'exec-out','screencap','-p'],
    {encoding:'buffer', maxBuffer:8*1024*1024});
  await writeFile(join(process.env.LUMO_SMOKE_SCREENSHOTS,name+'.png'),stdout);
}
async function scrollList(toBottom) {
  const [w,h] = (await shell('wm','size')).match(/(\d+)x(\d+)/g).at(-1).split('x').map(Number);
  const from = Math.round(h*(toBottom ? .78 : .28)), to = Math.round(h*(toBottom ? .28 : .78));
  await shell('input','swipe',String(w>>1),String(from),String(w>>1),String(to),'180');
}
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
  // During a window transition Android may return success without writing a UI hierarchy.
  // Never use an earlier view of the same screen for the next input.
  const file = '/data/local/tmp/remote-smoke-window.xml';
  const xml = await until('fresh UI dump',async () => {
    await shell('rm','-f',file);
    await shell('uiautomator','dump',file);
    const snapshot = await shell('cat',file).catch(()=>'');
    return snapshot.endsWith('</hierarchy>') && snapshot;
  },15000);
  const nodes = [], ancestors = [];
  for (const [tag] of xml.matchAll(/<node\b[^>]+>|<\/node>/g)) {
    if (tag.startsWith('</')) { ancestors.pop(); continue; }
    const node = Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([,k,v]) => [k,v]));
    // Compose can expose the label as a child of the disabled button.
    if (ancestors.at(-1) === 'false') node.enabled = 'false';
    nodes.push(node);
    if (!tag.endsWith('/>')) ancestors.push(node.enabled);
  }
  if (await dismissFullScreenTip(nodes,touch)) return [];
  return nodes;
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
  const node = await until(find, async () => {
    const matches = (await ui()).filter(n => n.enabled === 'true' && labelMatches(n,find,exact));
    return matches.find(n => n.clickable === 'true') ?? matches[0];
  });
  console.log('Tap',find);
  await touch(node);
}
function center(node) {
  const [l,t,r,b] = node.bounds.match(/\d+/g).map(Number);
  return [String((l+r)>>1),String((t+b)>>1)];
}
function touch(node) {
  return shell('input','tap',...center(node));
}
const {hold,goRemote,catalog,swipeGroup} = navigation({ui, labelMatches, center, shell, until, touch, scrollList, tap});
async function checkTvStandby(phoneLabel, tvApp) {
  await until('TV controls locked in standby', async () => {
    const nodes = await ui();
    const disabled = ['CURRENT INPUT:','Menu','OK','Back on TV','TV Home','Keyboard','Backspace on the TV'];
    return disabled.every(label => nodes.some(n => labelMatches(n,label,true) && n.enabled === 'false')) &&
      !hasPlayback(nodes) && !nodes.some(n => labelMatches(n,tvApp,true)) &&
      nodes.some(n => labelMatches(n,phoneLabel,true) && n.enabled === 'true') &&
      nodes.some(n => n['content-desc'] === 'Volume up' && n.enabled === 'true') &&
      nodes.some(n => n['content-desc'] === 'TV power · Turn on' && n.enabled === 'true');
  });
  await capture('standby');
  const before = devices.keys.length;
  await hold('Volume up');
  await tap('Volume · Soundbar',false);
  await capture('standby-routing','What should the volume and mute buttons control?');
  await tap('Back');
  assert.equal(devices.keys.length,before,'Holding volume sent a soundbar key');
  const key = (await ui()).find(n => labelMatches(n,'Menu',true));
  await touch(key);
  await tap('Volume up');
  await until('soundbar receives volume in TV standby', () => devices.keys.slice(before)
    .some(([kind,set,code]) => kind === 'bar' && set === 5 && code === 1));
  assert(!devices.keys.slice(before).some(([kind]) => kind === 'tv'), 'Standby controls sent a TV key');
  await catalog();
  await tap('Shortcuts');
  const pin = await until('TV shortcut in standby', async () => (await ui()).find(n => labelMatches(n,tvApp,true)));
  assert.equal(pin.enabled, 'false');
  const launches = devices.launched.length;
  await touch(pin);
  const nodes = await ui();
  assert(nodes.some(n => labelMatches(n,phoneLabel,true) && n.enabled === 'true'));
  assert(!nodes.some(n => n.text === 'The TV is off. Turn it on first.'), 'Disabled launch reached the backend');
  assert.equal(devices.launched.length, launches);
  await goRemote();
  await tap('Settings');
  await until('Settings observes standby', async () => (await ui()).some(n => n.text.includes('The TV is off.')));
  await tap('TV settings backups');
  await until('manual TV backup stays visible in standby', async () => (await ui()).some(n =>
    n.text === 'Save a copy now' && n.enabled === 'false'));
  await capture('tv-backup-standby');
  await tap('Back to Settings');
  devices.setTvPower(true);
  await until('Settings observes wake', async () => !(await ui()).some(n => n.text.includes('The TV is off.')));
  await tap('Back to Remote');
  await hold('Menu');
  await tap('System');
  await until('network wake warning is visible beside Power Mode', async () => {
    const nodes = await ui();
    return nodes.some(n => n['content-desc'] === 'Power Mode · Quick Start') &&
      nodes.some(n => n.text.includes('Eco Mode can disconnect') && n.text.includes('power button on the TV'));
  });
  await capture('power-mode');
  devices.setTvPower(null);
  await tap('Go to Remote');
  await until('missing power reply locks the remote even when input reads work', async () => {
    const nodes = await ui();
    return !nodes.some(n => labelMatches(n,tvApp,true)) && !hasPlayback(nodes) && ['Menu','OK','Keyboard'].every(label =>
      nodes.some(n => labelMatches(n,label,true) && n.enabled === 'false')) &&
      nodes.some(n => labelMatches(n,phoneLabel,true) && n.enabled === 'true') &&
      nodes.some(n => n['content-desc'] === 'Volume up' && n.enabled === 'true');
  });
  const powerWarning = 'Lumo can’t connect to the TV';
  devices.setLink('tv', 'wifi', false);
  assert(!(await ui()).some(n => n.text === powerWarning), 'Passive polling showed a power dialog');
  await tap('TV power · Try power on');
  await until('unreachable TV shows the power-button guidance on tap', async () => {
    const nodes = await ui();
    return nodes.some(n => n.text === powerWarning) &&
      nodes.some(n => n.text === 'Use the power button on the TV to turn it on.');
  });
  await tap('OK');
  devices.setLink('tv', 'wifi', true);
  await tap('TV power · Try power on');
  await until('explicit wake restores controls after missing power reply', async () =>
    (await ui()).some(n => labelMatches(n,'Menu',true) && n.enabled === 'true'));
  devices.setTvPower(false);
  await tap('TV power · Turn on');
  await until('TV wakes and remote keys return', async () => (await ui()).some(n =>
    labelMatches(n,'Menu',true) && n.enabled === 'true'));
}

// A PIN field submits on its fourth digit, so callers pass dismiss = false: a late BACK would leave setup.
async function type(field, text, append = false, dismiss = true) {
  await tap(field);
  await until(field+' focused', async () => (await ui()).some(n =>
    n.class === 'android.widget.EditText' && n.focused === 'true'));
  if (append) await shell('input','keyevent','KEYCODE_MOVE_END');
  // Avoid putting field contents in the failure report for PINs, Wi-Fi or API credentials.
  try { await shell('input','text',text); }
  catch { throw Error('Could not type in '+field); }
  if (dismiss) await dismissKeyboard(shell);
}
let devices, emulator;
try {
  const existing = (await exec(join(sdk,'platform-tools/adb'),['devices'])).stdout;
  assert(!existing.includes(serial), 'Smoke-test emulator port already in use.');
  await exec('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=Test fixture',
    '-keyout',join(temp,'key'),'-out',join(temp,'cert')]);
  const tls = {key:await readFile(join(temp,'key')), cert:await readFile(join(temp,'cert'))};
  devices = await startDevices(tls, interactive ? {tv:0,bar:0} : undefined);
  if (!interactive) {
    devices.setLink('bar', 'ethernet', true);
    if (apk) devices.requireTerms();
    else devices.saveTestWifi('tv');
  }
  // Use the same RAM for the wizard and the automated cold boot. A small AVD can lose the
  // launcher or the first app window while Android is still starting its system services.
  const options = [...(interactive ? [] : ['-no-window']), '-memory','4096','-netsim-args','--hci-port 0'];
  const env = interactive ? {...process.env, XDG_RUNTIME_DIR:temp, ANDROID_TMP:temp} : process.env;
  emulator = spawn(join(sdk,'emulator/emulator'),['-avd',avd,'-port',String(port),'-read-only',
    ...options, '-no-snapshot','-no-audio'],{stdio:'ignore', env});
  // Publish the final names before Android caches its first scan during boot.
  let sync;
  if (interactive) {
    sync = await until('private Netsim control ports', async () => {
      if (emulator.exitCode !== null) throw Error('Emulator exited before boot.');
      try {
        return await startAccessPoints(temp);
      } catch (error) {
        if (error.code !== 'ENOENT' && error.cause?.code !== 'ECONNREFUSED') throw error;
      }
    });
    await sync(devices.panel().links);
  }
  await until('disposable AVD boot', async () => {
    if (emulator.exitCode !== null) throw Error('Emulator exited before boot.');
    return await shell('getprop','sys.boot_completed').catch(()=>'') === '1';
  },120000);
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  assert(Number(await shell('getprop','ro.build.version.sdk')) >= 37,
    'Use an Android 17 (API 37) or newer emulator.');
  if (apk) {
    // This is a fresh setup test. A disposable image can contain a build signed by another test key.
    const installed = (await shell('pm','list','packages',pkg)).split(/\r?\n/);
    if (installed.includes('package:'+pkg)) await adb('uninstall',pkg);
    await adb('install','--no-streaming',apk);
  }
  assert.match(await shell('pm','path',pkg),/^package:/);
  if (!apk) {
    const user = await shell('am','get-current-user');
    assert.equal(await shell('pm','clear','--user',user,pkg),'Success');
  }
  // The automated smoke test is entirely offline. The interactive wizard controls access
  // separately for each virtual Wi-Fi connection.
  const identity = (await shell('pm','list','packages','-U',pkg)).match(/uid:(\d+)/)[1];
  if (apk && !interactive) {
    const apps = {};
    for (const id of [44,33,12,108,104,67,87,92,...Array.from({length:32},(_,i)=>8000+i)]) {
      apps[id] = {name:'Example app '+id, payload:{NAME_SPACE:5, APP_ID:String(id), MESSAGE:null}};
    }
    const cache = join(temp,'app-catalog.json');
    await writeFile(cache,JSON.stringify({fetched:Date.now()/1000,apps}));
    await adb('push',cache,'/data/local/tmp/lumo-test-catalog.json');
    const dir = '/data/data/'+pkg+'/files';
    await shell('su',identity,'mkdir','-p',dir);
    await shell('su',identity,'cp','/data/local/tmp/lumo-test-catalog.json',dir+'/app-catalog.json');
  }
  if (!interactive) {
    for (const tool of ['iptables','ip6tables']) {
      await shell('su','0',tool,'-w','3','-I','OUTPUT','-m','owner','--uid-owner',identity,'-j','REJECT');
      await shell('su','0',tool,'-w','3','-I','INPUT','-p','udp','--dport','5353','-j','DROP');
    }
    await shell('su','0','iptables','-w','3','-I','OUTPUT','-m','owner','--uid-owner',identity,'-d','10.0.2.2',
      '-p','tcp','-m','multiport','--dports',[...Object.values(devices.ports),devices.jellyfinPort].join(','),
      '-j','ACCEPT');
  }
  await shell('input','keyevent','KEYCODE_WAKEUP');
  await shell('wm','dismiss-keyguard');
  if (interactive) {
    const { desktopWizard } = await import('./wizard.mjs');
    await desktopWizard({adb, shell, pkg, emulator, devices, identity, sync});
  } else {
    const context = {shell, adb, ui, devices, pkg, identity, temp, tap, type, touch, center, catalog, capture,
      hold, goRemote, reveal, scrollList, labelMatches, checkTvStandby, until};
    try {
      await exerciseApp(context);
    } catch (error) {
      await capture('failed').catch(() => {});
      throw error;
    }
  }
} finally {
  if (emulator && emulator.exitCode === null && emulator.signalCode === null) {
    const stopped = once(emulator,'exit');
    await adb('emu','kill').catch(()=>emulator.kill());
    await stopped;
  }
  devices?.close();
  await rm(temp,{recursive:true,force:true});
}

async function exerciseApp(context) {
  // sys.boot_completed can arrive before AOSP's first launcher window and its keyboard.
  await until('first interactive AVD window',async () => {
    const state=await shell('getprop','init.svc.bootanim');
    const focus=await shell('dumpsys','window','displays');
    return state === 'stopped' && /mCurrentFocus=Window[^\n]+launcher/i.test(focus);
  },60000);
  await delay(8000);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await until('setup choices',async () => (await ui()).some(n => n.text === 'Add a soundbar'));
  await systemBars(context,false);
  await capture('welcome','App privacy policy');
  await tap('Add a TV',false);
  await checkAccess(context);
  if (apk) {
    await until('automatic TV search completes', async () => (await ui()).some(n =>
      ['No TVs found on your network.', 'Tap your TV.'].includes(n.text)));
    await tap('Connect using the TV’s setup Wi-Fi');
    await tap('Can’t see the TV?');
    await until('rear-button guidance before pairing', async () =>
      (await ui()).some(n => n.text.includes('rear INPUT and VOL +')));
    await tap('Hide setup help');
    // The offline smoke test uses one radio to exercise the Wi-Fi settings fallback.
    await tap('Use Wi-Fi settings instead');
    await tap('Open Wi-Fi settings');
    await until('Android Wi-Fi panel', async () => (await ui()).some(n =>
      ['com.android.settings','com.android.systemui'].includes(n.package) &&
      /Internet|Wi-Fi|Wifi/.test(n.text)));
    assert.deepEqual(devices.pairing, []);
    await shell('svc','wifi','disable');
    await until('original Wi-Fi disconnected',async () => !(await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    assert(devices.setPhoneNetwork('tv'));
    await shell('svc','wifi','enable');
    await until('one PIN request on Wi-Fi join', () => devices.pairing.length > 0);
    assert.deepEqual(devices.pairing, ['/pairing/start']);
    await shell('input','keyevent','BACK');
    await until('TV PIN form', async () => (await ui()).some(n => n.text === 'TV pairing PIN'));
    await shell('wm','user-rotation','lock','1');
    await until('PIN in landscape', async () => (await ui()).some(n => n.text === 'TV pairing PIN'));
    await shell('wm','user-rotation','lock','0');
    await until('PIN after rotation', async () => (await ui()).some(n => n.text === 'TV pairing PIN'));
    await dismissKeyboard(shell);
    await capture('tv-pin');
    await type('TV pairing PIN','012');
    const pin = (await ui()).find(n => n.class === 'android.widget.EditText');
    assert(pin?.password === 'true' && !pin.text.includes('012'),'Partial PIN exposed to accessibility');
    await tap('No PIN on the TV?');
    await reveal('Request new PIN',true);
    assert.deepEqual(devices.pairing, ['/pairing/start']);
    await tap('Request new PIN');
    await until('replacement PIN request', () => devices.pairing.length >= 3);
    assert.deepEqual(devices.pairing, ['/pairing/start','/pairing/cancel','/pairing/start']);
    await type('TV pairing PIN','0123',false,false); // Four digits submit the PIN.
    await checkWifiRetry(context,networkNames.home);
    await type('Wi-Fi password',homePassword);
    assert(!JSON.stringify(await ui()).includes(homePassword),'Wi-Fi credential leaked into UI metadata');
    await tap('Join network');
    await until('update guidance on home Wi-Fi handoff', async () =>
      (await ui()).some(n => n.text.includes('If SmartCast is updating')));
    await until('home network required before saving', async () =>
      (await ui()).some(n => n.text.includes('Switch your phone back to')));
    assert(!(await ui()).some(n => n.text === 'TV connected'));
    // Rejoin the emulator Wi-Fi to get a fresh Android Network for the home-side verification.
    await shell('svc','wifi','disable');
    await until('setup Wi-Fi disconnected',async () => !(await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    devices.setPhoneNetwork('home');
    await shell('svc','wifi','enable');
    await until('home Wi-Fi connected',async () => (await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    await tap('Enter IP address');
    await type('TV IP address','10.0.2.2');
    await tap('Check address');
  } else {
    await tap('Enter IP address');
    await type('TV IP address','10.0.2.2');
    await tap('Show PIN on TV');
    await type('TV pairing PIN','0123',false,false); // Four digits pair and save the TV.
  }
  if (apk) await checkSetupTerms(context);
  await reveal('Verified private at setup');
  await until('three privacy readbacks',async () =>
    (await ui()).some(n => [n.text,n['content-desc']].some(v => v?.includes('Verified private at setup · 3 of 3'))));
  await capture('tv-connected');
  assert.equal(devices.panel().powerMode,'Quick Start', 'Pairing should enable network wake');
  assert.deepEqual(devices.settings,{smart_interactivity:'Off',limit_ad_tracking:'On',ad_replacement:'Off'});
  if (!(await ui()).some(n => n.text === 'Add another device')) await scrollList(false);
  await tap('Add another device');
  await tap('Add a soundbar',false);
  await until('automatic soundbar search completes', async () =>
    (await ui()).some(n => n.text === 'No soundbars found on your network.'));
  await tap('Connect using the soundbar’s setup Wi-Fi');
  await tap('Use Wi-Fi settings instead');
  await reveal('I’m on the soundbar’s Wi-Fi',true);
  await shell('input','keyevent','BACK');
  await until('Back restores soundbar discovery', async () =>
    (await ui()).some(n => n.text === 'Connect using the soundbar’s setup Wi-Fi'));
  await tap('Enter IP address');
  await type('Soundbar IP address','10.0.2.2');
  await tap('Connect by address');
  await tap('Save soundbar remote');
  await tap('Open soundbar remote');
  await tap('Vol +');
  await until('individual soundbar volume',() => devices.keys.some(([kind,set,code]) => kind==='bar' && set===5 && code===1));
  await checkGroups(context);
  await tap('Next remote');
  const beforePower = devices.keys.length;
  await tap('Power on all');
  await until('group power on',() => ['tv','bar'].every(kind =>
    devices.keys.slice(beforePower).some(([k,set,code]) => k===kind && set===11 && code===1)));
  assert.equal(devices.keys.length, beforePower + 2);
  const beforeVolume = devices.keys.length;
  await tap('Volume up on all devices');
  await until('group volume up',() => ['tv','bar'].every(kind =>
    devices.keys.slice(beforeVolume).some(([k,set,code]) => k===kind && set===5 && code===1)));
  await swipeGroup('right');
  await until('swipe to paired soundbar', async () => {
    const nodes = await ui();
    return nodes.some(n => labelMatches(n,'Vol +',true)) && nodes.some(n => n.text.startsWith('Test Soundbar Remote'));
  });
  await tap('Next remote');
  await swipeGroup('left');
  if (apk) await checkTerms(context);
  const navigationStart = devices.keys.length;
  await tap('Up');
  await tap('OK');
  await until('individual TV navigation',() => devices.keys.length >= navigationStart+2);
  assert.deepEqual(devices.keys.slice(navigationStart),[['tv',3,8],['tv',3,2]]);
  const startLevel = devices.barAudio.volume;
  const beforeTvRemote = devices.keys.length;
  const expectMeter = (level, muted = false) => until('TV remote soundbar meter', async () =>
    (await ui()).some(n => n['content-desc'] === 'Volume ' + level + (muted ? ', muted' : '')));
  await expectMeter(startLevel);
  await tap('Volume up');
  await expectMeter(startLevel + 1);
  await tap('Volume down');
  await expectMeter(startLevel);
  await tap('Mute');
  await expectMeter(startLevel, true);
  await tap('Mute');
  await expectMeter(startLevel);
  assert.deepEqual(devices.keys.slice(beforeTvRemote), [['bar',5,1], ['bar',5,0]]);
  assert.deepEqual(devices.audioWrites, [['bar','mute','On'], ['bar','mute','Off']]);
  assert.deepEqual(devices.tvAudio, {volume:6, mute:'Off', tv_speakers:'Off'});
  console.log('PASS: TV remote volume up, down, mute, unmute and soundbar meter with TV speakers off.');
  devices.tvAudio.tv_speakers = 'On';
  await tap('Volume up');
  await expectMeter(startLevel + 1);
  assert.equal(devices.tvAudio.volume,6,'Soundbar default also changed the TV');
  await tap('Volume · Soundbar');
  await tap('Both');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  await tap('Volume up');
  await until('one step on each output without rescaling', () =>
    devices.tvAudio.volume === 7 && devices.barAudio.volume === startLevel + 2);
  await tap('Mute');
  await until('both outputs muted with TV speakers on', () =>
    devices.tvAudio.mute === 'On' && devices.barAudio.mute === 'On');
  await tap('Volume · Both');
  await reveal('Keep TV volume in sync with soundbar', true);
  await tap('Keep TV volume in sync with soundbar');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  await until('proportional preview',async () => (await ui()).some(n => n.text === 'Start volume sync?'));
  assert.equal(devices.tvAudio.volume,7,'Opening the preview changed the TV');
  await tap('Start sync');
  await until('TV speaker follows the bar only after opt-in', () =>
    devices.tvAudio.volume === Math.round((startLevel + 2) * 50 / 35));
  await checkSyncPause(context);
  await tap('Volume · Both · Sync on');
  await tap('TV');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  const before = devices.tvAudio.volume;
  await tap('Volume down');
  await until('TV-only step', () => devices.tvAudio.volume === before - 1);
  assert.equal(devices.barAudio.volume,startLevel + 2);
  await tap('Volume · TV');
  await tap('Soundbar');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  console.log('PASS: TV, soundbar, both and opt-in sync with a confirmed preview.');
  console.log('PASS: TV PIN, privacy settings/readback, soundbar adoption, individual keys, group power and volume.');
  if (apk) {
    await tap('CURRENT INPUT:');
    await until('input picker shows both color modes only for supported ports', async () => {
      const labels = (await ui()).map(n => n.text);
      return ['HDMI-1 · UHD On','HDMI-1 · UHD Off','HDMI-3 · UHD On','HDMI-3 · UHD Off','HDMI-2'].every(s => labels.includes(s)) &&
        !labels.some(s => s?.startsWith('HDMI-2 · UHD'));
    });
    await capture('input-picker');
    await tap('HDMI-3 · UHD On');
    await until('third input selected with UHD enabled', async () => devices.hdmiColor.hdmi3 === 'On' &&
      (await ui()).some(n => n.text === 'HDMI-3'));
    await tap('CURRENT INPUT:');
    await tap('HDMI-3 · UHD Off');
    await until('same input with UHD disabled', () => devices.hdmiColor.hdmi3 === 'Off');
    devices.picture.lockedUhd = 'hdmi1';
    await tap('CURRENT INPUT:');
    await capture('locked-uhd','HDMI-1 · UHD On (read-only)');
    assert(!(await ui()).some(n => n.text === 'HDMI-1 · UHD Off'));
    await tap('HDMI-1 · UHD On (read-only)');
    await until('select a locked port without changing UHD', () => devices.panel().source === 'HDMI-1');
    devices.picture.lockedUhd = null;
    assert.equal(devices.hdmiColor.hdmi1,'On');
    await tap('CURRENT INPUT:');
    await tap('HDMI-2');
    await until('TV input selected',async () => (await ui()).some(n => n.text === 'HDMI-2'));
    await tap('Picture mode',false);
    await until('picture picker shows the current preset', async () => (await ui()).some(n => n.text === 'Standard'));
    await capture('picture-picker');
    await tap('Movie');
    await until('picture mode selected',() => devices.picture.mode === 'Movie');
    await checkHandset(context);
    await shell('settings','put','secure','show_ime_with_hard_keyboard','1');
    await reveal('Keyboard',true);
    await type('Keyboard','abc');
    await until('ordered live typing', () => devices.keys.filter(([kind,set]) => kind === 'tv' && set === 0)
      .map(([, ,code]) => code).join(',').includes('97,98,99'));
    await until('keyboard dismissal restores label and releases focus', async () => {
      const nodes = await ui();
      return nodes.some(n => n.text === 'Keyboard') && !nodes.some(n => n.class === 'android.widget.EditText' && n.focused === 'true');
    });
    await checkKeys(context);
    await checkFocus(context);
    await checkChannels(context);
    await checkNavigation(context);
    await checkSoundbar(context);
    await checkLinkedPower(context);
    await checkFullScreen(context);
    await checkApps(context);
    await checkSettings(context);
    await checkControls(context);
    await checkPlayers(context);
    await checkHome(context);
    await checkLayout(context);
    await checkDamagedFile(context);
    await checkMovedDevices(context);
  }
}
