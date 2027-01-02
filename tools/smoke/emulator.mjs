// Exercises device controls and optional LAN Jellyfin on a read-only AVD with loopback fixtures.
// Works on Android 10 (API 29) and newer. Checks that depend on a later Android version read the
// emulator's API level from the shared context.
// LUMO_SMOKE_SCREENSHOTS names a folder for screenshots and, after a failure, the screen's layout
// and the crash log. LUMO_SMOKE_ONLY lists the closing sections to run, such as "keys,moved".
// LUMO_SMOKE_QUICK=1 skips the setup flow and starts with a paired TV and soundbar. Use it while
// working on the closing sections. Only a run without it checks setup, pairing and groups.
// Use LUMO_SMOKE_QUICK=1 with LUMO_SMOKE_ONLY=playbackLayout for the two portrait playback fixtures alone.
// LUMO_SMOKE_ONLY=pairOnly starts with a new install and checks that the TV keeps its original settings.
// LUMO_SMOKE_ONLY=upgrade with LUMO_SMOKE_UPGRADE_FROM pointing to the previous APK tests an in-place update.
// With LUMO_SMOKE_ONLY=samsung, LUMO_SMOKE_SAMSUNG_LAB points to a lumo-tv-emulator checkout. Its virtual
// Samsung TV is the first paired remote. The default Samsung fixture adds a TV beside SmartCast.
// LUMO_SMOKE_SAMSUNG_MODELS=all or a comma-separated list selects the lab's model-specific checks.
// LUMO_SMOKE_SAMSUNG_REPLY selects a single local, redacted setup reply instead of a built-in model.
// LUMO_SMOKE_HOLD keeps a failed emulator and its fixtures for that many seconds, or until a file
// named "release" appears in the screenshots folder.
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
import { checkNewTvApps, checkSetupTerms, checkTerms } from './termsChecks.mjs';
import { checkSettings } from './settingsChecks.mjs';
import { checkControls } from './controlChecks.mjs';
import { checkSoundbar, checkLinkedPower } from './soundbarChecks.mjs';
import { checkGroups } from './groupChecks.mjs';
import {
  checkAccess, checkChannels, checkKeys, checkFocus, checkFullScreen, checkLayout, checkDamagedFile,
  checkHandset, checkSyncPause, checkWifiRetry, dismissFullScreenTip, systemBars, waitForSystemApp,
  checkPlacement, checkPrivacy,
} from './resilience.mjs';
import { startAccessPoints } from './accessPoints.mjs';
import { checkMovedDevices } from './discovery.mjs';
import { homePassword, networkNames, startDevices } from './devices.mjs';
import { startPaired } from './pairedStart.mjs';
import { checkPlaybackLayout, layoutHub } from './playbackLayout.mjs';
import { startSamsung } from './samsung.mjs';
import { samsungModels, startSamsungLab } from './samsungLab.mjs';
import { checkSamsung } from './samsungChecks.mjs';
import { checkUpgrade } from './upgrade.mjs';
import { jellyfinCertificate } from './trustStore.mjs';

const [avd, apk, mode] = process.argv.slice(2);
const interactive = mode === '--interactive';
const quick = process.env.LUMO_SMOKE_QUICK === '1';
const lab = process.env.LUMO_SMOKE_SAMSUNG_LAB;
assert(!lab || apk && !interactive && process.env.LUMO_SMOKE_ONLY === 'samsung',
  'Run the Samsung lab alone on a disposable emulator with an APK and LUMO_SMOKE_ONLY=samsung.');
const models = samsungModels(lab,process.env.LUMO_SMOKE_SAMSUNG_MODELS);
const hub = process.env.LUMO_SMOKE_ONLY === 'playbackLayout' ? layoutHub() : null;
const pairOnly = process.env.LUMO_SMOKE_ONLY === 'pairOnly';
const upgrade = process.env.LUMO_SMOKE_ONLY === 'upgrade';
const previous = process.env.LUMO_SMOKE_UPGRADE_FROM;
assert(!upgrade || previous && apk && !quick && !interactive, 'Supply a previous APK and a replacement for an upgrade.');
assert(!hub || quick, 'The playback layout check needs LUMO_SMOKE_QUICK=1.');
assert(!mode || interactive, 'Unknown emulator option');
assert(!interactive || apk, 'Supply a debug APK for the interactive wizard.');
assert(!quick || apk && !interactive, 'The quick start needs a debug APK and no wizard.');
assert(avd, 'Usage: node tools/smoke/emulator.mjs AVD_NAME [APK_TO_INSTALL]');
const sdk = process.env.ANDROID_HOME || join(homedir(),'Android/Sdk');
const exec = promisify(execFile);
const port = interactive ? 5586 : 5584;
const serial = 'emulator-' + port;
const pkg = 'app.lumoremote';
const temp = await mkdtemp(join(tmpdir(),'remote-smoke-'));
const adb = async (...args) => {
  // Package Manager may still be starting when a cold AVD reports boot completion.
  const timeout = args[0] === 'install' ? 120000 : 30000;
  return (await exec(join(sdk,'platform-tools/adb'),['-s',serial,...args],{timeout})).stdout.trim();
};
let api = 37;
const deviceShell = (...args) => adb('shell',...args);
// Android 10 and 11 name the rotation command set-user-rotation and cannot report the current lock.
const shell = async (...args) => {
  if (api >= 31 || args[0] !== 'wm' || args[1] !== 'user-rotation') return deviceShell(...args);
  if (args.length > 2) return deviceShell('wm','set-user-rotation',...args.slice(2));
  const locked = await deviceShell('settings','get','system','accelerometer_rotation') === '0';
  return locked ? 'lock '+await deviceShell('settings','get','system','user_rotation') : 'free';
};
async function capture(name, text) {
  if (text) await until(name+' screen rendered', async () => (await ui()).some(node => labelMatches(node,text,true)));
  if (!process.env.LUMO_SMOKE_SCREENSHOTS) return;
  await mkdir(process.env.LUMO_SMOKE_SCREENSHOTS, {recursive:true});
  const {stdout} = await exec(join(sdk,'platform-tools/adb'),['-s',serial,'exec-out','screencap','-p'],
    {encoding:'buffer', maxBuffer:8*1024*1024});
  await writeFile(join(process.env.LUMO_SMOKE_SCREENSHOTS,name+'.png'),stdout);
}
// After a failure, keep the screen's layout and the emulator's crash and app lines beside the
// screenshot. Everything in them comes from the disposable AVD and the loopback fixtures.
async function saveFailure() {
  const folder = process.env.LUMO_SMOKE_SCREENSHOTS;
  if (!folder) return;
  const file = '/data/local/tmp/remote-smoke-failed.xml';
  await shell('uiautomator','dump',file).catch(() => {});
  await writeFile(join(folder,'failed-ui.xml'),await shell('cat',file).catch(() => ''));
  const {stdout} = await exec(join(sdk,'platform-tools/adb'),['-s',serial,'logcat','-d','-t','4000','-v','brief'],
    {maxBuffer:32*1024*1024});
  // A busy host can make the emulator's renderer time out, after which Android 10 stops drawing.
  const wanted = /^E\/AndroidRuntime|FATAL EXCEPTION|lumoremote|Force finishing|has died|ANR in|dequeueBuffer failed/;
  await writeFile(join(folder,'failed-log.txt'),stdout.split('\n').filter(line => wanted.test(line)).join('\n'));
}
// A maintainer can inspect the failed screen over adb while the fixtures still answer.
async function holdFailure() {
  const seconds = Number(process.env.LUMO_SMOKE_HOLD || 0);
  const folder = process.env.LUMO_SMOKE_SCREENSHOTS;
  if (!seconds || !folder) return;
  console.log('HOLD', serial, 'for', seconds, 's');
  const end = Date.now()+seconds*1000;
  while (Date.now() < end && emulator.exitCode === null) {
    if (await readFile(join(folder,'release')).then(() => true,() => false)) break;
    await delay(1000);
  }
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
    // uiautomator can crash on its way out after writing the whole file, so the file decides.
    await shell('uiautomator','dump',file).catch(() => {});
    const snapshot = await shell('cat',file).catch(()=>'');
    return snapshot.endsWith('</hierarchy>') && snapshot;
  },45000); // A cold start on a busy host can keep the window changing for longer than 15 s.
  const nodes = [], ancestors = [];
  for (const [tag] of xml.matchAll(/<node\b[^>]+>|<\/node>/g)) {
    if (tag.startsWith('</')) { ancestors.pop(); continue; }
    const node = Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([,k,v]) => [k,v]));
    // Compose can expose the label as a child of the disabled button.
    if (ancestors.at(-1) === 'false') node.enabled = 'false';
    nodes.push(node);
    if (!tag.endsWith('/>')) ancestors.push(node.enabled);
  }
  if (await dismissFullScreenTip(nodes,touch) || await waitForSystemApp(nodes,touch)) return [];
  return nodes;
}
// A shortcut button on the remote also says what kind it is, after the action that names it.
const kinds = ['Installed app','Web app','Website','Cast','Phone'];
const labelMatches = (node, label, exact) =>
  [node.text, node['content-desc'], node['resource-id']].some(value => value && (exact ?
    value === label || kinds.some(kind => value === label+', '+kind) : value.includes(label)));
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
const {hold,goRemote,shortcuts,addShortcut,swipeGroup} =
  navigation({pkg, ui, labelMatches, center, shell, until, touch, scrollList, tap});
async function checkTvStandby(phoneLabel, tvApp, phoneName, tvName) {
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
  await hold('Volume · Soundbar',false);
  await capture('standby-routing','What should the volume and mute buttons control?');
  await tap('Back');
  assert.equal(devices.keys.length,before,'Holding volume sent a soundbar key');
  const key = (await ui()).find(n => labelMatches(n,'Menu',true));
  await touch(key);
  await tap('Volume up');
  await until('soundbar receives volume in TV standby', () => devices.keys.slice(before)
    .some(([kind,set,code]) => kind === 'bar' && set === 5 && code === 1));
  assert(!devices.keys.slice(before).some(([kind]) => kind === 'tv'), 'Standby controls sent a TV key');
  await shortcuts();
  const pin = await until('TV shortcut in standby', async () => (await ui()).find(n => n.text === tvName));
  assert.equal(pin.enabled, 'false');
  const launches = devices.launched.length;
  await touch(pin);
  const nodes = await ui();
  assert(nodes.some(n => n.text === phoneName && n.enabled === 'true'));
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
let devices, emulator, samsung;
try {
  const existing = (await exec(join(sdk,'platform-tools/adb'),['devices'])).stdout;
  assert(!existing.includes(serial), 'Smoke-test emulator port already in use.');
  const certificate = async (file, ...options) => {
    const key = join(temp,file+'-key'), cert = join(temp,file);
    await exec('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-days','1',...options,
      '-keyout',key,'-out',cert]);
    return {key:await readFile(key), cert:await readFile(cert)};
  };
  const tls = await certificate('cert','-subj','/CN=Test fixture');
  const webTls = await certificate(jellyfinCertificate,'-subj','/CN=Test Jellyfin',
    '-addext','subjectAltName=IP:10.0.2.2');
  devices = await startDevices(tls, interactive ? {tv:0,bar:0} : undefined, webTls, hub);
  if (!interactive) samsung = lab ? await startSamsungLab(lab,models[0]) : await startSamsung(tls);
  if (!interactive) {
    devices.setLink('bar', 'ethernet', true);
    if (apk && !quick && !pairOnly && !upgrade) devices.requireTerms();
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
  },360000);
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  api = Number(await shell('getprop','ro.build.version.sdk'));
  assert(api >= 29, 'Use an Android 10 (API 29) or newer emulator.');
  console.log('Android API', api);
  // The automated run has no internet. Android 10 would otherwise stop rejoining its Wi-Fi.
  if (!interactive) await shell('settings','put','global','captive_portal_mode','0');
  if (apk) {
    // This is a fresh setup test. A disposable image can contain a build signed by another test key.
    const installed = (await shell('pm','list','packages',pkg)).split(/\r?\n/);
    if (installed.includes('package:'+pkg)) await adb('uninstall',pkg);
    await adb('install','--no-streaming',upgrade ? previous : apk);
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
      // Installed apps have their own page. The large IDs fill the Other category of web apps.
      apps[id] = {name:'Example app '+id, payload:{NAME_SPACE:id >= 8000 ? 4 : 5, APP_ID:String(id), MESSAGE:null}};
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
    // One rule for each port. The Android 10 emulator's kernel has no multiport match.
    for (const open of [...Object.values(devices.ports),devices.jellyfinPort,samsung.port])
      await shell('su','0','iptables','-w','3','-I','OUTPUT','-m','owner','--uid-owner',identity,'-d','10.0.2.2',
        '-p','tcp','--dport',String(open),'-j','ACCEPT');
  }
  await shell('input','keyevent','KEYCODE_WAKEUP');
  await shell('wm','dismiss-keyguard');
  if (interactive) {
    const { desktopWizard } = await import('./wizard.mjs');
    await desktopWizard({adb, shell, pkg, emulator, devices, identity, sync, api});
  } else {
    const context = {shell, adb, ui, devices, pkg, identity, temp, tap, type, touch, center, shortcuts, addShortcut,
      capture, hold, goRemote, reveal, scrollList, labelMatches, checkTvStandby, until, api, samsung};
    try {
      await exerciseApp(context);
    } catch (error) {
      await capture('failed').catch(() => {});
      await saveFailure().catch(() => {});
      console.log('FAILED:',error.message);
      await holdFailure().catch(() => {});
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
  await samsung?.close();
  await rm(temp,{recursive:true,force:true});
}

async function exerciseApp(context) {
  // sys.boot_completed can arrive before AOSP's first launcher window and its keyboard.
  await until('first interactive AVD window',async () => {
    const state=await shell('getprop','init.svc.bootanim');
    const focus=await shell('dumpsys','window','displays');
    if (/mCurrentFocus=Window[^\n]+Not Responding/.test(focus)) await ui();
    return state === 'stopped' && /mCurrentFocus=Window[^\n]+launcher/i.test(focus);
  },180000);
  await delay(8000);
  // Setup treats a Wi-Fi network that appears later as the device's own. Start on home Wi-Fi.
  await until('emulator Wi-Fi connected',async () => (await shell('ip','-4','addr','show','wlan0')).includes('inet '),
    120000);
  if (hub) return checkPlaybackLayout(context,hub);
  if (upgrade) {
    await startTvSetup(context);
    return checkUpgrade(context,apk,openPinByAddress);
  }
  if (pairOnly) return checkPairOnly(context);
  if (models.length) {
    for (const [i,model] of models.entries()) {
      if (i) {
        await samsung.close();
        context.samsung = samsung = await startSamsungLab(lab,model);
      }
      console.log('Samsung profile',i+1,'of',models.length,samsung.model);
      await startTvSetup(context,i === 0);
      await checkSamsung(context);
    }
    console.log('PASS: checked',models.length,'Lumo TV Emulator Samsung profiles on API',api);
    return;
  }
  if (lab) await startTvSetup(context);
  else if (quick) await startPaired(context);
  else await setUpDevices(context);
  if (apk) await checkSections(context);
}

// Start from a new install for both SmartCast and the Samsung remote lab.
async function startTvSetup(context, checkPermission = true) {
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  // The first start after an install can take a while on a busy host.
  await until('setup choices',async () => (await ui()).some(n => n.text === 'Add a soundbar'),90000);
  if (checkPermission) {
    // Full screen starts with Android 11. Android 10 keeps its bars.
    await systemBars(context,api < 30);
    await capture('welcome','App privacy policy');
  }
  await tap('Add a TV',false);
  if (checkPermission) await checkAccess(context);
}

async function checkSetupDefault() {
  await until('pairing defaults to leaving the TV alone', async () =>
    (await ui()).some(n => n.text.includes('Keep the TV’s power and privacy settings')));
}

async function chooseSetupSettings() {
  await checkSetupDefault();
  await tap('Pair and adjust');
  await until('power and privacy changes explained before the PIN', async () =>
    (await ui()).some(n => n.text.includes('standby power') && n.text.includes('Limit Ad Tracking')));
  await reveal('TV pairing PIN',true);
}

async function openPinByAddress() {
  await tap('Enter IP address');
  await type('TV IP address','10.0.2.2');
  await tap('Connect by address');
}

async function checkPairOnly(context) {
  const before = {...devices.settings};
  assert.equal(devices.panel().powerMode,'Eco Mode');
  await startTvSetup(context);
  await openPinByAddress();
  await checkSetupDefault();
  await reveal('TV pairing PIN',true);
  await capture('pair-only');
  await type('TV pairing PIN','0123',false,false);
  await until('TV pairing saved without applying changes',async () => {
    const nodes = await ui();
    return nodes.some(n => n.text === 'Open TV remote') &&
      !nodes.some(n => /Retry setup settings|Verified private at setup|network wake/.test(n.text));
  });
  await tap('Open TV remote');
  for (const restart of [false,true]) {
    if (restart) {
      await shell('am','force-stop',pkg);
      await shell('am','start','-W','-n',pkg+'/.MainActivity');
    }
    await until('paired SmartCast controls',async () => (await ui()).some(n =>
      labelMatches(n,'Menu',true) && n.enabled === 'true'));
    assert(devices.panel().paired);
    assert.equal(devices.panel().powerMode,'Eco Mode');
    assert.deepEqual(devices.settings,before);
  }
  console.log('PASS: default PIN pairing and restart kept Eco Mode and all TV privacy settings.');
}

// Sets up and pairs both devices through the app's own screens, as a new user would.
async function setUpDevices(context) {
  await startTvSetup(context);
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
    await reveal('Open Wi-Fi settings',true);
    await tap('Open Wi-Fi settings');
    await until('Android Wi-Fi panel', async () => (await ui()).some(n =>
      ['com.android.settings','com.android.systemui'].includes(n.package) &&
      /Internet|Wi-Fi|Wifi/.test(n.text)));
    assert.deepEqual(devices.pairing, []);
    await shell('svc','wifi','disable');
    await until('original Wi-Fi disconnected',async () => !(await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    assert(devices.setPhoneNetwork('tv'));
    await shell('svc','wifi','enable');
    // The emulator's Wi-Fi can take a while to come back on a busy host.
    await until('one PIN request on Wi-Fi join', () => devices.pairing.length > 0, 90000);
    assert.deepEqual(devices.pairing, ['/pairing/start']);
    await shell('input','keyevent','BACK');
    await until('TV PIN form', async () => (await ui()).some(n => n.text === 'TV pairing PIN'));
    await shell('wm','user-rotation','lock','1');
    await until('setup choices in landscape', async () => (await ui()).some(n => n.text === 'Pair only'));
    await shell('wm','user-rotation','lock','0');
    await until('PIN after rotation', async () => (await ui()).some(n => n.text === 'TV pairing PIN'));
    await dismissKeyboard(shell);
    await capture('tv-pin');
    await chooseSetupSettings();
    await type('TV pairing PIN','012');
    const pin = (await ui()).find(n => n.class === 'android.widget.EditText');
    assert(pin?.password === 'true' && !pin.text.includes('012'),'Partial PIN exposed to accessibility');
    await tap('No PIN on the TV?');
    await reveal('Request new PIN',true);
    assert.deepEqual(devices.pairing, ['/pairing/start']);
    await tap('Request new PIN');
    await until('replacement PIN request', () => devices.pairing.length >= 3);
    assert.deepEqual(devices.pairing, ['/pairing/start','/pairing/cancel','/pairing/start']);
    await chooseSetupSettings();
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
    await until('home Wi-Fi connected',async () => (await shell('ip','-4','addr','show','wlan0')).includes('inet '),
      90000);
    await tap('Enter IP address');
    await type('TV IP address','10.0.2.2');
    await tap('Check address');
  } else {
    await openPinByAddress();
    await chooseSetupSettings();
    await type('TV pairing PIN','0123',false,false); // Four digits pair and save the TV.
  }
  if (apk) await checkSetupTerms(context);
  await reveal('Verified private at setup');
  await until('three privacy readbacks',async () =>
    (await ui()).some(n => [n.text,n['content-desc']].some(v => v?.includes('Verified private at setup · 3 of 3'))));
  await capture('tv-connected');
  assert.equal(devices.panel().powerMode,'Quick Start', 'Pair and adjust should enable network wake');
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
  // Back starts the search again. Its result moves the buttons below it, so wait for it.
  await until('repeated soundbar search completes', async () =>
    (await ui()).some(n => n.text === 'No soundbars found on your network.'));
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
  if (apk) {
    await checkNewTvApps(context);
    await checkTerms(context);
  }
  const navigationStart = devices.keys.length;
  await tap('Up');
  await tap('OK');
  await until('individual TV navigation',() => devices.keys.length >= navigationStart+2);
  assert.deepEqual(devices.keys.slice(navigationStart),[['tv',3,8],['tv',3,2]]);
  const startLevel = devices.barAudio.volume;
  const beforeTvRemote = devices.keys.length;
  // The meter reads its level out as a state description, which uiautomator dumps leave out.
  // Compare the soundbar's own level and check that the remote still shows the meter.
  const expectMeter = (level, muted = false) => until('TV remote soundbar meter', async () =>
    devices.barAudio.volume === level && (devices.barAudio.mute === 'On') === muted &&
      (await ui()).some(n => n['content-desc']?.startsWith('Volume · ')));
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
  // The meter opens its controls on a long press.
  await hold('Volume · Soundbar');
  await tap('Both');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  await tap('Volume up');
  await until('one step on each output without rescaling', () =>
    devices.tvAudio.volume === 7 && devices.barAudio.volume === startLevel + 2);
  await tap('Mute');
  await until('both outputs muted with TV speakers on', () =>
    devices.tvAudio.mute === 'On' && devices.barAudio.mute === 'On');
  // Both outputs received the step and mute. The meter names the source of its level.
  await hold('Volume · Soundbar');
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
  await hold('Volume · Soundbar · Sync on');
  await tap('TV');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  const before = devices.tvAudio.volume;
  await tap('Volume down');
  await until('TV-only step', () => devices.tvAudio.volume === before - 1);
  assert.equal(devices.barAudio.volume,startLevel + 2);
  await hold('Volume · TV');
  await tap('Soundbar');
  await reveal('Save volume controls', true);
  await tap('Save volume controls');
  console.log('PASS: TV, soundbar, both and opt-in sync with a confirmed preview.');
  console.log('PASS: TV PIN, privacy settings/readback, soundbar adoption, individual keys, group power and volume.');
}

async function checkSections(context) {
  const inputs = async () => {
    await tap('CURRENT INPUT:');
    // The picker has one button for each input. UHD color belongs to the input's own settings.
    await until('input picker shows one button for each input', async () => {
      const labels = (await ui()).map(n => n.text);
      return ['HDMI-1','HDMI-2','HDMI-3','Antenna','SmartCast','Chromecast'].every(s => labels.includes(s)) &&
        !labels.some(s => s?.includes('UHD'));
    });
    await capture('input-picker');
    await tap('HDMI-3');
    await until('third input selected', async () => devices.panel().source === 'HDMI-3' &&
      (await ui()).some(n => n.text === 'HDMI-3'));
    await tap('CURRENT INPUT:');
    await tap('HDMI-2');
    await until('TV input selected',async () => devices.panel().source === 'HDMI-2' &&
      (await ui()).some(n => n.text === 'HDMI-2'));
    assert.deepEqual(devices.hdmiColor,{hdmi1:'On',hdmi3:'Off'},'Choosing an input changed UHD color');
    await tap('Picture mode',false);
    await until('picture picker shows the current preset', async () => (await ui()).some(n => n.text === 'Standard'));
    await capture('picture-picker');
    await tap('Movie');
    await until('picture mode selected',() => devices.picture.mode === 'Movie');
  };
  const keyboard = async () => {
    await shell('settings','put','secure','show_ime_with_hard_keyboard','1');
    await reveal('Keyboard',true);
    await type('Keyboard','abc');
    await until('ordered live typing', () => devices.keys.filter(([kind,set]) => kind === 'tv' && set === 0)
      .map(([, ,code]) => code).join(',').includes('97,98,99'));
    await until('keyboard dismissal restores label and releases focus', async () => {
      const nodes = await ui();
      return nodes.some(n => n.text === 'Keyboard') && !nodes.some(n => n.class === 'android.widget.EditText' && n.focused === 'true');
    });
  };
  // Each section starts from the state the ones before it leave behind. A shorter list is for
  // working on one section and can fail where it depends on a skipped one.
  const sections = {
    inputs, handset: checkHandset, keyboard, keys: checkKeys, focus: checkFocus, channels: checkChannels,
    navigation: checkNavigation, soundbar: checkSoundbar, linkedPower: checkLinkedPower,
    fullScreen: checkFullScreen, placement: checkPlacement, apps: checkApps, settings: checkSettings, controls: checkControls,
    players: checkPlayers, home: checkHome, privacy: checkPrivacy, layout: checkLayout, damagedFile: checkDamagedFile,
    moved: checkMovedDevices, samsung: checkSamsung,
  };
  const only = process.env.LUMO_SMOKE_ONLY?.split(',');
  for (const name of only ?? []) assert(name in sections,'Unknown section '+name);
  for (const [name, check] of Object.entries(sections)) {
    if (only && !only.includes(name)) continue;
    console.log('Section',name);
    await check(context);
  }
}
