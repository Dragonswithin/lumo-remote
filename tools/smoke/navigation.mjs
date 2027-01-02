// Drive only the disposable AVD. A hold must navigate without invoking the corresponding tap.
import assert from 'node:assert/strict';
import { installTestApp } from './discovery.mjs';

// Filter on the AVD. A full IME dump can exceed the ADB buffer and include field contents.
// BACK must never leave the screen when a hardware keyboard keeps the soft keyboard hidden.
export async function dismissKeyboard(shell) {
  if (await shell("dumpsys input_method | grep -o 'mInputShown=true' | head -1"))
    await shell('input','keyevent','BACK');
}

export function navigation({pkg, ui, labelMatches, center, shell, until, touch, scrollList, tap}) {
  const hold = async (label, exact = true) => {
    const node = await until('enabled '+label, async () => (await ui()).find(n =>
      n.enabled === 'true' && labelMatches(n,label,exact)));
    const [x,y] = center(node);
    const timeout = Number(await shell('settings','get','secure','long_press_timeout')) || 500;
    console.log('Hold',label);
    await shell('input','swipe',x,y,x,y,String(timeout+350));
  };
  const goRemote = async () => {
    for (let i=0; i<7; i++) {
      // An empty frame between Power and the remote must not trigger another Back and exit the app.
      const nodes = await until('Lumo Remote window',async () => {
        const visible = (await ui()).filter(n => n.package === pkg);
        return visible.some(n => n.text || n['content-desc']) && visible;
      });
      // The grid opens Shortcuts on a SmartCast remote and Apps on a Samsung TV's.
      if (nodes.some(n => ['Shortcuts','Apps'].includes(n['content-desc'])) &&
        nodes.some(n => n['content-desc'] === 'Settings')) return;
      const back = nodes.find(n => ['Back to Remote','Back to Shortcuts','Back to Settings','Back'].includes(n['content-desc']));
      if (back) await touch(back);
      else if (nodes.some(n => n.scrollable === 'true')) await scrollList(false);
      else await shell('input','keyevent','BACK');
    }
    throw Error('Could not return to the remote header.');
  };
  // Each page keeps its scroll position, so its first row can be above the viewport.
  const pageTop = (name, first) => until('top of '+name, async () => {
    if ((await ui()).some(n => n.text === first)) return true;
    await scrollList(false);
    return false;
  },90000);
  const shortcuts = async () => {
    await goRemote();
    await tap('Shortcuts');
    // A newly paired TV can have no visible shortcuts until TV apps are enabled.
    await pageTop('Shortcuts','Add shortcut');
  };
  const addShortcut = async () => {
    await shortcuts();
    await tap('Add shortcut');
    await pageTop('Add shortcut','Allow TV apps in Lumo');
  };
  async function swipeGroup(direction) {
    const volume = await until('group volume label', async () =>
      (await ui()).find(node => node.text === 'Volume'));
    const [left,top,right,bottom] = volume.bounds.match(/\d+/g).map(Number);
    const midX = (left+right)>>1, midY = (top+bottom)>>1;
    const endX = Math.round(midX * (direction === 'left' ? 0.4 : 1.6));
    await shell('input','swipe',String(midX),String(midY),String(endX),String(midY),'220');
  }
  return {hold, goRemote, shortcuts, addShortcut, swipeGroup};
}

export const guideInstruction = 'Hold Menu for TV settings, Current input for input settings, or a volume button for TV audio.';

export const tvPlaybackKeys = ['Rewind','Play','Stop (sends Back on TV)','Fast forward'];
const playbackLabels = new Set([...tvPlaybackKeys,'Pause','Stop',
  'Back 10 seconds','Forward 10 seconds','Playback position']);
export const hasPlayback = nodes => nodes.some(n => playbackLabels.has(n['content-desc']));

async function checkGuide({tap, capture, ui}, tv) {
  await tap('Remote key guide');
  await capture(tv ? 'remote-guide' : 'bar-guide',tv ? guideInstruction :
    'Hold Current input to rename inputs. Tap Soundbar settings below Soundbar tuning for network, pairing and system controls.');
  const nodes = await ui();
  const tips = nodes.map(n => n.text).filter(Boolean);
  for (const tip of [tv ? 'Hold a shortcut button' : 'Tap the grid','Tap the gear'])
    assert(tips.some(text => text.startsWith(tip)), 'Missing guide tip: '+tip);
  assert(!tips.some(text => /^(Rewind|Fast forward|Play|Pause|Stop)\b/i.test(text)), 'Playback in the key guide');
  for (const tip of ['Tap the moon','Tap the screen icon','With Cast an app'])
    assert.equal(tips.some(text => text.startsWith(tip)),tv,'Wrong guide for this remote: '+tip);
  assert.equal(nodes.filter(n => n.clickable === 'true').length,2,'Only feedback and Close should be buttons in the guide');
  await tap('Close');
}

// The outer keys define the pad's center in both a single column and the wide split remote.
export function checkPad(nodes, labelMatches, meter = true) {
  const bounds = label => {
    const node = nodes.find(n => labelMatches(n,label,true));
    assert(node,'Missing remote key '+label);
    return node.bounds.match(/\d+/g).map(Number);
  };
  const center = label => {
    const [left,,right] = bounds(label);
    return (left+right)/2;
  };
  const expected = (center('Volume up') + center('Back on TV'))/2;
  for (const key of ['Up','OK','Down']) {
    const offset = center(key)-expected;
    assert(Math.abs(offset) <= 1, key+' is '+offset+' pixels off center');
  }
  // The volume meter stays on the volume keys' side of the pad in every layout, and the key
  // guide stays reachable.
  if (meter) assert(bounds('Volume · Soundbar')[2] < expected);
  else assert(!nodes.some(n => n['content-desc']?.startsWith('Volume ·')));
  bounds('Remote key guide');
}

// Android's shell can crop the dump at the system bars, turning the last column into
// empty rectangles. Read the actual bounds from the same accessibility tree on the test APK.
async function fullBounds(shell,helper,rows) {
  const result = await shell('am','instrument','-w','-r',helper+'/app.lumoremote.testing.HandsetBounds');
  const rects = result.match(/bounds=(.+)/)?.[1].match(/\[-?\d+,-?\d+\]\[-?\d+,-?\d+\]/g);
  if (rects?.length !== rows.length) return [];
  // A different layout may have appeared between snapshots. Discard it even if the counts match.
  const [, ,width,height] = rows[0].bounds.match(/\d+/g).map(Number);
  for (let i = 0; i < rows.length; i++) {
    const [l,t,r,b] = rects[i].match(/-?\d+/g).map(Number);
    if (l >= 0 && t >= 0 && r <= width && b <= height && rows[i].bounds !== rects[i]) return [];
  }
  return rows.map((row,i) => ({...row,bounds:rects[i]}));
}

// The default pins should fit with or without the SmartCast playback row. A one-pixel
// overflow still makes Compose expose the remote as scrollable.
export async function checkLandscape({adb, shell, ui, capture, until, labelMatches}, input) {
  const density = Number((await shell('wm','density')).match(/\d+/g).at(-1))/160;
  const samsung = input === 'Samsung';
  const source = samsung ? 'Source' : input;
  let helper;
  try {
    for (const [width,height] of [[840,360],[680,320]]) {
      const w = Math.round(width*density), h = Math.round(height*density);
      await shell('wm','size',h+'x'+w);
      const nodes = await until(input+' landscape remote without scrolling at '+height+' dp',async () => {
        // A panel resize can reset Android's rotation lock even after the first layout.
        if (await shell('wm','user-rotation') !== 'lock 1') await shell('wm','user-rotation','lock','1');
        let rows = await ui();
        if (!rows.some(n => n.text === source)) return false;
        if (await shell('wm','user-rotation') !== 'lock 1') return false;
        const expected = '[0,0]['+w+','+h+']';
        if (rows[0]?.bounds !== expected && rows[0]?.bounds.endsWith(','+h+']')) {
          helper ??= await installTestApp(adb,shell);
          rows = await fullBounds(shell,helper,rows);
        }
        if (rows[0]?.bounds !== expected) return false;
        const back = rows.find(n => n['content-desc'] === 'Back on TV');
        if (!back || !rows.some(n => n['content-desc'] === 'TV power · Turn off')) return false;
        // Wait for the rotated activity to restore immersive mode and the final safe insets.
        const [left,,right] = back.bounds.match(/\d+/g).map(Number);
        return left > w/2 && right <= w &&
          !rows.some(n => n.scrollable === 'true') && rows;
      });
      checkPad(nodes,labelMatches,!samsung);
      assert.equal(hasPlayback(nodes),input !== 'Antenna','Wrong playback visibility on '+input);
      const keys = ['Up','Down','Left','Right','OK','Backspace on the TV'];
      if (samsung) keys.push('Rewind','Play','Pause','Stop','Fast forward','Channel up','Channel down');
      else keys.push('Screen off');
      if (input === 'SmartCast') keys.push(...tvPlaybackKeys);
      for (const key of keys) {
        const node = nodes.find(n => labelMatches(n,key,true));
        assert(node,'Missing landscape button '+key);
        const [l,t,r,b] = node.bounds.match(/\d+/g).map(Number);
        assert(Math.min(r-l,b-t) >= Math.round(48*density),key+' too small in landscape');
      }
      const extra = samsung ? ['Tools','Guide','Number pad'] : ['Open YouTube on TV','Open Prime Video on TV'];
      for (const label of ['Menu','Exit','Info','Keyboard',...extra])
        assert(nodes.some(n => labelMatches(n,label,true)),'Missing landscape control '+label);
      await capture('landscape-'+input+'-'+height);
    }
  } catch (error) {
    // The outer failure handler will see the restored portrait window.
    await capture('landscape-'+input+'-failed').catch(() => {});
    throw error;
  } finally {
    await shell('wm','user-rotation','lock','0');
    await shell('wm','size','reset');
  }
  console.log('PASS: '+input+' fits in landscape with full touch targets and the expected keys.');
}

// Holding a button edits the shortcuts in place. The other keys stay off until Done.
async function checkEditing({ui,tap,hold,until,capture}) {
  await hold('Open YouTube on TV');
  await until('shortcut editing',async () => {
    const nodes = await ui();
    return ['Unpin YouTube','Edit YouTube'].every(label => nodes.some(n => n['content-desc'] === label)) &&
      nodes.some(n => n.text === 'Drag to reorder') && nodes.some(n => n.text === 'Add shortcut') &&
      nodes.some(n => n['content-desc'] === 'Volume up' && n.enabled === 'false');
  });
  await capture('editing-shortcuts');
  await tap('Done');
  await until('editing ends without the tip',async () => {
    const nodes = await ui();
    return !nodes.some(n => ['Drag to reorder','Hold a button to edit, move or remove it.'].includes(n.text)) &&
      nodes.some(n => n['content-desc'] === 'Volume up' && n.enabled === 'true');
  });
}

export async function checkNavigation(context) {
  const {ui,devices,capture,tap,goRemote,hold,until,labelMatches} = context;
  const commands = () => [devices.keys.length,devices.launched.length,devices.audioWrites.length,devices.panel().source];
  const initial = commands();
  // The first edit removes the one-line tip, which a landscape remote has no room for.
  await checkEditing(context);
  assert.deepEqual(commands(),initial,'Editing shortcuts sent a device command');
  await checkLandscape(context,'Antenna');
  const open = async (button,screen,exact=true) => {
    await hold(button,exact);
    await until(screen+' from '+button,async () => {
      const nodes = await ui();
      return nodes.some(n => n.text === screen) && nodes.some(n => n['content-desc'] === 'Back to Remote');
    });
    assert.deepEqual(commands(),initial,'Holding '+button+' sent a device command');
  };
  const nodes = await ui();
  assert(!nodes.some(n => ['Shortcuts','Settings','Remote'].includes(n.text)), 'Bottom tabs still visible');
  const header = ['Shortcuts','Settings'].map(name => nodes.find(n => n['content-desc'] === name));
  const [apps,settings] = header.map(n => n.bounds.match(/\d+/g).map(Number));
  assert(apps[2] < settings[0] && apps[1] === settings[1]);
  const inertHold = async (label,exact = true) => {
    await hold(label,exact);
    const after = await ui();
    assert(after.some(n => n['content-desc'] === 'Settings'),label+' left the remote');
    assert(!after.some(n => n['content-desc'] === 'Back to Remote'),label+' opened a second route');
    assert.deepEqual(commands(),initial,'Holding '+label+' sent a device command');
  };
  for (const label of ['Info','TV Home']) await inertHold(label);
  await open('TV power · Turn off','Power');
  await capture('hold-power','LINKED POWER');
  await tap('Back to Remote');
  await inertHold('Sleep timer',false);
  await tap('Shortcuts');
  await capture('shortcuts','What the symbols mean');
  await goRemote();
  await open('CURRENT INPUT:','Input settings');
  await capture('hold-input','HDMI-1');
  await tap('Back to Remote');
  await open('Menu','More TV settings');
  await capture('tv-settings-root','System');
  const root = await ui();
  for (const item of ['Network','System','Timers']) assert(root.some(n => n.text === item));
  for (const item of ['Devices','Audio','Picture','Input settings']) assert(!root.some(n => n.text === item));
  await tap('System');
  await tap('System information');
  await tap('TV information');
  await tap('Back');
  await tap('Back');
  await tap('Back');
  await tap('Timers');
  await until('timer controls',async () => (await ui()).some(n=>labelMatches(n,'Auto Power Off',false)));
  assert(!(await ui()).some(n => /sleep timer|blank screen/i.test(n.text+' '+n['content-desc'])));
  await tap('Back');
  await tap('Network');
  await capture('tv-network','Wi-Fi access point is off');
  await tap('Network details');
  await tap('Back');
  await tap('Back');
  await tap('Back to Remote');
  await open('Volume up','Audio');
  await capture('hold-volume','TV speakers');
  assert(!(await ui()).some(n => n.text === 'Volume controls'));
  await tap('Back to Remote');
  await checkGuide(context,true);
  await open('Picture mode','Picture',false);
  await capture('hold-picture','Brightness &amp; contrast');
  await tap('Back to Remote');
  await tap('Settings');
  await capture('settings','TV privacy');
  const gear = await ui();
  assert(gear.some(n=>n.text==='TV settings backups'));
  for (const moved of ['Picture','Audio','More TV settings','Volume controls','Soundbar settings backups','Change Wi-Fi network'])
    assert(!gear.some(n => n.text === moved), moved+' duplicated in Settings');
  await tap('Back to Remote');
  await tap('Next remote');
  await inertHold('Vol +');
  await open('Soundbar power','Power',false);
  await tap('Back to Remote');
  await tap('Settings');
  await capture('soundbar-gear','Soundbar settings backups');
  assert(!(await ui()).some(n=>['TV privacy','TV settings backups','Show channel controls'].includes(n.text)));
  await tap('Back to Remote');
  await open('CURRENT INPUT:','Input settings');
  await capture('bar-inputs','Rename · AUX 2');
  await tap('Back to Remote');
  const controls = await ui();
  const key = name => controls.find(n => n.text === name || n['content-desc'] === name);
  const top = name => Number(key(name).bounds.match(/\d+/g)[1]);
  assert(top('Soundbar settings') > top('Soundbar tuning'));
  assert(!key('Wi-Fi access point'));
  await tap('Soundbar settings');
  await capture('bar-settings','Network');
  await tap('Network');
  await capture('bar-network','Wi-Fi access point is off');
  await tap('Back');
  await tap('System');
  await capture('soundbar-system','Back up before resetting');
  await tap('Back');
  await tap('Back to Remote');
  await checkGuide(context,false);
  await tap('Previous remote');
  await until('Previous returns from soundbar to TV', async () =>
    (await ui()).some(n => n['content-desc'] === 'TV power · Turn off'));
  for (const [button,expected] of [
    ['Next remote','Vol +'], ['Next remote','Power on all'], ['Next remote','TV power · Turn off'],
    ['Previous remote','Power on all'], ['Previous remote','Vol +'], ['Previous remote','TV power · Turn off'],
  ]) {
    await tap(button);
    await until(button+' reaches '+expected,async () => (await ui()).some(n =>
      n.text === expected || n['content-desc'] === expected));
  }
  await goRemote();
  assert.deepEqual(commands(),initial,'Guide or navigation sent a device command');
  console.log('PASS: device-specific settings, unique holds, visible menus and no accidental commands from retired holds.');
}
