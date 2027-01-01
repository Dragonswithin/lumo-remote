// Run the local Lumo TV Emulator's actual Samsung phone receiver. The handset talks directly to
// port 8002. The test pipe manages the virtual approval, picks the app behavior and reads state.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createInterface } from 'node:readline';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';

export async function startSamsungLab(checkout) {
  const driver = fileURLToPath(new URL('./samsungLab.py',import.meta.url));
  const child = spawn('python3',['-BEP',driver,checkout],{stdio:['pipe','pipe','inherit']});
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
    assert.equal((await screen()).screen,'Home');
    return {
      port:8002, model:'SAMSUNG-REMOTE', screen, close,
      prompt:screen, pending:async () => (await screen()).pending,
      answer:allow => screen(allow ? 'allow' : 'deny'),
    };
  } catch (error) {
    await close();
    throw error;
  }
}

export async function checkSamsungLab(context,shows,saved) {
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
    const [before] = (await saved()).devices;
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
    const devices = (await saved()).devices;
    assert.equal(devices.length,1);
    assert.equal(devices[0].id,before.id);
    assert(devices[0].auth && devices[0].auth !== before.auth);
    assert.deepEqual(devices[0].samsung_pins,before.samsung_pins);
    await tap('Open TV remote');
    await until('native pin still on this remote',() => shows('Open Internet on TV'));
    await press('TV Home',s => s.screen === 'Home' && s.connected && s.approved === 1);
  }
  console.log('PASS: revoked approval on the handset and Apps requires Allow again and preserves the same TV and pins.');
  await press('TV power · Turn off',s => s.screen === 'Standby' && !s.connected);
  await until('standby on the handset',() => shows('TV power · Turn on'));
  console.log('PASS: all three virtual app modes, the native pin, playback, seeking, Stop and TV standby.');
  await tap('Settings');
  await reveal('Paired devices');
  await tap('Paired devices');
  await tap('Remove from this phone');
  await until('local removal explains the lost buttons',() => shows('removes the app buttons pinned'));
  assert(!await shows('TV settings backups'));
  await tap('Remove');
  await until('no phone pairing left',async () => !(await saved()).devices.length);
  assert.equal((await screen()).approved,1);
  console.log('PASS: removing the remote deletes its local pairing and leaves TV approvals alone.');
}
