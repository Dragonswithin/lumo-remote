// Run the local Lumo TV Emulator's actual Samsung phone receiver. The handset talks directly to
// port 8002. The test pipe manages the virtual approval, picks the app behavior and reads state.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { createInterface } from 'node:readline';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { expectSamsungWake } from './samsungNetwork.mjs';
import { switchState } from './resilience.mjs';

const driver = fileURLToPath(new URL('./samsungLab.py',import.meta.url));
const localReply = '--reply';

export function samsungModels(checkout, selection) {
  const file = process.env.LUMO_SMOKE_SAMSUNG_REPLY;
  if (!selection && !file) return [];
  assert(checkout,'Select a Lumo TV Emulator checkout to test model profiles.');
  if (file) {
    assert(!selection,'Choose a Samsung reply file or built-in profiles.');
    return [localReply];
  }
  const available = JSON.parse(execFileSync('python3',['-BEP',driver,checkout,'--models'],{encoding:'utf8'}));
  const selected = selection === 'all' ? available : selection.split(',');
  assert(selected.length && new Set(selected).size === selected.length,'Expected unique Samsung model codes.');
  for (const model of selected) assert(available.includes(model),'Unknown Samsung profile '+model);
  return selected;
}

export async function startSamsungLab(checkout, model) {
  const args = ['-BEP',driver,checkout];
  if (model) args.push(model);
  const child = spawn('python3',args,{stdio:['pipe','pipe','inherit']});
  const done = new Promise(resolve => child.once('close',resolve));
  const lines = createInterface({input:child.stdout})[Symbol.asyncIterator]();
  const close = async () => {
    child.stdin.end();
    const limit = setTimeout(() => child.kill('SIGKILL'),5000);
    try { await done; } finally { clearTimeout(limit); }
  };
  const screen = async (action = 'status') => {
    const limit = setTimeout(() => child.kill('SIGKILL'),15000);
    try {
      await new Promise((resolve,reject) =>
        child.stdin.write(action+'\n',error => error ? reject(error) : resolve()));
      const reply = await lines.next();
      assert(!reply.done,'The Samsung lab exited before answering '+action);
      return JSON.parse(reply.value);
    } finally {
      clearTimeout(limit);
    }
  };
  try {
    await once(child,'spawn');
    const initial = await screen();
    assert.equal(initial.screen,'Home');
    if (model === localReply) assert(initial.profile?.model,'A local reply must identify a Samsung model.');
    else if (model) assert.equal(initial.profile.model,model);
    return {
      port:8002, model:initial.profile?.model ?? 'SAMSUNG-REMOTE', profile:initial.profile, screen, close,
      prompt:screen, pending:async () => (await screen()).pending,
      answer:allow => screen(allow ? 'allow' : 'deny'),
    };
  } catch (error) {
    await close();
    throw error;
  }
}

/** An owner can correct or remove a wake address without changing the network identity of the TV. */
async function enterWakeAddress({tap,type,until,goRemote,capture,ui,labelMatches},shows,mac) {
  const automatic = async enabled => (await ui()).some(n =>
    labelMatches(n,'Turn on when Lumo opens',true) && n.enabled === String(enabled));
  const write = async (button,value) => {
    await type('MAC address',value.replaceAll(':',''));
    await tap(button);
    await until('wake address controls',() => shows('Forget wake address'));
    await until('automatic wake available after saving',() => automatic(true));
    const nodes = await ui();
    assert.equal(switchState(nodes,'Allow network wake'),'true');
    assert.equal(switchState(nodes,'Turn on when Lumo opens'),'false');
  };
  await capture('samsung-wake-address','MAC address');
  await until('automatic wake disabled without an address',() => automatic(false));
  assert(await shows('Add this TV’s MAC address'));
  await write('Save and allow wake',mac);
  await tap('Forget wake address');
  await until('the manual address is removed',() => shows('Save and allow wake'));
  await until('automatic wake disabled after forgetting the address',() => automatic(false));
  await write('Save and allow wake','02:00:5e:10:00:fe');
  await write('Replace and allow wake',mac);
  await goRemote();
}

/** A TV-supplied address can identify the TV without giving it permission to broadcast. */
export async function allowNetworkWake({tap,ui,until,labelMatches},shows) {
  const automatic = async enabled => (await ui()).some(n =>
    labelMatches(n,'Turn on when Lumo opens',true) && n.enabled === String(enabled));
  await until('a network wake decision',() => shows('Other devices on your home network can read it'));
  assert(await automatic(false),'Automatic power requires permission to broadcast');
  for (const allowed of [true,false,true]) {
    await tap('Allow network wake');
    await until('automatic wake follows the permission',() => automatic(allowed));
  }
}

/** Every model starts with its own certificate, no phone pairing and the bench's actual discovery reply. */
export async function checkSamsungProfile(context,shows) {
  const {samsung:{profile,screen},tap,until,capture} = context;
  const initial = await screen();
  assert.equal(initial.approved,1);
  await tap('Volume up');
  await until('saved approval and volume key',async () => {
    const s = await screen();
    return s.connected && s.approved === 1 && s.volume === initial.volume+1;
  });
  await tap('Source');
  await until('the input picker',async () => (await screen()).screen === 'Source');
  await screen('list');
  await tap('Apps');
  await tap('Open YouTube on TV');
  await until('the virtual TV opens the app',async () => (await screen()).screen === 'YouTube');
  await tap('Back to Remote');
  const choice = 'TV power · Choose power action';
  const power = profile.power ? 'TV power · Turn off' : choice;
  const mac = profile.mac ?? '02:00:5e:10:00:ff';
  const enterAddress = () => enterWakeAddress(context,shows,mac);
  if (profile.mac) {
    await context.hold(power);
    await allowNetworkWake(context,shows);
    await context.goRemote();
  }
  await tap(power);
  if (!profile.power) {
    if (!profile.mac) {
      await tap('Set up wake');
      await enterAddress();
      await tap(choice);
    }
    await until('a choice instead of an assumed power state',() => shows('Try power on'));
    await capture('samsung-power-choice');
    assert.equal((await screen()).screen,'YouTube','Opening the choice must not toggle the TV');
    await tap('Turn off');
  }
  await until('the TV enters standby',async () => (await screen()).screen === 'Standby');
  if (profile.power && !profile.mac) {
    await tap('TV power · Set up wake');
    await enterAddress();
  }
  await expectSamsungWake(context,mac,async () => {
    if (profile.power) await tap('TV power · Turn on');
    else {
      await tap(choice);
      await tap('Try power on');
    }
  });
  // No wake receiver in this lab. A second toggle must never be used as a substitute.
  assert.equal((await screen()).screen,'Standby');
  console.log('PASS: Samsung profile',profile.model,'paired, reconnected, volume, source, app, standby and wake packet.',
    profile.power ? 'Reported power.' : 'Power choice.',profile.mac ? 'TV address.' : 'Entered address.');
}

export async function checkSamsungLab(context,shows,stamp) {
  const {samsung:{screen}, tap, until, shell, type, capture, ui, labelMatches, center, reveal} = context;
  const expect = async (description,predicate) => until('Samsung lab '+description,async () => {
    const state = await screen();
    return predicate(state) && state;
  });
  const press = async (label,predicate) => {
    await tap(label);
    await expect(label,predicate);
  };
  const initial = await screen();
  assert.equal(initial.screen,'Home');
  assert.equal(initial.approved,1);
  await press('TV Home',s => s.screen === 'Home' && s.connected && s.approved === 1);
  await press('Right',s => s.focus === 'Search');
  await press('OK',s => s.screen === 'Search' && s.editing);
  await reveal('Keyboard',true);
  await type('Keyboard','test',false,false);
  await expect('typed field',s => s.characters === 4 && s.editing);
  await shell('input','keyevent','DEL');
  await expect('backspace',s => s.characters === 3 && s.editing);
  await shell('input','keyevent','ENTER');
  await expect('Done',s => s.characters === 3 && !s.editing);
  console.log('PASS: Lumo TV Emulator remembered the approval, opened Search, edited the field and ended input.');

  await press('Volume up',s => s.volume === initial.volume+1);
  await press('Volume down',s => s.volume === initial.volume);
  await press('Mute',s => s.muted);
  const button = (await ui()).find(n => labelMatches(n,'Volume up',true));
  const [x,y] = center(button);
  const timeout = Number(await shell('settings','get','secure','long_press_timeout')) || 500;
  await shell('input','swipe',x,y,x,y,String(timeout+1200));
  const released = await expect('repeat and release',s => s.volume > initial.volume+1 && !s.muted && !s.held);
  await delay(600);
  assert.equal((await screen()).volume,released.volume,'The TV kept repeating after release');
  await press('Source',s => s.screen === 'Source');
  await press('Down',s => s.focus === 'HDMI 1');
  await press('OK',s => s.screen === 'HDMI 1');
  await press('Tools',s => s.screen === 'Tools');
  await press('Guide',s => s.screen === 'Guide');
  await press('Right',s => s.focus === 'Ch '+(initial.channel+1));
  await press('OK',s => s.screen === 'Live TV' && s.channel === initial.channel+1);
  console.log('PASS: virtual volume repeated only while held. Source, Tools, Guide and tuning changed the TV screen.');

  const open = async (behavior,name,pin = false) => {
    await screen(behavior);
    await tap('Apps');
    const note = 'Lumo lists the common apps it knows';
    await until('app list for '+behavior,async () =>
      await shows('Open '+name+' on TV') && (await shows(note)) === (behavior !== 'list'));
    if (pin) {
      await tap('Pin '+name+' to Remote');
      await until('pin saved',() => shows('Unpin '+name));
    }
    await press('Open '+name+' on TV',s => s.screen === name);
    await until('launch confirmed',async () => !await shows('Opening '+name));
    assert(!await shows('confirm that the TV opened'));
    await tap('Back to Remote');
  };
  await open('list','Internet',true);
  await open('https','YouTube');
  await press('Play',s => s.playing);
  await press('Fast forward',s => s.position === 10);
  await press('Pause',s => !s.playing && s.position === 10);
  await press('Rewind',s => s.position === 0);
  await press('Play',s => s.playing);
  await press('Stop',s => !s.playing && s.position === 0);
  await open('channel','Jellyfin');
  await reveal('Open Internet on TV');
  await press('Open Internet on TV',s => s.screen === 'Internet');
  await until('pin launch confirmed before revoking approval',() => shows('Open Internet on TV'));
  assert(!await shows('confirm that the TV opened'));
  await capture('samsung-lab-remote');
  const repair = 'Pair this device again to restore access.';
  for (const action of ['TV Home','Apps']) {
    const before = await stamp();
    const forgotten = await screen('forget');
    assert(!forgotten.connected && !forgotten.approved);
    await tap(action);
    await until('a rejected token offers pairing again',() => shows(repair));
    assert(!await shows('Open Internet on TV'));
    assert.equal((await screen()).screen,forgotten.screen,'An unapproved command reached the TV');
    await tap(repair);
    await expect('a fresh approval is required',s => s.pending && !s.approved);
    assert(await shows('Waiting for Allow on the TV'));
    await screen('allow');
    await until('renewed pairing saved',() => shows('Open TV remote'));
    assert.notEqual(await stamp(),before,'Re-pairing must save the new approval');
    await tap('Open TV remote');
    await until('native pin still on this remote',() => shows('Open Internet on TV'));
    await press('TV Home',s => s.screen === 'Home' && s.connected && s.approved === 1);
  }
  console.log('PASS: revoked approval on the handset and Apps requires Allow again and preserves the same TV and pins.');
  await press('TV power · Turn off',s => s.screen === 'Standby' && !s.connected);
  await until('standby without wake permission',() => shows('TV power · Set up wake'));
  await tap('TV power · Set up wake');
  await allowNetworkWake(context,shows);
  await context.goRemote();
  await until('standby on the handset',() => shows('TV power · Turn on'));
  console.log('PASS: all three virtual app modes, the native pin, playback, seeking, Stop and TV standby.');
  await tap('Settings');
  await reveal('Paired devices');
  await tap('Paired devices');
  await tap('Remove from this phone');
  await until('local removal explains the lost buttons',() => shows('removes the app buttons pinned'));
  assert(!await shows('TV settings backups'));
  await tap('Remove');
  await until('no phone pairing left',async () => await shows('Add a TV') && !(await shows('Remove from this phone')));
  assert.equal((await screen()).approved,1);
  console.log('PASS: removing the remote deletes its local pairing and leaves TV approvals alone.');
}
