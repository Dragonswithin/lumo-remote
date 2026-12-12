// Exercises device controls and optional LAN Jellyfin on a read-only AVD with loopback fixtures.
import assert from 'node:assert/strict';
import { spawn, execFile } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';
import { promisify } from 'node:util';
import { setTimeout as delay } from 'node:timers/promises';
import { startAccessPoints } from './accessPoints.mjs';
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
  if (!process.env.LUMO_SMOKE_SCREENSHOTS) return;
  if (text) await until(name+" screen rendered", async () => (await ui()).some(node => node.text === text));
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
  await shell('uiautomator','dump','/data/local/tmp/remote-smoke-window.xml');
  const xml = await shell('cat','/data/local/tmp/remote-smoke-window.xml');
  const nodes = [], ancestors = [];
  for (const [tag] of xml.matchAll(/<node\b[^>]+>|<\/node>/g)) {
    if (tag.startsWith('</')) { ancestors.pop(); continue; }
    const node = Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([,k,v]) => [k,v]));
    // Compose can expose the label as a child of the disabled button.
    if (ancestors.at(-1) === 'false') node.enabled = 'false';
    nodes.push(node);
    if (!tag.endsWith('/>')) ancestors.push(node.enabled);
  }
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
  const node = await until(find, async () => (await ui()).find(n => n.enabled === 'true' &&
    labelMatches(n,find,exact)));
  console.log('Tap',find);
  const [l,t,r,b] = node.bounds.match(/\d+/g).map(Number);
  await shell('input','tap',String((l+r)>>1),String((t+b)>>1));
}
async function checkTvStandby(phoneLabel, tvApp, hasBar) {
  await until('TV controls locked in standby', async () => {
    const nodes = await ui();
    const disabled = ['CURRENT INPUT:',tvApp,'Menu','OK','Back','Home','Keyboard','Backspace on the TV','Play'];
    return disabled.every(label => nodes.some(n => labelMatches(n,label,true) && n.enabled === 'false')) &&
      nodes.some(n => n.text === phoneLabel && n.enabled === 'true') &&
      nodes.some(n => n['content-desc'] === 'Volume up' && n.enabled === String(hasBar)) &&
      nodes.some(n => n['content-desc'] === 'TV power · Turn on' && n.enabled === 'true');
  });
  const key = (await ui()).find(n => n['content-desc'] === 'Menu');
  const [l,t,r,b] = key.bounds.match(/\d+/g).map(Number);
  const before = devices.keys.length;
  await shell('input','tap',String((l+r)>>1),String((t+b)>>1));
  if (hasBar) {
    await tap('Volume up');
    await until('soundbar receives volume in TV standby', () => devices.keys.slice(before)
      .some(([kind,set,code]) => kind === 'bar' && set === 5 && code === 1));
  }
  assert(!devices.keys.slice(before).some(([kind]) => kind === 'tv'), 'Standby controls sent a TV key');
  await tap('Apps');
  // A disabled Material button can expose its text in a separate child. Exercise the actual touch.
  const pin = await until('pinned TV app in standby', async () => (await ui()).find(n => n.text === tvApp));
  const [x,y,right,bottom] = pin.bounds.match(/\d+/g).map(Number);
  assert.equal(pin.enabled, 'false');
  const launches = devices.launched.length;
  await shell('input','tap',String((x+right)>>1),String((y+bottom)>>1));
  const nodes = await ui();
  assert(nodes.some(n => n.text === phoneLabel && n.enabled === 'true'));
  assert(!nodes.some(n => n.text === 'The TV is off. Turn it on first.'), 'Disabled launch reached the backend');
  assert.equal(devices.launched.length, launches);
  await tap('Settings');
  await until('Settings observes standby', async () => (await ui()).some(n => n.text.includes('The TV is off.')));
  devices.setTvPower(true);
  await until('Settings observes wake', async () => !(await ui()).some(n => n.text.includes('The TV is off.')));
  await tap('TV settings');
  await tap('System');
  await until('network wake warning is visible beside Power Mode', async () => {
    const nodes = await ui();
    return nodes.some(n => n.text === 'Power Mode') &&
      nodes.some(n => n.text.includes('Eco Mode can disconnect') && n.text.includes('power button on the TV'));
  });
  devices.setTvPower(null);
  await tap('Go to Remote');
  await until('missing power reply locks the remote even when input reads work', async () => {
    const nodes = await ui();
    return ['Menu','OK','Keyboard','Play',tvApp].every(label =>
      nodes.some(n => labelMatches(n,label,true) && n.enabled === 'false')) &&
      nodes.some(n => n.text === phoneLabel && n.enabled === 'true') &&
      nodes.some(n => n['content-desc'] === 'Volume up' && n.enabled === String(hasBar));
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
    (await ui()).some(n => n['content-desc'] === 'Menu' && n.enabled === 'true'));
  devices.setTvPower(false);
  await tap('TV power · Turn on');
  await until('TV wakes and remote keys return', async () => (await ui()).some(n =>
    n['content-desc'] === 'Menu' && n.enabled === 'true'));
}

async function swipeGroup(direction) {
  const volume = await until('group volume label', async () =>
    (await ui()).find(node => node.text === 'Volume'));
  const [left,top,right,bottom] = volume.bounds.match(/\d+/g).map(Number);
  const midX = (left+right)>>1, midY = (top+bottom)>>1;
  const endX = Math.round(midX * (direction === 'left' ? 0.4 : 1.6));
  await shell('input','swipe',String(midX),String(midY),String(endX),String(midY),'220');
}
// A PIN field submits on its fourth digit, so callers pass dismiss = false: a late BACK would leave setup.
async function type(field, text, append = false, dismiss = true) {
  await tap(field);
  await until(field+' focused', async () => (await ui()).some(n =>
    n.class === 'android.widget.EditText' && n.focused === 'true'));
  if (append) await shell('input','keyevent','KEYCODE_MOVE_END');
  await shell('input','text',text);
  // Dismiss a visible IME without navigating away when a hardware keyboard is active.
  if (dismiss && (await shell('dumpsys','input_method')).includes('mInputShown=true'))
    await shell('input','keyevent','BACK');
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
    if (!apk) devices.saveTestWifi('tv');
  }
  // Keep the interactive radios and their control ports private to this AVD. Other running
  // emulators can continue using their own default Netsim instance.
  const options = interactive ? ['-memory','4096','-netsim-args','--hci-port 0'] : ['-no-window'];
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
    for (const id of [44,12,108,104,67,87,92,...Array.from({length:32},(_,i)=>8000+i)]) {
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
  if (!interactive && Number(await shell('getprop','ro.build.version.sdk')) >= 37)
    await shell('pm','grant',pkg,'android.permission.ACCESS_LOCAL_NETWORK');
  await shell('input','keyevent','KEYCODE_WAKEUP');
  await shell('wm','dismiss-keyguard');
  if (interactive) {
    const { desktopWizard } = await import('./wizard.mjs');
    await desktopWizard({adb, shell, pkg, emulator, devices, identity, sync});
  } else await exerciseApp();
} finally {
  if (emulator && emulator.exitCode === null && emulator.signalCode === null) {
    const stopped = once(emulator,'exit');
    await adb('emu','kill').catch(()=>emulator.kill());
    await stopped;
  }
  devices?.close();
  await rm(temp,{recursive:true,force:true});
}

async function exerciseApp() {
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await tap('Add a TV',false);
  if (apk) {
    await until('automatic TV search completes', async () => (await ui()).some(n =>
      ['No TVs found on your network.', 'Tap your TV.'].includes(n.text)));
    await tap('New TV, or no remote?');
    await until('rear-button guidance before pairing', async () =>
      (await ui()).some(n => n.text.includes('rear INPUT and VOL +')));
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
    await tap('No PIN on the TV?');
    await reveal('Request a new PIN',true);
    assert.deepEqual(devices.pairing, ['/pairing/start']);
    await tap('Request a new PIN');
    await until('replacement PIN request', () => devices.pairing.length >= 3);
    assert.deepEqual(devices.pairing, ['/pairing/start','/pairing/cancel','/pairing/start']);
    await type('TV pairing PIN','0123',false,false); // Four digits submit the PIN.
    await tap(networkNames.home);
    await type('Wi-Fi password',homePassword);
    await tap('Join network');
    await until('update guidance on home Wi-Fi handoff', async () =>
      (await ui()).some(n => n.text.includes('If SmartCast is updating')));
    await until('home network required before saving', async () =>
      (await ui()).some(n => n.text === 'Reconnect your phone to home Wi-Fi, then check the connection.'));
    // Rejoin the emulator Wi-Fi to get a fresh Android Network for the home-side verification.
    await shell('svc','wifi','disable');
    await until('setup Wi-Fi disconnected',async () => !(await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    devices.setPhoneNetwork('home');
    await shell('svc','wifi','enable');
    await until('home Wi-Fi connected',async () => (await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    await tap('Enter the TV’s IP address');
    await type('LAN IP address (optional)','10.0.2.2'); // Automatic checks pick up the address.
  } else {
    await tap('Enter IP address');
    await type('TV IP address','10.0.2.2');
    await tap('Show PIN on TV');
    await type('TV pairing PIN','0123',false,false); // Four digits pair and save the TV.
  }
  await until('three privacy readbacks',async () =>
    (await ui()).some(n => [n.text,n['content-desc']].some(v => v?.includes('3 of 3 controls verified private'))));
  assert.equal(devices.panel().powerMode,'Quick Start', 'Pairing should enable network wake');
  assert.deepEqual(devices.settings,{smart_interactivity:'Off',limit_ad_tracking:'On',ad_replacement:'Off'});
  await tap('Add a soundbar',false);
  await until('automatic soundbar search completes', async () =>
    (await ui()).some(n => n.text === 'No soundbars found on your network.'));
  await tap('New soundbar?');
  await tap('Use Wi-Fi settings instead');
  await reveal('I’m on the soundbar’s Wi-Fi',true);
  await shell('input','keyevent','BACK');
  await tap('Add a soundbar',false);
  await tap('Enter IP address');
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
    return nodes.some(n => labelMatches(n,'Vol +',true)) && nodes.some(n => n.text === 'Test Soundbar Remote');
  });
  await tap('Next remote');
  await swipeGroup('left');
  await tap('Up');
  await tap('OK');
  await until('directional disc select', () => devices.keys.some(([kind,set,code]) => kind === 'tv' && set === 3 && code === 2));
  await until('individual TV navigation',() => devices.keys.some(([kind,set,code]) => kind==='tv' && set===3 && code===8));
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
  await until('TV speaker volume follows the bar', () =>
    devices.tvAudio.volume === Math.round((startLevel + 1) * 50 / 35));
  await tap('Mute');
  await until('both outputs muted with TV speakers on', () =>
    devices.tvAudio.mute === 'On' && devices.barAudio.mute === 'On');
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
    assert.equal(devices.hdmiColor.hdmi1,'On');
    await tap('CURRENT INPUT:');
    await tap('HDMI-2');
    await until('TV input selected',async () => (await ui()).some(n => n.text === 'HDMI-2'));
    await tap('Picture mode',false);
    await until('picture picker shows the current preset', async () => (await ui()).some(n => n.text === 'Standard'));
    await capture('picture-picker');
    await tap('Movie');
    await until('picture mode selected',() => devices.picture.mode === 'Movie');
    await shell('settings','put','secure','show_ime_with_hard_keyboard','1');
    await reveal('Keyboard',true);
    await type('Keyboard','abc');
    await until('ordered live typing', () => devices.keys.filter(([kind,set]) => kind === 'tv' && set === 0)
      .map(([, ,code]) => code).join(',').includes('97,98,99'));
    await until('keyboard dismissal restores label and releases focus', async () => {
      const nodes = await ui();
      return nodes.some(n => n.text === 'Keyboard') && !nodes.some(n => n.class === 'android.widget.EditText' && n.focused === 'true');
    });
    await tap('Apps');
    await capture('apps','On the Remote');
    await reveal('Other',true);
    await tap('Other');
    await until('bottom of catalog',async () => {
      if ((await ui()).some(n => n.text === 'Update app list')) return true;
      await scrollList(true);
      return false;
    },90000);
    await until('scroll from bottom back to pinned apps',async () => {
      if ((await ui()).some(n => n.text === 'On the Remote')) return true;
      await scrollList(false);
      return false;
    },90000);
    await reveal('Add a custom shortcut',true);
    await reveal('TV web page',true);
    const destinations = await ui();
    const bounds = label => destinations.find(n => n.text === label).bounds.match(/\d+/g).map(Number);
    const [,tvTop,,tvBottom] = bounds('TV web page');
    const [,phoneTop,,phoneBottom] = bounds('Phone browser');
    assert.equal(tvTop,phoneTop,'Shortcut destination labels should share one row.');
    assert.equal(tvBottom,phoneBottom,'Phone browser should fit on one line like TV web page.');
    await capture('shortcut-destination');
    await tap('TV web page');
    await reveal('Name',true);
    await type('Name','Cinema');
    await type('Web address','fixture.invalid/player',true);
    await reveal('Add shortcut',true);
    await tap('Add shortcut');
    await until('shortcut saved offline', async () => {
      const nodes = await ui();
      return nodes.some(n => n.text === 'Cinema') && nodes.some(n => n.text === 'Remote') &&
        nodes.some(n => n.text?.includes('https://fixture.invalid/player'));
    });
    await tap('Remote');
    await tap('Cinema');
    await until('pinned TV launch', () => devices.launched.some(p =>
      p.NAME_SPACE === 4 && p.APP_ID === '17' && p.MESSAGE === 'https://fixture.invalid/player'));
    await tap('Apps');
    await reveal('Phone browser',true);
    await tap('Phone browser');
    await reveal('Name',true);
    await type('Name','Requests');
    await type('Web address','requests.invalid/watchlist',true);
    await reveal('Add shortcut',true);
    await tap('Add shortcut');
    const phoneUrl = 'https://requests.invalid/watchlist';
    const phoneLabel = 'Requests ↗';
    const launchesBeforePhone = devices.launched.length;
    async function openPhoneLink() {
      await tap(phoneLabel);
      const browser = await until('phone browser received the saved shortcut URL', async () => {
        const tasks = await shell('dumpsys','activity','activities');
        const resumed = tasks.split('\n').find(line => line.includes('topResumedActivity='));
        const external = resumed?.match(/ u\d+ ([\w.]+)\//)?.[1];
        return external && external !== pkg && tasks.split('\n').some(line =>
          line.includes('act=android.intent.action.VIEW') && line.includes('android.intent.category.BROWSABLE') &&
          line.includes('dat='+phoneUrl+' ')) && external;
      });
      // A fresh emulator browser can dispatch a first-run activity after the VIEW intent.
      await shell('am','force-stop',browser);
      await shell('am','start','-W','-a',pkg+'.shortcut.apps','-n',pkg+'/.MainActivity');
    }
    devices.setTvPower(false);
    await tap('Remote');
    await until('TV in standby', async () => (await ui()).some(n => n['content-desc'] === 'TV power · Turn on'));
    await checkTvStandby(phoneLabel,'Cinema',true);
    devices.setTvPower(false);
    await until('TV is back in standby', async () => (await ui()).some(n => n['content-desc'] === 'TV power · Turn on'));
    await openPhoneLink();
    await tap('Apps');
    await openPhoneLink();
    assert.equal(devices.launched.length,launchesBeforePhone,'Phone links must never launch on the TV.');
    devices.setTvPower(true);
    console.log('PASS: pinned phone web shortcut shows an arrow and opens the browser from Remote and Apps with TV off.');
    await tap('Settings');
    await capture('settings','EVERYDAY');
    await tap('TV settings');
    await tap('System');
    await tap('Mobile Devices');
    await until('TV roster identifies the local pairing',async () => {
      const nodes = await ui();
      return ['This phone','Lumo Remote','Tablet'].every(label => nodes.some(n => n.text === label));
    });
    await capture('mobile-devices');
    await tap('Settings');
    await tap('Picture');
    await capture('picture','Brightness &amp; contrast');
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
    await tap('Apps');
    async function openJellyfin() {
      await reveal('Streaming services',true);
      await tap('Streaming services');
      await reveal('Jellyfin',true);
      await tap('Jellyfin');
    }
    await openJellyfin();
    await reveal('Test connection',true);
    await tap('Test connection');
    await reveal('Jellyfin address');
    await shell('input','keyevent','BACK');
    await openJellyfin();
    const serverUrl = 'http://10.0.2.2:' + devices.jellyfinPort;
    const player = 'https://player.example.test/web/smartcast-remote.html';
    async function fillServer(name, page, api, key) {
      await type('Shortcut name',name,true);
      await reveal('TV player URL',true);
      await type('TV player URL',page);
      await reveal('API server address',true);
      await type('API server address',api);
      await reveal('API key',true);
      await type('API key',key);
    }
    await fillServer('One',player,serverUrl,devices.jellyfinKey);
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
    await tap('Save');
    await openJellyfin();
    await until('TV received the first player URL', () => devices.launched.some(p => p.MESSAGE === player));
    await tap('Remote');
    await tap('Apps');
    await reveal('Edit JellyfinOne',true);
    assert(!(await ui()).some(n => n.text === 'Add Jellyfin server'), 'Add server belongs in the editor.');
    await tap('Edit JellyfinOne');
    await reveal('Add Jellyfin server',true);
    await tap('Add Jellyfin server');
    const playerTwo = 'https://another.example.test/web/';
    await fillServer('Two',playerTwo,serverUrl+'/second',devices.secondKey);
    await reveal('Save',true);
    await tap('Save');
    await openJellyfin();
    assert(!(await ui()).some(n => n.text === 'Add Jellyfin server'), 'The server chooser is for launching saved servers.');
    await tap('JellyfinTwo');
    await until('TV received the second player URL', () => devices.launched.some(p => p.MESSAGE === playerTwo));
    await tap('Remote');
    await until('playback came from the selected server', () => devices.secondSessionRequests.includes(true));
    await reveal('Second server movie',true);
    await reveal('Pause',true);
    await tap('Pause');
    await until('pause sent to the displayed session on the second server',devices.isPaused);
    assert(!devices.sessionRequests.includes(false) && !devices.secondSessionRequests.includes(false),
      'Each API endpoint must receive only its own credential.');
    await tap('Apps');
    await reveal('Edit JellyfinTwo',true);
    await tap('Edit JellyfinTwo');
    await reveal(playerTwo,true);
    await reveal(serverUrl+'/second',true);
    await reveal('Leave blank to keep');
    assert(!(await ui()).some(node => node.text?.includes(devices.secondKey)), 'Saved API key must stay masked.');
    await reveal('Save',true);
    await tap('Save');
    await tap('Settings');
    await reveal('Background controls');
    await tap('Background controls',false);
    await until('background controls default off', async () => {
      const switches = (await ui()).filter(n => n.checkable === 'true');
      return switches.length === 1 && switches[0].checked === 'false';
    });
    await tap('Use SmartCast Home');
    await type('Search TV apps','44');
    await tap('Example app 44');
    devices.showSmartCastHome();
    await until('Home opened a catalog app', () => devices.launched.some(p => p.NAME_SPACE === 5 && p.APP_ID === '44'));
    await shell('input','keyevent','BACK');
    console.log('PASS: native privacy changes and readback, two Jellyfin profiles, separate API and TV URLs, scoped credentials and catalog Home replacement.');
  }
}
