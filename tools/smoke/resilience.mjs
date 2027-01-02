// Exercises permission loss, slow replies, adaptive controls, window display options and saved state.
// Only the smoke runner's network-isolated read-only AVD is modified.
import assert from 'node:assert/strict';
import {
  checkLandscape, checkPad, dismissKeyboard, guideInstruction, hasPlayback, tvPlaybackKeys
} from './navigation.mjs';
import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const localNetwork = 'android.permission.ACCESS_LOCAL_NETWORK';

export async function checkAccess({shell, pkg, tap, touch, capture, ui, until, api}) {
  if (api < 37) {
    // Android before 17 has no Nearby devices permission. Setup must search without asking.
    await until('search without a permission request', async () => (await ui()).some(n =>
      ['No TVs found on your network.', 'Tap your TV.'].includes(n.text)));
    assert(!(await ui()).some(n => ['Allow nearby devices','Open app settings'].includes(n.text)));
    console.log('PASS: no Nearby devices request before Android 17.');
    return;
  }
  for (let i = 0; i < 2; i++) {
    await tap('Allow nearby devices');
    await tap('Don’t allow');
    // Android can ignore a tap while the permission dialog is sliding into place on a cold boot.
    // Retry only on the system's visible Deny button, and verify each return to the expected app screen.
    const next = i === 0 ? 'Allow nearby devices' : 'Open app settings';
    await until('return to '+next,async () => {
      const nodes = await ui();
      const deny = nodes.find(n => n.package?.endsWith('.permissioncontroller') &&
        n.text === 'Don’t allow' && n.enabled === 'true');
      if (deny) await touch(deny);
      return !deny && nodes.some(n => n.package === pkg && n.text === next);
    },60000);
  }
  await capture('access-help','Open app settings');
  await tap('Open app settings');
  await until('app permissions', async () => (await ui()).some(n =>
    n.package === 'com.android.settings' && n.text === 'Permissions'));
  await shell('input','keyevent','BACK');
  await tap('Open app settings');
  await until('app settings reopened', async () => (await ui()).some(n => n.package === 'com.android.settings'));
  await shell('pm','grant',pkg,localNetwork);
  await shell('input','keyevent','BACK');
  console.log('PASS: denied twice, returned without granting, then granted from app settings.');
}

async function timedKeys({devices, shell}, name, command, expected, hold) {
  const count = devices.keys.length;
  const elapsed = [];
  const start = performance.now();
  const receipt = (async () => {
    while (elapsed.length < expected.length) {
      const ms = Math.round(performance.now()-start);
      assert(ms < 2000, name+' blocked the key queue.');
      while (count + elapsed.length < devices.keys.length) elapsed.push(ms);
      await delay(5);
    }
  })();
  await Promise.all([shell(command),receipt]);
  assert.deepEqual(devices.keys.slice(count),expected);
  assert(hold.waiting, 'Slow response must still be outstanding when keys arrive');
  console.log('PASS: %s — key arrivals in ms from ADB input start: %s.', name, elapsed.join(', '));
}

async function duringReply(context, kind, path, trigger, check) {
  const gate = context.devices.holdReply(kind,path);
  try {
    await trigger();
    await context.until('held '+path, () => gate.waiting, 12000);
    await check(gate);
  } finally { gate.release(); }
}

// Release the very last read as soon as the launcher has focus. Waiting for onStop would
// miss adjustments that slip through during the transition away from Lumo.
export async function checkSyncPause(context) {
  const {devices, shell, pkg, until} = context;
  const target = devices.tvAudio.volume;
  const count = devices.keys.length;
  assert(target > 0);
  await duringReply(context, 'tv', '/menu_native/dynamic/tv_settings/audio/volume',
    () => { devices.tvAudio.volume = 0; },
    async gate => {
      await shell('input','keyevent','KEYCODE_HOME');
      await until('launcher during volume sync', async () =>
        /mCurrentFocus=Window[^\n]+launcher/i.test(await shell('dumpsys','window','displays')));
      assert(gate.waiting);
    });
  await delay(2200);
  assert.equal(devices.keys.length,count,'A sync key arrived after phone Home');
  assert.equal(devices.tvAudio.volume,0);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await until('sync resumes with the activity', () => devices.tvAudio.volume === target);
  console.log('PASS: phone Home cancels a pending volume adjustment and reopening resumes sync.');
}

export async function checkHandset({devices, ui, tap, until, shell, pkg, capture}) {
  const readings = async (input, mode, timer) => {
    const nodes = await ui();
    return nodes.some(n => n.text === input) &&
      nodes.some(n => n['content-desc'] === 'Picture mode · '+mode) &&
      nodes.some(n => n['content-desc'] === 'Sleep timer · '+timer);
  };
  await until('initial handset readings', () => readings('HDMI-2','Movie','Off'));
  devices.picture.mode = 'Game';
  devices.timers.sleep_timer = '30 minutes';
  devices.selectSource('HDMI-1');
  await until('external source and settings', () => readings('HDMI-1','Game','30 minutes'), 12000);
  devices.picture.mode = 'Movie';
  devices.timers.sleep_timer = 'Off';
  await until('external settings on the same source', () => readings('HDMI-1','Movie','Off'));
  devices.selectSource('HDMI-2');
  await until('original source', () => readings('HDMI-2','Movie','Off'));
  console.log('PASS: handset picture mode and sleep timer track external changes.');

  async function screen(off) {
    const label = off ? 'Screen on' : 'Screen off';
    const rows = await until(label,async () => {
      const nodes = await ui();
      return nodes.some(n => n['content-desc'] === label && n.enabled === 'true') && nodes;
    });
    // Compose can expose the label in a child of the checkable switch.
    const bounds = rows.find(n => n['content-desc'] === label).bounds;
    const key = rows.find(n => n.bounds === bounds && n.checkable === 'true');
    assert(key,'The screen button must expose its switch state');
    assert.equal(key.checked,String(!off));
    assert.equal(key['long-clickable'],'false');
    assert(!rows.some(n => /Screen off requested|Tap Exit to restore/i.test(n.text)));
    return key.bounds;
  }
  const bounds = await screen(false);
  const before = devices.screenOffRequests;
  await tap('Screen off');
  assert.equal(await screen(true),bounds);
  await capture('screen-off');
  await tap('Settings');
  await tap('Back to Remote');
  await capture('screen-after-settings','Screen on');
  await shell('input','keyevent','KEYCODE_HOME');
  await until('phone launcher', async () =>
    /mCurrentFocus=Window[^\n]+launcher/i.test(await shell('dumpsys','window','displays')));
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  assert.equal(await screen(true),bounds);
  await shell('am','force-stop',pkg);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  assert.equal(await screen(true),bounds);
  await capture('screen-after-restart');
  const start = devices.keys.length;
  await tap('Screen on');
  await until('restore key', () => devices.keys.length > start);
  assert.deepEqual(devices.keys.slice(start), [['tv',9,0]]);
  assert.equal(devices.screenOffRequests,before+1);
  assert.equal(await screen(false),bounds);
  await capture('screen-restored');
  console.log('PASS: screen toggle survives Settings, phone Home and a cold start, then sends one restore key.');
}

export async function checkKeys(context) {
  const {devices, shell, ui, tap, until, center, labelMatches, capture} = context;
  const right = ['tv',3,7];
  const coords = (nodes,label) => {
    const node = nodes.find(n => n.enabled === 'true' && labelMatches(n,label,true));
    assert(node,'Missing '+label);
    return 'input tap '+center(node).join(' ');
  };
  const nodes = await ui();
  const arrow = coords(nodes,'Right');
  const keyboard = coords(nodes,'Keyboard');
  // Reproduce the network contention with the real Android HTTPS transport and an active socket.
  await duringReply(context,'tv','/menu_native/dynamic/tv_settings/devices/current_input',() => {}, async gate => {
    await timedKeys(context,'current input read',[arrow,arrow,arrow].join('; '),[right,right,right],gate);
    await shell(keyboard);
    await delay(400);
    await timedKeys(context,'live typing during status read','input text xyz',
      [['tv',0,120],['tv',0,121],['tv',0,122]],gate);
  });
  await dismissKeyboard(shell);
  await capture('keys-responsive','Keyboard');
  // Some TVs still report the last SmartCast app through /app/current after switching to HDMI.
  const pinned = 'Open YouTube on TV';
  await tap(pinned);
  await until('active SmartCast app',async () => devices.panel().source === 'SmartCast' &&
    (await ui()).some(n => n.text === 'Example app 44'));
  devices.press('tv','input');
  await until('HDMI after SmartCast',async () => (await ui()).some(n => n.text === 'HDMI-1'));
  const launches = devices.launched.length;
  const launch = coords(await ui(),pinned);
  devices.ignoreNextLaunch();
  await duringReply(context,'tv','/app/launch',() => shell(launch+'; '+launch), async gate => {
    await timedKeys(context,'launch reply',arrow,[right],gate);
    await capture('launching');
  });
  await until('unconfirmed launch result', async () => (await ui()).some(n => n.text.includes('Couldn’t confirm that')));
  assert.equal(devices.panel().source,'HDMI-1','The TV should have ignored the launch');
  assert.equal(devices.launched.length, launches+1, 'Repeated tap sent two launches');
  await capture('unconfirmed');
  await tap('Previous remote');
  await capture('group-ready','Power on all');
  const group = await ui();
  const command = coords(group,'Power on all');
  const next = coords(group,'Next remote');
  await duringReply(context,'bar','/key_command/',() => shell(command),async gate => {
    await shell(next);
    await until('TV after group', async () => (await ui()).some(n =>
      n.enabled === 'true' && labelMatches(n,'Right',true)));
    await timedKeys(context,'slow group member',arrow,[right],gate);
  });
  await tap('Previous remote');
  devices.setLink('bar','ethernet',false);
  try {
    await tap('Power on all');
    await until('group reports partial result', async () => (await ui()).some(n => n.text.includes('1 of 2')));
    await capture('group-partial');
  } finally { devices.setLink('bar','ethernet',true); }
  await tap('Next remote');
}

// Use only fixture credentials. Reselecting the same network or rotating keeps the entry in memory.
export async function checkWifiRetry({tap,type,until,ui,shell,capture,devices}, network) {
  const password = n => n.class === 'android.widget.EditText' && n.password === 'true';
  const wrong = 'incorrect';
  await tap(network);
  await type('Wi-Fi password',wrong);
  await tap(network);
  const retained = async () => {
    const nodes = await ui();
    assert(!JSON.stringify(nodes).includes(wrong),'Wi-Fi password exposed to accessibility');
    return nodes.some(n => password(n) && n.text.length === wrong.length);
  };
  await until('same network preserves password',retained);
  try {
    await shell('wm','user-rotation','lock','1');
    await delay(1200);
    await until('draft after rotation',retained);
  } finally {
    await shell('wm','user-rotation','lock','0');
  }
  await until('password in portrait',retained);
  await tap('Join network');
  await until('refocus empty password after rejection',async () =>
    (await ui()).some(n => password(n) && n.focused === 'true' && !n.text));
  assert.equal(devices.panel().links.tv.savedSsid,'');
  await dismissKeyboard(shell);
  await capture('wifi-retry','Enter the password again to retry.');
  console.log('PASS: a masked entry survives reselect and rotation, then clears and refocuses on rejection.');
}

export async function checkFocus(context) {
  const {shell,ui,tap,devices,capture,until,labelMatches,center} = context;
  await until('HDMI without playback',async () => {
    const rows = await ui();
    return rows.some(n => n.text === 'HDMI-1') && !hasPlayback(rows);
  });
  devices.showSmartCastHome();
  await capture('smartcast-controls','Rewind');
  await checkLandscape(context,'SmartCast');
  const original = await shell('settings','get','secure','show_ime_with_hard_keyboard');
  const count = devices.keys.length;
  try {
    await shell('settings','put','secure','show_ime_with_hard_keyboard','0');
    await tap('Keyboard');
    // Wait for the input connection and any post-rotation IME animation before sending Tab.
    await until('keyboard acquired focus',async () => (await ui()).some(n =>
      n.class === 'android.widget.EditText' && n.focused === 'true'));
    await delay(400);
    // Use Android's actual focus traversal, including hardware keyboard activation.
    for (const label of ['Backspace on the TV', ...tvPlaybackKeys]) {
      await shell('input','keyevent','KEYCODE_TAB');
      const target = (await ui()).find(n => n.focused === 'true');
      assert(target && labelMatches(target,label,true),'Tab did not reach '+label);
      if (label === 'Rewind') await capture('keyboard-focus');
      if (tvPlaybackKeys.includes(label)) await shell('input','keyevent','KEYCODE_ENTER');
    }
    await until('keyboard playback keys',() => devices.keys.length >= count+4);
    assert.deepEqual(devices.keys.slice(count), [['tv',2,1],['tv',2,3],['tv',4,0],['tv',2,0]]);
    await tap('Play');
    await tap('Pause');
    await tap('Play');
    await tap('Stop (sends Back on TV)');
    await until('Stop restores Play',async () => (await ui()).some(n => n['content-desc'] === 'Play'));
    assert.deepEqual(devices.keys.slice(count+4), [['tv',2,3],['tv',2,2],['tv',2,3],['tv',4,0]]);
    await tap('Open YouTube on TV');
    await capture('seek-app','Example app 44');
    const forward = ['tv',2,0], rewind = ['tv',2,1], play = ['tv',2,3], pause = ['tv',2,2];
    const start = devices.keys.length;
    await tap('Fast forward');
    await tap('Play');
    await tap('Rewind');
    await tap('Pause');
    await tap('Rewind');
    await capture('seek-paused','Play');
    assert.deepEqual(devices.keys.slice(start),[forward,play,rewind,pause,rewind]);
    await tap('Open Prime Video on TV');
    await capture('seek-second-app','Example app 33');
    const longPress = Number(await shell('settings','get','secure','long_press_timeout')) || 500;
    const holdKey = async label => {
      const [x,y] = center((await ui()).find(n => n['content-desc'] === label));
      await shell('input','swipe',x,y,x,y,String(longPress + 1650));
    };
    const held = devices.keys.length;
    await holdKey('Fast forward');
    const released = devices.keys.length;
    assert(released >= held+2,'Holding Fast forward did not repeat');
    await delay(700);
    assert.deepEqual(devices.keys.slice(held),Array(released-held).fill(forward));
    await duringReply(context,'tv','/key_command/',() => holdKey('Rewind'),async () => {
      assert.deepEqual(devices.keys.slice(released),[rewind]);
    });
    await delay(700);
    assert.deepEqual(devices.keys.slice(released),[rewind],'Late command after releasing Rewind');
    await capture('seek-released','Play');
    devices.press('tv','input');
    await capture('no-hdmi-playback','HDMI-1');
    assert(!hasPlayback(await ui()));
    console.log('PASS: SmartCast tap, hold, slow reply, keyboard and HDMI exit without automatic Play.');
  } finally {
    if (original === 'null') await shell('settings','delete','secure','show_ime_with_hard_keyboard');
    else await shell('settings','put','secure','show_ime_with_hard_keyboard',original);
  }
}

// Match a preference to its enclosing switch even if another checked switch is on screen.
export function switchState(nodes, label) {
  const text = nodes.find(n => n.text === label);
  if (!text) return undefined;
  const [x,y] = text.bounds.match(/\d+/g).map(Number);
  return nodes.find(n => {
    if (n.checkable !== 'true') return false;
    const [l,t,r,b] = n.bounds.match(/\d+/g).map(Number);
    return l <= x && x < r && t <= y && y < b;
  })?.checked;
}

export async function checkChannels(context) {
  const {shell, ui, tap, until, capture, devices, labelMatches, pkg, reveal, goRemote} = context;
  const keys = ['Channel up', 'Channel down', 'Number pad'];
  const visible = (nodes, enabled) => keys.every(label =>
    nodes.some(n => labelMatches(n,label,true) && n.enabled === String(enabled)));
  const toggle = 'Show channel controls';
  const switchTo = async value => {
    await openAppearance(context);
    await reveal(toggle,true);
    if (value) await capture('channel-option',toggle);
    await tap(toggle);
    await until('channel preference saved', async () => switchState(await ui(),toggle) === String(value));
    await goRemote();
  };
  await capture('remote-default','TV power · Turn off');
  const remote = await ui();
  checkPad(remote,labelMatches);
  assert(!remote.some(n => labelMatches(n,'Number pad',true)));
  await switchTo(true);
  await until('channel buttons', async () => visible(await ui(),true));
  await tap('CURRENT INPUT:');
  await tap('Antenna');
  await until('tuner input', async () => devices.panel().channel === '5-1' &&
    (await ui()).some(n => n.text === 'Antenna'));
  await capture('channels');
  assert(!hasPlayback(await ui()), 'Playback visible on the antenna input.');
  const before = devices.keys.length;
  await tap('Channel up');
  await until('next channel', () => devices.panel().channel === '7-1');
  await tap('Channel down');
  await until('previous station in the list', () => devices.panel().channel === '5-1');
  await tap('Number pad');
  await capture('number-pad','Previous channel');
  const pad = await ui();
  for (const digit of '0123456789') assert.equal(pad.filter(n => n.text === digit).length,1);
  const commands = pad.filter(n => n.clickable === 'true' && n.enabled === 'true');
  assert(commands.length >= 14,'Missing channel pad actions');
  const density = Number((await shell('wm','density')).match(/\d+/g).at(-1))/160;
  for (const action of commands) {
    const [l,t,r,b] = action.bounds.match(/\d+/g).map(Number);
    assert(Math.min(r-l,b-t) >= 48*density,'A channel pad action is smaller than 48 dp.');
  }
  for (const k of ['7','Dash for subchannels','2','OK']) await tap(k);
  await until('tuned subchannel', () => devices.panel().channel === '7-2');
  await tap('Number pad');
  await tap('Previous channel');
  await until('previous channel restored', () => devices.panel().channel === '5-1');
  await tap('Close');
  assert.deepEqual(devices.keys.slice(before),[
    ['tv',8,1], ['tv',8,0], ['tv',0,55], ['tv',0,45], ['tv',0,50], ['tv',3,2], ['tv',8,2]
  ]);
  await shell('am','force-stop',pkg);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await tap('Number pad');
  await capture('number-pad-restored','Previous channel');
  devices.setTvPower(false);
  await until('pad closes and channels lock in standby', async () => visible(await ui(),false));
  await tap('Next remote');
  await capture('bar','Vol +');
  assert(!(await ui()).some(n => labelMatches(n,'Number pad',true)));
  await tap('Previous remote');
  await switchTo(false);
  devices.setTvPower(true);
  await until('saved off',async () => (await ui()).some(n => n['content-desc'] === 'TV power · Turn off'));
  assert(!(await ui()).some(n => labelMatches(n,'Number pad',true)));
  console.log('PASS: optional TV channel pad, direct subchannel, previous channel, restart, standby and soundbar.');
}

// Check the disposable display regardless of cutout or density.
// Android 14 and newer name the two sources statusBars and navigationBars. Android 11 to 13 call
// them ITYPE_STATUS_BAR and ITYPE_NAVIGATION_BAR. Android 11 leaves them hidden while a swipe
// shows the bars for a moment: the system's own policy then controls them in place of the app's
// window. Android 10 only reports the window's flags: full screen (4) hides the status bar and
// hide-navigation (2) the other, unless a swipe has brought that bar back (0x04000000, 0x08000000).
export async function systemBars({shell, until, api}, visible) {
  const bars = [['statusBars','ITYPE_STATUS_BAR'],['navigationBars','ITYPE_NAVIGATION_BAR']];
  await until('system bars visible: '+visible, async () => {
    if (api < 30) {
      const flags = Number((await shell("dumpsys window displays | grep -o 'mLastSystemUiFlags=0x[0-9a-f]*'"))
        .split('=').at(-1));
      const shown = [[4,0x04000000],[2,0x08000000]]
        .map(([hidden,transient]) => !(flags & hidden) || Boolean(flags & transient));
      return shown.every(bar => bar === visible);
    }
    const state = await shell("dumpsys window displays | grep -E 'InsetsSource .*type=("+bars.flat().join('|')+
      ") |ITYPE_(STATUS|NAVIGATION)_BAR -> '");
    if (api === 30 && /_BAR -> [^\n]*InsetsPolicy/.test(state)) return visible;
    return bars.every(names => state.split('\n').some(line => line.includes('InsetsSource') &&
      names.some(type => line.includes('type='+type+' ')) && line.includes('visible='+visible)));
  });
}

// On a fresh emulator Android can show its one-time full-screen tip after the welcome screen has drawn.
export async function dismissFullScreenTip(nodes, touch) {
  // System UI owns this tip on current Android versions. Android 10 shows it from the framework.
  if (!nodes.some(n => n['resource-id']?.endsWith(':id/immersive_cling_title'))) return false;
  const ok = nodes.find(n => n['resource-id']?.endsWith(':id/ok'));
  if (ok) await touch(ok);
  return true;
}

// A slow host can make Android report that one of its own apps isn't responding. Choose Wait.
// The same dialog about Lumo Remote stays up, so the check that is waiting for a screen fails.
export async function waitForSystemApp(nodes, touch) {
  const notice = nodes.find(n => n.package === 'android' && /isn.t responding$/.test(n.text ?? ''));
  if (!notice || notice.text.startsWith('Lumo Remote')) return false;
  const wait = nodes.find(n => n.package === 'android' && n.text === 'Wait');
  if (wait) await touch(wait);
  return true;
}

async function openAppearance({tap, reveal, capture}) {
  await tap('Settings');
  await reveal('Appearance',true);
  await capture('settings-app','Appearance');
  await tap('Appearance');
}

// Flip controls swaps the sides of the remote, and Align remote to the bottom moves all of it down.
export async function checkPlacement(context) {
  const {ui, tap, until, devices, reveal, capture, labelMatches, goRemote} = context;
  const keys = devices.keys.length;
  const names = ['Shortcuts','Settings','TV power · Turn off','Volume up','Up','Left','Right','Back on TV','Menu','Info',
    'Backspace on the TV'];
  const places = async () => {
    const nodes = await until('remote keys', async () => {
      const rows = await ui();
      return names.every(name => rows.some(n => labelMatches(n,name,true))) && rows;
    });
    return Object.fromEntries(names.map(name => {
      const [l,t,r,b] = nodes.find(n => labelMatches(n,name,true)).bounds.match(/\d+/g).map(Number);
      return [name,{x:(l+r)/2, y:(t+b)/2}];
    }));
  };
  const change = async (toggle, checked) => {
    await openAppearance(context);
    await reveal(toggle,true);
    await capture('placement-options',toggle);
    await tap(toggle);
    await until(toggle+': '+checked,async () => switchState(await ui(),toggle) === String(checked));
    await goRemote();
  };
  const near = (a, b, message) => assert(Math.abs(a-b) <= 2,message+': '+a+' and '+b);
  const start = await places();
  await capture('placement-default');
  await change('Flip controls',true);
  const flipped = await places();
  await capture('placement-flipped');
  const middle = start.Up.x;
  for (const name of names) {
    near(flipped[name].y,start[name].y,name+' changed rows');
    // The arrows keep their physical direction.
    const mirrored = !['Up','Left','Right'].includes(name);
    near(flipped[name].x,mirrored ? 2*middle-start[name].x : start[name].x,name+' is on the wrong side');
  }
  await change('Align remote to the bottom',true);
  const low = await places();
  await capture('placement-flipped-bottom');
  const drop = low.Settings.y-flipped.Settings.y;
  assert(drop > 0,'The remote did not move down');
  for (const name of names) {
    near(low[name].x,flipped[name].x,name+' moved sideways');
    near(low[name].y-flipped[name].y,drop,name+' moved within the remote');
  }
  await change('Flip controls',false);
  await capture('placement-bottom','Keyboard');
  for (const theme of ['Daylight','Aurora','Lumo TV']) {
    await openAppearance(context);
    await reveal(theme,true);
    await tap(theme);
    await until(theme+' theme',async () => switchState(await ui(),theme) === 'true');
    await goRemote();
    await capture('placement-bottom-'+theme.replace(' ','-'),'Keyboard');
  }
  await change('Align remote to the bottom',false);
  assert.deepEqual(await places(),start,'The remote did not return to its place');
  assert.equal(devices.keys.length,keys,'A placement choice sent a device command');
  console.log('PASS: controls flip sides, the remote aligns to the bottom, and both turn off again.');
}

export async function checkFullScreen(context) {
  const {shell, ui, tap, until, pkg, devices, reveal, capture, api, goRemote} = context;
  const toggle = 'Full screen';
  if (api < 30) {
    // Android 10's older flags lose hidden bars at every dialog, so Lumo offers no switch there.
    await openAppearance(context);
    await reveal('Auto dim',true);
    assert(!(await ui()).some(n => n.text === toggle),'Full screen offered on Android 10');
    await systemBars(context,true);
    await goRemote();
    await systemBars(context,true);
    console.log('PASS: Android 10 keeps its system bars and offers no Full screen switch.');
    return;
  }
  const keys = devices.keys.length;
  const settings = async checked => {
    await openAppearance(context);
    await reveal(toggle,true);
    assert.equal(switchState(await ui(),toggle),String(checked));
    await systemBars(context,!checked);
  };
  const change = async checked => {
    await tap(toggle);
    await systemBars(context,!checked);
    // Restoring Android's bars can move this switch below the new bottom edge of Appearance.
    await reveal(toggle,true);
    await until('full screen: '+checked,async () => switchState(await ui(),toggle) === String(checked));
  };
  await settings(true);
  await goRemote();
  await capture('full-screen','TV power · Turn off');
  await systemBars(context,false);
  const [width,height] = (await shell('wm','size')).match(/(\d+)x(\d+)/g).at(-1).split('x').map(Number);
  const x = String(width >> 1);
  await shell('input','swipe',x,'0',x,String(height >> 2),'260');
  await systemBars(context,true);
  await systemBars(context,false);
  await tap('Shortcuts');
  await capture('full-screen-shortcuts','Add shortcut');
  await systemBars(context,false);
  await goRemote();
  await tap('Keyboard');
  await until('keyboard shown in full screen',async () =>
    Boolean(await shell("dumpsys input_method | grep -o 'mInputShown=true' | head -1")));
  await dismissKeyboard(shell);
  await until('keyboard closed in full screen',async () => (await ui()).some(n => n.text === 'Keyboard'));
  await systemBars(context,false);
  await settings(true);
  await change(false);
  await shell('am','force-stop',pkg);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await settings(false);
  await change(true);
  await goRemote();
  assert.equal(devices.keys.length,keys,'Full screen sent a device command');
  console.log('PASS: full screen by default, app navigation, keyboard dismissal, saved opt-out and re-enabling.');
}

// Only the test AVD's virtual light sensor is changed. Check Android's window override directly.
async function checkAutoDim(context) {
  const {adb, shell, tap, ui, capture, reveal, until, pkg, goRemote} = context;
  const toggle = 'Auto dim';
  const brightness = () => shell('settings','get','system','screen_brightness');
  const initial = await brightness();
  const light = (await adb('emu','sensor','get','light').catch(() => '')).match(/light = ([\d.]+)/)?.[1];
  const override = async () => {
    const windows = (await shell('dumpsys','window','windows')).split(/Window #\d+/);
    const app = windows.filter(w => w.includes(pkg+'/.MainActivity') || w.includes(pkg+'/'+pkg+'.MainActivity')).join('\n');
    return app?.match(/sbrt=([\d.]+)/)?.[1];
  };
  const level = async dimmed => until('window dimmed: '+dimmed, async () =>
    (await override()) === (dimmed ? '0.03' : undefined));
  const illuminate = lux => adb('emu','sensor','set','light',String(lux));
  const launch = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  const settings = async checked => {
    await openAppearance(context);
    await reveal(toggle,true);
    assert.equal(switchState(await ui(),toggle),String(checked));
  };
  if (light == null || !(Number(initial) > 9 && Number(initial) <= 255)) {
    console.log('SKIP: light sensor unavailable or test phone already dim.');
    return;
  }
  try {
    await illuminate(120);
    await level(false);
    await illuminate(5);
    await level(true);
    await illuminate(15);
    await tap('Remote key guide');
    await level(true);
    await tap('Close');
    await illuminate(30);
    await level(false);
    await illuminate(5);
    await level(true);
    await shell('input','keyevent','HOME');
    await level(false);
    await launch();
    await level(true);
    await settings(true);
    await capture('auto-dim',toggle);
    await tap(toggle);
    await level(false);
    await shell('am','force-stop',pkg);
    await launch();
    await settings(false);
    assert.equal(await override(),undefined);
    await tap(toggle);
    await level(true);
    await goRemote();
    assert.equal(await brightness(),initial,'Lumo changed system brightness');
    console.log('PASS: dark room, interaction, bright room, pause, restart and saved Auto dim setting.');
  } finally {
    await illuminate(light);
  }
}

// Review the notices without exporting a file or handing feedback to any other app.
export async function checkPrivacy({tap, reveal, capture, shell, until, ui, pkg}) {
  await tap('Settings');
  await reveal('TV settings backups',true);
  await tap('TV settings backups');
  await reveal('Keep this file private.');
  await reveal('Save copies to a file',true);
  await tap('Back to Settings');
  await reveal('Feedback',true);
  await tap('Feedback');
  await reveal('Never attach a settings backup.');
  const log = 'Include diagnostic log';
  await reveal(log,true);
  await until('diagnostics start off',async () => switchState(await ui(),log) === 'false');
  await tap('Close');
  await reveal('About Lumo Remote',true);
  await tap('About Lumo Remote');
  await capture('about','App privacy policy');
  assert((await ui()).some(n => n.text === 'Lumo TV Labs · '+pkg));
  await tap('App privacy policy');
  await capture('privacy','Data stored on your phone');
  await reveal('with a key held by Android Keystore');
  await shell('input','keyevent','BACK','BACK');
  await tap('Back to Remote');
  console.log('PASS: export warning, optional feedback, publisher, package and offline privacy policy.');
}

export async function checkLayout(context) {
  const {shell, tap, ui, capture, reveal, labelMatches, until, pkg, scrollList, api} = context;
  await checkAutoDim(context);
  const density = Number((await shell('wm','density')).match(/\d+/g).at(-1))/160;
  const original = await shell('settings','get','system','font_scale');
  try {
    await shell('wm','size',Math.round(320*density)+'x'+Math.round(660*density));
    await shell('settings','put','system','font_scale','2.0');
    await delay(1400);
    await scrollList(false);
    // At this font size the four pins need more than two rows. They share the remote's scroll.
    const pins = ['Open YouTube on TV','Open Prime Video on TV','Open Cinema on TV','Open Requests on phone'];
    const top = await until('all pins on the remote at large text', async () => {
      const rows = await ui();
      return rows.some(n => n['content-desc'] === 'Shortcuts') &&
        pins.every(label => rows.some(n => labelMatches(n,label,true))) && rows;
    });
    assert.equal(top.filter(n => n.scrollable === 'true').length,1,'Pins and controls should scroll together');
    await capture('large-type');
    // Android clips accessibility bounds at the screen edge. Scroll to the row below the
    // wheel before measuring all five touch targets, even when part of Down is already visible.
    await reveal('Keyboard',true);
    const nodes = await ui();
    const firstPin = rows => rows.find(n => labelMatches(n,pins[0],true))?.bounds;
    assert.notEqual(firstPin(nodes),firstPin(top),'Pins stayed fixed when scrolling to the keyboard');
    checkPad(nodes,labelMatches);
    for (const label of ['Up','Left','Right','Down','OK']) {
      const node = nodes.find(n => labelMatches(n,label,true));
      assert(node,'No '+label+' at large text');
      const [l,t,r,b] = node.bounds.match(/\d+/g).map(Number);
      assert(Math.min(r-l,b-t) >= 48*density, label+' under 48 dp at large text.');
    }
    await capture('large-controls');
    await shell('wm','user-rotation','lock','1');
    await delay(1300);
    await scrollList(false);
    await capture('wide-large','Settings');
    await tap('Remote key guide');
    await capture('guide-wide-large',guideInstruction);
    await tap('Close');
  } finally {
    await shell('wm','user-rotation','lock','0');
    if (original === 'null') await shell('settings','delete','system','font_scale');
    else await shell('settings','put','system','font_scale',original);
    await shell('wm','size','reset');
  }
  // Only Android 17 and newer can take local network access away from a paired remote.
  if (api < 37) return;
  await shell('am','force-stop',pkg);
  await shell('pm','revoke',pkg,localNetwork);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await until('permission recovery on paired remote', async () =>
    (await ui()).some(n => ['Allow nearby devices','Open app settings'].includes(n.text)));
  await capture('access-revoked');
  await shell('pm','grant',pkg,localNetwork);
}

// A damaged pairing file must not be replaced, displayed or copied to the Android logs.
export async function checkDamagedFile({shell, adb, pkg, identity, temp, tap, capture, ui}) {
  await shell('am','force-stop',pkg);
  const target = '/data/data/'+pkg+'/files/remote.json';
  const marker = 'synthetic-private-marker';
  const source = join(temp,'broken.json');
  const own = (...args) => shell('su',identity,...args);
  assert.equal(await own('head','-c','11',target),'LumoRemote\x01');
  await own('mv',target,target+'.saved');
  try {
    for (const broken of ['{"auth":"'+marker+'",','LumoRemote\x01'+marker.repeat(3)]) {
      await shell('am','force-stop',pkg);
      await writeFile(source,broken);
      await adb('push',source,'/data/local/tmp/broken.json');
      await own('cp','/data/local/tmp/broken.json',target);
      await shell('am','start','-W','-n',pkg+'/.MainActivity');
      await capture('safe-retry','Try again');
      assert(!JSON.stringify(await ui()).includes(marker));
      assert(!((await shell('logcat','-d','-t','500')).includes(marker)));
      assert((await own('cat',target)) === broken,'Damaged data was replaced');
    }
  } finally { await own('mv',target+'.saved',target); }
  await tap('Try again');
  await capture('recovered','TV power · Turn off');
  console.log('PASS: unreadable legacy and encrypted records stayed private and intact, and retry recovered the remote.');
}
