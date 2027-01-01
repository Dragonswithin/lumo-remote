// Operate only the disposable Android 17 sender in a private loopback namespace.
// The phone observes its own UI. The TV guest must independently confirm each effect.
// No UI dumps on the host, saved pairings, screenshots, tokens or PINs in reports.
import assert from 'node:assert/strict';
import {execFile,spawnSync} from 'node:child_process';
import {promisify} from 'node:util';
import {join} from 'node:path';
import {readFileSync} from 'node:fs';
import {readFile} from 'node:fs/promises';
import {setTimeout as delay} from 'node:timers/promises';
import {dismissFullScreenTip,waitForSystemApp} from './resilience.mjs';
import {dismissKeyboard} from './navigation.mjs';
import {libraryRecovery} from './libraryRecovery.mjs';

const pkg = 'app.lumoremote';
const serial = 'emulator-5584';
const adb = join(process.env.ANDROID_HOME,'platform-tools/adb');
const exec = promisify(execFile);
const xml = '/data/local/tmp/lumo-guest-window.xml';
const shell = async (...args) => (await exec(adb,['-s',serial,'shell',...args],
  {timeout:20000,maxBuffer:2*1024*1024})).stdout.trim();
const labels = {
  welcome:'Add a TV', nearby:'Allow nearby devices', manual:'Enter IP address', ip:'TV IP address',
  request:'Connect by address', pin:'TV pairing PIN', open:'Open TV remote',
  up:'Up', down:'Down', left:'Left', right:'Right', back:'Back on TV', ok:'OK',
  menu:'Menu', exit:'Exit', louder:'Volume up', quieter:'Volume down',
  inputs:'CURRENT INPUT:', hub:'Lumo Hub', hdmi1:'HDMI-1', hdmi2:'HDMI-2', hdmi5:'HDMI-5',
  pad:'Touchpad', area:'Touchpad area', waiting:'The touchpad works in Lumo Hub and the TV’s menus.',
  keyboard:'Keyboard', typing:'Type on the TV', erase:'Backspace on the TV',
  pause:'Pause', play:'Play', seek:'Playback position', stop:'Stop', player:'Lumo Player',
  shortcuts:'Shortcuts', library:'Player library', grant:'Allow it on the TV', next:'Next track',
  mute:'Mute', home:'TV Home', off:'TV power · Turn off', on:'TV power · Turn on', cancel:'Cancel',
  sampleServer:'Harbor Media', films:'Films', sampleFilm:'Harbor Lights',
  sampleStart:'Play from the start on Living Room TV', busy:'The TV is busy. Try again in a moment.',
  starting:'Starting playback…',
};
let stage = 'isolation';
const byLabel = (nodes,key) => nodes.find(n => n.package === pkg &&
  [n.text,n['content-desc']].some(value => value === labels[key] ||
    key === 'welcome' && value?.startsWith('Add a TV') || key === 'inputs' && value?.startsWith('CURRENT INPUT:')));
const bounds = n => n.bounds.match(/\d+/g).map(Number);
async function touch(node) {
  assert(node?.enabled === 'true');
  const [left,top,right,bottom] = bounds(node);
  assert(right > left && bottom > top);
  await shell('input','tap',String((left+right)>>1),String((top+bottom)>>1));
}

async function ui() {
  // Each read is fresh. Never print device text or forward an exception containing adb output.
  const output = await shell('rm -f '+xml+'; uiautomator dump '+xml+' >/dev/null 2>&1; cat '+xml+
    ' 2>/dev/null; rm -f '+xml);
  if (!output.endsWith('</hierarchy>')) return [];
  const nodes = [...output.matchAll(/<node\b[^>]+>/g)].map(([tag]) =>
    Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([,key,value]) => [key,value])));
  if (await dismissFullScreenTip(nodes,touch) || await waitForSystemApp(nodes,touch)) return [];
  return nodes;
}
const describe = nodes => Object.keys(labels).filter(key => byLabel(nodes,key))
  .map(key => key+(byLabel(nodes,key).enabled === 'true' ? '' : '-disabled')).join(' ');
async function wait(key,find=nodes => byLabel(nodes,key),time=19000) {
  stage = key;
  const until = Date.now()+time;
  let last = [];
  do {
    last = await ui();
    const node = find(last);
    if (node) return node;
    await delay(250);
  } while (Date.now() < until);
  console.error('Phone controls',describe(last));
  throw Error();
}
async function tap(key) {
  assert(Object.hasOwn(labels,key));
  await touch(await wait(key,nodes => {
    const node = byLabel(nodes,key);
    return node?.enabled === 'true' && node;
  }));
}
async function prepare() {
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await wait('welcome',undefined,45000);
  await tap('welcome');
  await tap('nearby');
  const allow = await wait('network permission',nodes => nodes.find(n =>
    n.package?.endsWith('.permissioncontroller') && n['resource-id']?.endsWith(':id/permission_allow_button')));
  await touch(allow);
  await tap('manual');
  await tap('ip');
  await shell('input','text','10.0.2.2');
  await dismissKeyboard(shell);
  await wait('request');
}

async function pair() {
  // The TV side supplies only the throwaway guest's four digits via a private pipe.
  await tap('pin');
  const digits = readFileSync(0,'utf8').trim();
  assert(/^\d{4}$/.test(digits));
  const entry = [...digits].map(x => 'input keyevent KEYCODE_'+x).join('\n');
  const child = spawnSync(adb,['-s',serial,'shell','-T'],{
    input:entry+'\n',stdio:['pipe','ignore','ignore'],timeout:12000,
  });
  assert.equal(child.status,0);
  await delay(1800);
}

async function command(key) {
  stage = 'command';
  switch (key) {
    case 'library-recovery': return libraryRecovery({tap,wait,byLabel,shell});
    case 'prepare': return prepare();
    case 'pair': return pair();
    case 'view': {
      const nodes = await ui();
      const time = nodes.find(n => n.package === pkg && /^\d+:\d\d \/ 3:00$/.test(n.text));
      console.log('Phone controls',describe(nodes),time?.text ?? '');
      return;
    }
    case 'request': await tap(key); return wait('pin');
    case 'phone-back': return shell('input','keyevent','BACK');
    case 'early-ok': {
      // Locate OK after navigation has settled. The fixture holds presentation of ASK
      // until this point. A fresh local marker signals the first displayed frame.
      const node = await wait('ok');
      const marker = join(process.env.TMPDIR,'guest-question-visible');
      const visible = () => readFile(marker,'utf8').catch(() => '');
      assert.equal(await visible(),'');
      console.log('Remote OK ready');
      const end = Date.now()+10000;
      while (Date.now()<end) {
        if ((await visible()).trim() === 'visible') return touch(node);
        await delay(10);
      }
      throw Error();
    }
    case 'scroll': return shell('input','swipe','450','1300','450','550','450');
    case 'dismiss': return dismissKeyboard(shell);
    case 'offline-press': {
      // Resolve the key before loss, then let the controller cut the relay. A fresh UI
      // dump can take longer than the interval before the remote disables its keys.
      const node = await wait('louder');
      console.log('Volume key ready');
      const limit = Date.now()+10000;
      while (Date.now()<limit) {
        if ((await readFile(join(process.env.TMPDIR,'guest-relay.state'),'utf8')).trim() === 'down') {
          return touch(node);
        }
        await delay(50);
      }
      throw Error();
    }
    case 'text':
      await tap('keyboard');
      await wait('typing');
      await shell('input','text','abc');
      return dismissKeyboard(shell);
    case 'move': {
      const [l,t,r,b] = bounds(await wait('area'));
      const x = Math.floor((l+r)/2), y = Math.floor((t+b)/2);
      return shell('input','swipe',String(x),String(y),String(x+Math.floor((r-l)/3)),String(y),'270');
    }
    default:
      if (key.startsWith('wait-') && Object.hasOwn(labels,key.slice(5))) return wait(key.slice(5));
      return tap(key);
  }
}
try {
  assert(process.env.TMPDIR?.startsWith('/var/tmp/'));
  assert.deepEqual(JSON.parse((await exec('ip',['-j','link','show'])).stdout).map(i => i.ifname),['lo']);
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  assert.equal(await shell('getprop','ro.build.version.sdk'),'37');
  assert.equal(await shell('getprop','ro.boot.qemu.avd_name'),'Remote37');
  for (const name of process.argv.slice(2)) {
    await command(name);
    console.log('Phone step',name);
  }
} catch {
  console.error('Phone step failed at',stage);
  process.exitCode = 1;
}
