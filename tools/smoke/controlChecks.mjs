// Exercise live, per-control permissions using only the disposable emulator and loopback devices.
import assert from 'node:assert/strict';
import { checkBrowser } from './browser.mjs';

async function checkCastSetup(context) {
  const {devices,tap,until,ui,capture,reveal} = context;
  const mock = devices.controls;
  const keyCount = devices.keys.length;
  const writeCount = mock.writes.length;
  const source = devices.panel().source;
  const policy = 'Review Google’s Privacy Policy';
  const start = 'Opt in on this TV…';
  const confirm = 'I agree and opt in';
  const acknowledge = 'I’ve read Google’s Privacy Policy';
  const field = 'cast/google_privacy_policy';
  const warning = 'may share data with Google and may not fix Cast';
  const checked = async () => {
    const nodes = await ui();
    assert(nodes.some(n=>n.text?.includes(warning)));
    assert(nodes.some(n=>n.text?.includes(' · 10.0.2.')));
    assert(nodes.some(n=>n.text===confirm && n.enabled==='false'));
    await tap(acknowledge);
    await until('opt-in confirmation available',async () =>
      (await ui()).some(n=>n.text===confirm && n.enabled==='true'));
  };
  assert.equal(devices.panel().termsAccepted,true);
  await reveal('Cast settings',true);
  await tap('Cast settings');
  await capture('cast-setup','Google privacy opt-in · Off');
  const initial = await ui();
  assert(!initial.some(n=>[start,confirm,'Google User Opt-In Privacy Policy'].includes(n.text)));
  assert(initial.some(n=>n.text?.includes(warning)));
  await reveal('Review Cast setup on TV',true);
  await tap('Review Cast setup on TV');
  await capture('cast-review','Google Cast setup');
  const reading = status => until('read terms and opt-in '+status,async () =>
    (await ui()).some(n=>n.text.includes('SmartCast terms · Accepted') &&
      n.text.includes('Google privacy opt-in · '+status)));
  await tap('Check again');
  await reading('Off');
  await tap('Close');
  const first = 'To opt in, review the policy and return here.';
  for (const choice of ['cancel','changed','submit']) {
    await checkBrowser(context,policy,'https://policies.google.com/privacy');
    await tap(start);
    await capture('cast-consent',acknowledge);
    await checked();
    assert.equal(mock.writes.length,writeCount);
    assert.equal(mock.tv[field].VALUE,'FALSE');
    if (choice==='cancel') {
      await tap('Cancel');
      await capture('cast-cancelled',first);
      assert(!(await ui()).some(n=>n.text===start));
      assert.equal(mock.writes.length,writeCount);
    } else if (choice==='changed') {
      // The TV withdraws permission while the user is reading the confirmation.
      mock.tv[field].READONLY = true;
      await tap(confirm);
      await tap('Check result');
      await until('TV no longer permits opting in',async () =>
        (await ui()).some(n=>n.text?.includes('hasn’t confirmed that Lumo can change this choice')));
      assert(!(await ui()).some(n=>n.text===start));
      assert.equal(mock.writes.length,writeCount);
      delete mock.tv[field].READONLY;
      await reveal('Refresh',true);
      await tap('Refresh');
      await capture('cast-review-required',first);
    } else await tap(confirm);
  }
  await capture('cast-opted-in','Google privacy opt-in · On');
  assert(!(await ui()).some(n=>n.text===start));
  assert.equal(mock.tv[field].VALUE,'TRUE');
  assert.equal(devices.panel().termsAccepted,true);
  assert.deepEqual(mock.writes.slice(writeCount),[['tv',field]]);
  console.log('PASS: browser review, cancellation and revoked permission send no consent. Only the target TV opts in.');
  await tap('Review Cast setup on TV');
  await tap('Check again');
  await reading('On');
  await tap('Close');
  await reveal('Check Cast connection',true);
  await tap('Check Cast connection');
  await until('reports the missing receiver',async () =>
    (await ui()).some(n=>n.text?.includes('Couldn’t find this TV’s Google Cast receiver')));
  await capture('cast-receiver-unavailable');
  assert.equal(devices.keys.length,keyCount);
  assert.equal(devices.panel().source,source);
  assert.equal(mock.writes.length,writeCount+1);
  assert.equal(mock.soundbar[field].VALUE,'On');
  await tap('Back');
  console.log('PASS: Cast setup checks both choices and the paired receiver without launching or changing inputs.');
}

export async function checkControls(context) {
  const {ui,tap,type,hold,until,goRemote,devices,capture,labelMatches,reveal} = context;
  const mock = devices.controls;
  const ready = label => until('enabled '+label, async () =>
    (await ui()).some(n => n.enabled==='true' && labelMatches(n,label,true)));
  const start = devices.keys.length;
  const source = devices.panel().source;
  const network = async (kind, unit) => {
    await tap('Network');
    await tap('Network details');
    await ready('IP settings');
    await tap('IP settings');
    await tap('Manual');
    await tap('Review changes');
    await capture(kind+'-ip-confirm','Apply');
    const review = await ui();
    assert(review.some(n=>n.text.includes('Manual (DHCP off)') && n.text.includes('Primary DNS') &&
      n.text.includes('Secondary DNS') && n.text.includes(unit['network/manual_setup'].VALUE.IP_ADDRESS)));
    const writes = mock.writes.length;
    await tap('Edit');
    await ready('Review changes');
    assert.equal(mock.writes.length,writes);
    await tap('Review changes');
    await tap('Apply');
    await ready('IP settings');
    assert.equal(unit['network/manual_setup'].VALUE.DHCP_MODE,'Off');
    assert.equal(mock.writes.length,writes+1);
    await tap('Test connection');
    await ready('Run connection test');
    assert(!(await ui()).some(n=>n.text==='Retest'));
    await tap('Run connection test');
    await tap('Cancel');
    assert.equal(mock.writes.length,writes+1);
    await tap('Run connection test');
    await tap('Confirm');
    await capture(kind+'-test-results','DHCP · Connected');
    assert.equal(mock.writes.length,writes+2);
    await goRemote();
  };
  await goRemote();
  mock.active = true;
  try {
    await ready('TV power · Turn off');
    await hold('Volume up');
    await capture('audio-speakers-off','Surround sound · Off');
    await tap('Surround sound · Off');
    await tap('On');
    await ready('Surround sound · On');
    await tap('Increase Balance');
    await until('live balance',()=>mock.tv['audio/balance'].VALUE===1);
    await tap('Tuning');
    await tap('Increase 100 Hz');
    await until('inactive folder with writable band',()=>mock.tv['audio/equalizer/100_hz'].VALUE===1);
    await goRemote();
    await hold('CURRENT INPUT:');
    await ready('HDMI-1');
    assert(!(await ui()).some(n=>n.text==='Name input'));
    await tap('HDMI-1');
    await tap('Rename · Name input');
    await type('Name','Console');
    await tap('Apply');
    await capture('renamed-tv-port','Rename · Console');
    assert.equal(mock.tv['devices/hdmi1/name_input'].VALUE.METADATA,'keep');
    await goRemote();
    await hold('Menu');
    await tap('Closed captions');
    await tap('Captions · Off');
    await tap('On');
    await ready('Captions · On');
    await tap('Back');
    await tap('System');
    await tap('Rename · Studio');
    await type('Name','TV',true);
    await tap('Apply');
    await ready('Rename · StudioTV');
    await tap('Back');
    await checkCastSetup(context);
    await network('tv',mock.tv);
    await hold('Picture mode',false);
    await capture('picture-controls','Calibration');
    assert(!(await ui()).some(n=>labelMatches(n,'Lock Picture Mode',false)));
    assert.equal(mock.tv['picture/picture_mode_edit/lock_unlock_picture_mode'].VALUE,'Off');
    await tap('Calibration');
    await tap('Reset color tuner');
    await tap('Cancel');
    assert(!mock.writes.some(([,path])=>path.endsWith('reset_color_tuner')));
    const tuner = 'picture/color_calibration/color_tuner';
    await tap('White balance');
    await ready('Select · 5%');
    await ready('Increase Red');
    assert((await ui()).some(n=>labelMatches(n,'Increase Green',true) && n.enabled==='false'));
    await tap('Increase Red');
    await until('white balance red is verified',()=>mock.tv[tuner+'/11_point_balance/5_ire/red'].VALUE===1);
    await ready('Increase Red');
    await tap('Back');
    await tap('Color tuner');
    await ready('Select · Red');
    await tap('Decrease Hue');
    await until('color tuner hue is verified',()=>mock.tv[tuner+'/color_tuner_table/red/hue'].VALUE===-1);
    await ready('Decrease Hue');
    await goRemote();
    await tap('Settings');
    await tap('TV privacy');
    await reveal('Reset advertising ID',true);
    await tap('Reset advertising ID');
    await tap('Cancel');
    assert(!mock.writes.some(([,path])=>path.endsWith('tvad_id_reset')));
    await goRemote();
    await tap('Next remote');
    await ready('Soundbar settings');
    await ready('Vol +');
    assert(!(await ui()).some(n=>n.text?.includes('Surround mode')));
    await tap('Vol +');
    await until('volume key with read-only level',()=>devices.keys.length>start);
    assert.deepEqual(devices.keys.slice(start),[['bar',5,1]]);
    await tap('Soundbar tuning');
    await capture('soundbar-modes','Surround mode · Movie');
    await tap('Surround mode · Movie');
    await tap('Night');
    await ready('Surround mode · Night');
    await goRemote();
    await tap('Soundbar settings');
    await tap('Cast settings');
    await ready('Rename · Studio bar');
    assert(!(await ui()).some(n=>[
      'Review Cast setup on TV','Review Google’s Privacy Policy','Opt in on this TV…',
    ].includes(n.text)));
    await tap('Rename · Listening room');
    await type('Name','2',true);
    // Put only the fixture in standby between opening the editor and submitting the change.
    const beforeStandby = mock.writes.length;
    devices.press('bar','power');
    try {
      await tap('Apply');
      await until('stale soundbar edit refused in standby',async()=>(await ui()).some(n=>
        n.text.includes('Soundbar in standby')));
      assert.equal(mock.writes.length,beforeStandby);
      assert.equal(mock.soundbar['cast/receiver_name'].VALUE,'Listening room');
    } finally {
      devices.press('bar','power');
    }
    await tap('Apply');
    await ready('Rename · Listening room2');
    await tap('Back');
    await network('soundbar',mock.soundbar);
    assert.equal(mock.soundbar['cast/device_name'].VALUE,'Studio bar');
    assert.equal(mock.tv['system/cast_name'].VALUE,'StudioTV');
    assert.equal(devices.panel().source,source);
    assert.deepEqual(devices.keys.slice(start),[['bar',5,1]]);
    assert.deepEqual(mock.writes, [
      ['tv','audio/surround_sound'],['tv','audio/balance'],['tv','audio/equalizer/100_hz'],
      ['tv','devices/hdmi1/name_input'],['tv','closed_captions/closed_captions_enabled'],['tv','system/cast_name'],
      ['tv','cast/google_privacy_policy'],
      ['tv','network/manual_setup'],['tv','network/test_connection/test_connection'],
      ['tv',tuner+'/11_point_balance/5_ire/red'],['tv',tuner+'/color_tuner_table/red/hue'],
      ['soundbar','audio/trusurround'],['soundbar','cast/receiver_name'],
      ['soundbar','network/manual_setup'],['soundbar','network/test_connection/test_connection'],
    ]);
  } finally {
    mock.active = false;
  }
  await tap('Previous remote');
  await ready('TV power · Turn off');
  console.log('PASS: individual permissions, calibration, device names, audio, IP review, tests and cancellations.');
}
