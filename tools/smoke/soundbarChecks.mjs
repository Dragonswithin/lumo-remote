// Checks only the disposable Android 17 AVD against the loopback soundbar. A simulated wired
// reset keeps its address, certificate and serial, so recovery must work without re-pairing.
import assert from 'node:assert/strict';

export async function checkSoundbar(context) {
  const {tap,hold,until,capture,goRemote,ui,devices,pkg,identity,shell,reveal,type,labelMatches} = context;
  const source = devices.panel().barInput;
  const initial = {...devices.barAudio};
  const saved = async () => {
    const text = await shell('su',identity,'cat','/data/data/'+pkg+'/files/soundbar-settings.json').catch(() => '');
    return text && JSON.parse(text).copies;
  };
  const ready = async label => until(label,async () =>
    (await ui()).some(n => labelMatches(n,label,true) && n.enabled === 'true'));
  await goRemote();
  await tap('Next remote');
  await ready('Soundbar settings');
  await until('automatic soundbar copy',async () => (await saved())?.[0]?.kind === 'AUTOMATIC');
  await capture('bar-remote','Soundbar tuning');
  await tap('Soundbar settings');
  await tap('Network');
  await tap('Turn on access point');
  await capture('bar-hotspot-confirm','Turn on access point?');
  assert.equal(devices.panel().links.bar.hotspot,false);
  await tap('Cancel');
  assert.equal(devices.panel().links.bar.hotspot,false);
  for (const state of ['on','off']) {
    const action = 'Turn '+state+' access point';
    await tap(action);
    await ready(action+'?');
    await tap(action);
    await ready('Wi-Fi access point is '+state);
    assert.equal(devices.panel().links.bar.hotspot,state==='on');
    assert.equal(devices.panel().links.bar.active,'Ethernet');
  }
  await tap('Network details');
  await tap('Back');
  await ready('Wi-Fi access point is off');
  await tap('Back');
  await tap('Back to Remote');
  await hold('CURRENT INPUT:');
  await tap('Rename · AUX 2');
  await type('Name','Radio');
  await tap('Apply');
  await capture('bar-renamed','Rename · Radio');
  assert.equal(devices.barNames[1],'Radio');
  assert.equal(devices.panel().barInput,source);
  await tap('Back to Remote');
  await tap('CURRENT INPUT:');
  await capture('bar-names-picker','Radio · AUX 2');
  await shell('input','keyevent','BACK');
  await until('automatic copy of the edited name',async () => (await saved())?.[0]?.settings.some(
    item => item.path==='input/input1' && item.value==='Radio'));
  await tap('Settings');
  await tap('Soundbar settings backups');
  await tap('Save a copy now');
  await capture('bar-backups','Saved a copy on this phone.');
  const [copy] = await saved();
  assert.equal(copy.kind,'SAVED');
  assert.equal(copy.model,'Test Soundbar');
  assert.equal(copy.settings.length,14);
  const excluded = new Set(['input/current_input','audio/volume','audio/mute','system/sleep_timer']);
  assert(copy.settings.every(({path}) => !excluded.has(path) && /^(audio|system|input)\//.test(path)));
  devices.barAudio.bass = -3;
  devices.barNames[1] = 'Other';
  await reveal('Review settings',true);
  await tap('Review settings');
  await capture('bar-review','Restore all');
  assert(!(await ui()).some(n => n.text.includes('Picture changes')));
  await tap('Clear selection');
  await tap('Show Audio settings');
  await reveal('Bass',true);
  await tap('Bass');
  await tap('Restore selected (1)');
  await ready('Restore 1 setting to Test Soundbar?');
  assert.equal(devices.barAudio.bass,-3,'Preview sent a command');
  await tap('Restore selected (1)');
  await capture('bar-result','Updated 1 · Already matched 0 · Unconfirmed 0');
  assert.equal(devices.barAudio.bass,initial.bass);
  assert.equal(devices.barNames[1],'Other','Changed an unchecked input name');
  assert.equal((await saved())[0].kind,'BEFORE_RESTORE');
  await tap('Done');
  await goRemote();
  console.log('PASS: soundbar access point, input names, automatic and manual copies, selective restore and undo copy.');

  devices.barAudio.bass = -2;
  await tap('Soundbar settings');
  await tap('System');
  await reveal('Back up before resetting',true);
  await capture('bar-reset-option','Back up before resetting');
  await reveal('Factory reset Test Soundbar',true);
  await tap('Factory reset Test Soundbar');
  await type('Type RESET','RESET');
  await tap('Reset soundbar');
  await ready('Factory reset requested. Wait for the device to restart.');
  assert.equal(devices.barNames[1],'');
  assert.equal(devices.barAudio.bass,initial.bass);
  assert.equal((await saved())[0].kind,'BEFORE_RESET');
  await tap('Back');
  await tap('Back to Remote');
  await capture('bar-recovery','Restore saved soundbar settings?');
  await tap('Review settings');
  await tap('Restore all');
  await ready('Restore 14 settings to Test Soundbar?');
  await tap('Restore all');
  await capture('bar-restored','Updated 2 · Already matched 12 · Unconfirmed 0');
  assert.equal(devices.barAudio.bass,-2);
  assert.equal(devices.barNames[1],'Other');
  assert.equal(devices.panel().barInput,source);
  assert.equal(devices.panel().links.bar.hotspot,false);
  await tap('Done');
  await goRemote();
  await tap('Previous remote');
  await ready('TV power · Turn off');
  devices.barNames.fill('');
  Object.assign(devices.barAudio,initial);
  console.log('PASS: wired soundbar reset saves a copy, offers review and restores supported settings after confirmation.');
}

export async function checkLinkedPower(context) {
  const {devices, tap, until, ui, capture, labelMatches} = context;
  const ready = label => until(label, async () =>
    (await ui()).some(n => labelMatches(n,label,true) && n.enabled === 'true'));
  const before = devices.keys.length;
  const system = devices.panel().barSystem;
  await ready('Volume · Soundbar');
  await tap('TV power · Turn off');
  await until('one TV and assigned soundbar in standby', () =>
    devices.panel().tvPower === 0 && devices.panel().barPower === 0);
  await ready('TV power · Turn on');
  await tap('TV power · Turn on');
  await until('one TV and assigned soundbar awake', () =>
    devices.panel().tvPower === 1 && devices.panel().barPower === 1);
  await ready('TV power · Turn off');
  assert.deepEqual(devices.keys.slice(before),[['tv',11,0],['bar',11,0],['tv',11,1],['bar',11,1]]);
  await tap('Next remote');
  await ready('Soundbar power · Standby');
  devices.delayBarStandby(true);
  const elapsed = Date.now();
  await tap('Soundbar power · Standby');
  const waiting = 'Entering standby. Wait for the soundbar to finish before waking it.';
  await capture('bar-entering-standby',waiting);
  await tap('Settings');
  await tap('Back to Remote');
  await until('slow standby check survives closing settings and a late On report', async () =>
    Date.now()-elapsed >= 16000 && (await ui()).some(n => n.text === waiting));
  assert(!(await ui()).some(n => n.enabled === 'true' && labelMatches(n,'Soundbar power',false)));
  assert(!(await ui()).some(n => n.enabled === 'true' && labelMatches(n,'Vol +',true)));
  devices.delayBarStandby(false);
  await ready('Soundbar power · Wake');
  await ready('Vol +');
  await capture('bar-standby','Standby');
  await tap('Soundbar power · Wake');
  await ready('Soundbar power · Standby');
  assert.deepEqual(devices.keys.slice(before+4),[['bar',11,0],['bar',11,1]]);
  assert.deepEqual(devices.panel().barSystem,system);
  assert.equal(devices.panel().tvPower,1);
  await tap('Previous remote');
  await ready('TV power · Turn off');
  console.log('PASS: TV and assigned bar power together, slow soundbar standby, independent wake and no Eco change.');
  await checkPowerOptions(context);
}

// The options behind a long press of Power: which devices it controls, and turning on when Lumo opens.
async function checkPowerOptions({devices, shell, tap, hold, until, ui, capture, labelMatches, pkg}) {
  const ready = label => until(label, async () =>
    (await ui()).some(n => labelMatches(n,label,true) && n.enabled === 'true'));
  const both = (tv, bar) => until('TV '+tv+' and soundbar '+bar, () =>
    devices.panel().tvPower === tv && devices.panel().barPower === bar);
  const choose = async (power, name, picture) => {
    await hold(power);
    await ready(name);
    await tap(name);
    if (picture) await capture(picture,name);
    await ready(name);
    await tap('Back to Remote');
  };
  const [on, off, wake, rest] =
    ['TV power · Turn on','TV power · Turn off','Soundbar power · Wake','Soundbar power · Standby'];
  const open = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  await choose(off,'Test Soundbar');
  await tap(off);
  await ready(on);
  await both(0,1);
  await choose(on,'Test Soundbar','power-options');
  await tap(on);
  await ready(off);
  // The soundbar must follow even if the user puts the phone away at once.
  await tap(off);
  await shell('input','keyevent','HOME');
  await both(0,0);
  await open();
  await ready(on);
  await choose(on,'Turn on when Lumo opens');
  await shell('input','keyevent','HOME');
  await open();
  await ready(on);
  await both(0,0);
  await shell('am','force-stop',pkg);
  await open();
  await both(1,1);
  await ready(off);
  await choose(off,'Turn on when Lumo opens');
  await tap('Next remote');
  await ready(rest);
  await choose(rest,'Test Display','power-options-bar');
  await tap(rest);
  await both(0,0);
  await ready(wake);
  await tap(wake);
  await both(1,1);
  await ready(rest);
  await choose(rest,'Test Display');
  await tap('Previous remote');
  await ready(off);
  console.log('PASS: chosen links from both remotes, a link that outlives the app, and turning on when Lumo opens.');
}
