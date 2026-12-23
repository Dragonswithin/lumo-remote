// Exercises readback, disabled picture settings, recovery, reset confirmation and settings navigation.
// Only the disposable emulator and simulated SmartCast settings are changed.
import assert from 'node:assert/strict';
import { dismissKeyboard } from './navigation.mjs';
import { setTimeout as delay } from 'node:timers/promises';

export async function checkSettings(context) {
  const {tap,capture,until,devices,ui,shell,goRemote,hold} = context;
  await goRemote();
  await checkBackups(context);
  await hold('Menu');
  await checkTvNetwork(context);
  await tap('System');
  await tap('Mobile Devices');
  await until('TV roster identifies the local pairing',async () => {
    const nodes = await ui();
    return ['This phone','Lumo Remote','Tablet'].every(label => nodes.some(n => n.text === label));
  });
  await capture('mobile-devices');
  await shell('input','keyevent','BACK');
  await tap('Reset &amp; admin');
  await capture('reset-backup-option','Back up before resetting');
  await tap('Factory reset Test Display');
  await capture('confirm-reset','Reset TV');
  assert((await ui()).some(n => n.text === 'Reset TV' && n.enabled === 'false'));
  await tap('Cancel');
  await goRemote();
  await hold('Picture mode',false);
  await capture('picture','Brightness &amp; contrast');
  await tap('Brightness &amp; contrast');
  await tap('Set Brightness');
  await tap('50');
  await shell('input','text','0');
  await dismissKeyboard(shell);
  await tap('Apply');
  await capture('invalid-brightness','Enter a value from 0 to 100.');
  assert.equal(devices.picture.brightness,50);
  try {
    await shell('wm','user-rotation','lock','1');
    await delay(1300);
    await capture('brightness-landscape','500');
  } finally {
    await shell('wm','user-rotation','lock','0');
  }
  await tap('Cancel');
  await tap('Set Brightness');
  await tap('50');
  await shell('input','keyevent','KEYCODE_MOVE_END','KEYCODE_DEL');
  await shell('input','text','2');
  await dismissKeyboard(shell);
  devices.rejectNextTvWrite('brightness');
  await tap('Apply');
  await until('rejection in editor',async()=> (await ui()).some(n=>n.text.includes('The device rejected')));
  await capture('rejected-brightness','52');
  assert.equal(devices.picture.brightness,50);
  await tap('Apply');
  await until('successful retry',()=>devices.picture.brightness === 52);
  await capture('verified-brightness','Set Brightness');
  await tap('Increase Brightness');
  await until('picture readback', () => devices.picture.brightness === 53);
  await shell('input','keyevent','BACK');
  await tap('Color &amp; detail');
  await capture('unsupported-picture','Reload');
  devices.picture.colorSpace = 'Auto';
  devices.picture.colorDisabled = true;
  await tap('Reload');
  await capture('disabled-color','Check availability');
  assert((await ui()).some(n => n.text.includes('current input or signal')));
  const control = 'Color Space · Auto';
  assert((await ui()).some(n => n['content-desc'] === control && n.enabled === 'false'));
  await tap('About Color Space');
  await until('HDMI color help explains a temporary lock', async () =>
    (await ui()).some(n => n.text.includes('switching to SmartCast and back')));
  await capture('color-help');
  await tap('Close');
  devices.picture.colorDisabled = false;
  await tap('Check availability');
  await until('color permissions refreshed in place',async () =>
    (await ui()).some(n => n['content-desc'] === control && n.enabled === 'true'));
  await tap(control);
  await tap('RGB');
  await until('editable color space after new TV read', () => devices.picture.colorSpace === 'RGB');
  await capture('editable-color','Color Space · RGB');
  console.log('PASS: a live disabled flag overrides the static RGB option until the TV allows edits.');
  await shell('input','keyevent','BACK');
  devices.picture.latency = 'On';
  await tap('Motion &amp; gaming');
  await until('inline latency guidance explains recovery from green bars',async () => (await ui()).some(n =>
    n.text.includes('green bars') && n.text.includes('Turn it back on')));
  assert((await ui()).some(n=>n.text.includes('Game Low Latency can disable')));
  await capture('latency-help');
  const judderEnabled = async () => (await ui()).find(n => n['content-desc'] === 'Increase Reduce Judder')?.enabled;
  assert.equal(await judderEnabled(), 'false');
  for (const value of ['Off','On']) {
    await tap('Game Low Latency · '+devices.picture.latency);
    await tap(value);
    await until('latency updates judder availability', async () => devices.picture.latency === value &&
      await judderEnabled() === String(value === 'Off'));
  }
  devices.picture.latency = null;
  await shell('input','keyevent','BACK');
  console.log('PASS: picture help and judder state track Game Low Latency changes.');
  await tap('Screen &amp; inputs');
  await capture('screen-inputs','Edit input · HDMI-1');
  assert(!(await ui()).some(n => /UHD|hdmi_color/i.test(n.text + n['content-desc'])),
    'UHD belongs only in the input picker');
  await tap('Edit input · HDMI-1');
  await tap('HDMI-3');
  await capture('edit-port','Editing HDMI-3');
  const before = devices.panel().source;
  await tap('Decrease Horizontal size');
  await until('port 3 size changes without a UHD or input switch', () => devices.sizes.hdmi3 === 0);
  assert.equal(devices.sizes.hdmi1,0);
  assert.equal(devices.panel().source,before);
  await shell('input','keyevent','BACK');
  await shell('input','keyevent','BACK');
  console.log('PASS: ordered live typing, offline shortcut editing, pinned launch and picture adjustment.');
  await checkPrivacy(context);
}

async function checkTvNetwork({tap,capture,devices,until,ui}) {
  const original = devices.panel().links;
  const status = value => until('TV setup broadcast '+value, async () => (await ui())
    .some(n=>n.text==='Wi-Fi access point is '+value));
  await tap('Network');
  await status('off');
  await tap('Turn on access point');
  await tap('Cancel');
  assert.deepEqual(devices.panel().links,original);
  for (const state of ['on','off']) {
    const label = 'Turn '+state+' access point';
    await tap(label);
    await capture('tv-setup-wifi-confirm-'+state,label+'?');
    await tap(label);
    await status(state);
    await capture('tv-setup-wifi-'+state);
    const current = devices.panel().links;
    assert.deepEqual(current.bar,original.bar);
    assert.deepEqual(current.tv,{...original.tv,hotspot:state==='on'});
  }
  const before = devices.broadcastActions.length;
  devices.restartTvBroadcast();
  await status('on');
  await capture('tv-setup-wifi-restarted','The device reported Off, then On again. Its setup network is back on.');
  assert.equal(devices.broadcastActions.length,before);
  devices.ignoreNextTvStop();
  for (const state of ['on','off']) {
    await tap('Turn off access point');
    await until('confirm TV stop',async () => (await ui()).some(n => n.text==='Turn off access point?'));
    await tap('Turn off access point');
    await until('exactly one stop sent',() => devices.broadcastActions.length===before+(state==='on' ? 1 : 2));
    await status(state);
    if (state === 'on') {
      await capture('tv-setup-wifi-refused',
        'The device still reports On after the stop request. It may manage its setup network automatically.');
      assert.equal(devices.broadcastActions.length,before+1);
    }
  }
  assert.deepEqual(devices.broadcastActions.slice(before),[['tv','stop_soft_ap'],['tv','stop_soft_ap']]);
  assert.deepEqual(devices.panel().links,original);
  await tap('Back');
  console.log('PASS: TV setup Wi-Fi reports ignored stops and restarts with no retries or changes to other links.');
}

async function checkBackups({devices,tap,reveal,capture,until,goRemote,ui}) {
  const {brightness} = devices.picture;
  const timer = devices.timers.auto_power_off_timer;
  const source = devices.panel().source;
  const privacy = {...devices.settings};
  await tap('Settings');
  await tap('TV settings backups');
  await tap('Save a copy now');
  await capture('settings-backup','Saved a copy on this phone.');
  assert.equal(devices.picture.brightness,brightness);
  const alternate = timer === 'Off' ? '10 minutes' : 'Off';
  devices.timers.auto_power_off_timer = alternate;
  devices.picture.brightness = (brightness + 11) % 100;
  await reveal('Review settings',true);
  await tap('Review settings');
  await capture('settings-review','Restore all');
  await tap('Clear selection');
  await tap('Show Picture settings');
  await reveal('Brightness',true);
  await tap('Brightness');
  await tap('Restore selected (1)');
  await capture('settings-confirm','Restore 1 setting to Test Display?');
  assert.notEqual(devices.picture.brightness,brightness,'Preview sent a command');
  await tap('Restore selected (1)');
  await until('one verified restore',async () =>
    (await ui()).some(n => n.text === 'Updated 1 · Already matched 0 · Unconfirmed 0'));
  assert.equal(devices.picture.brightness,brightness);
  assert.equal(devices.timers.auto_power_off_timer,alternate,'Changed an unchecked setting');
  assert.equal(devices.panel().source,source);
  assert.deepEqual(devices.settings,privacy);
  await tap('Done');
  await reveal('Before restore ·');
  await goRemote();
  devices.timers.auto_power_off_timer = timer;
  console.log('PASS: user-selected TV setting restored after confirmation with a recovery copy.');
}

async function checkPrivacy({tap,capture,devices,until,ui,shell,reveal,scrollList}) {
  await tap('Settings');
  await tap('TV privacy');
  await capture('privacy-settings','Verified private · 3 of 3');
  await until('native privacy readback', async () => (await ui()).some(n => n.text === 'Private'));
  await reveal('Refresh',true);
  await capture('privacy-accepted','SmartCast terms · Accepted');
  const source = devices.panel().source;
  const terms = await ui();
  assert(terms.some(n=>n.text.includes('For reset options, hold Menu')));
  assert(!terms.some(n=>n.text==='Factory reset options' || n.text==='Reset TV'));
  assert(devices.panel().paired && devices.panel().termsAccepted);
  assert.equal(devices.panel().source,source);
  console.log('PASS: privacy explains reset without a second route to factory reset.');
  await tap('On');
  await until('Viewing Data enabled on the fixture', () => devices.settings.smart_interactivity === 'On');
  delete devices.settings.ad_replacement;
  await reveal('Refresh',true);
  await tap('Refresh');
  await scrollList(false);
  await capture('privacy-partial','Verified private · 1 of 2');
  assert((await ui()).some(n=>n.text==='Unavailable'));
  devices.rejectNextTvWrite('smart_interactivity');
  await tap('Apply private settings');
  await until('rejection after readback', async () =>
    (await ui()).some(n => n.text.includes('Couldn’t confirm the change')));
  await capture('privacy-declined','Verified private · 1 of 2');
  await tap('Apply private settings');
  await until('Viewing Data restored to private', () => devices.settings.smart_interactivity === 'Off');
  await capture('privacy-updated','Verified private · 2 of 2');
  assert(!(await ui()).some(n=>n.text==='Apply private settings'));
  devices.settings.ad_replacement='Off';
  await reveal('Refresh',true);
  await tap('Refresh');
  await scrollList(false);
  await capture('privacy-restored','Verified private · 3 of 3');
  console.log('PASS: privacy count excludes unavailable controls and a rejected change can be retried.');
  await shell('input','keyevent','BACK');
}
