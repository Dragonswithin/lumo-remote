// Adds a simulated Samsung TV through the app's "Add a TV" screen: recognition by address, a TV that
// takes no phone remotes, a Deny, then Allow, and the saved pairing. Then it uses the TV's remote:
// taps, holds, typing, report preview, apps, pins, power and groups. It restores the saved
// remotes afterwards. The simulated SmartCast devices share the emulator's host address, so they
// are out of reach during pairing. All traffic stays with the loopback fixtures.
import assert from 'node:assert/strict';
import { checkLandscape, guideInstruction } from './navigation.mjs';
import { layoutHub } from './playbackLayout.mjs';
import { allowNetworkWake, checkSamsungLab, checkSamsungProfile } from './samsungLab.mjs';
import { checkSamsungMove, checkSamsungWake, expectSamsungWake } from './samsungNetwork.mjs';
import { switchState } from './resilience.mjs';

export async function checkSamsung(context) {
  const {shell, pkg, identity, ui, until, tap, touch, type, reveal, capture, devices, samsung, hold, goRemote} = context;
  const path = '/data/data/'+pkg+'/files/remote.json';
  const own = (...args) => shell('su',identity,...args);
  const stamp = async () => (await own('sha256sum',path)).split(' ')[0];
  const shows = async text => (await ui()).some(n => [n.text, n['content-desc']].some(v => v?.includes(text)));
  const start = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  const first = !!samsung.screen;
  const profile = samsung.profile;
  if (!first) await shell('am','force-stop',pkg);
  assert.equal(await own('head','-c','11',path),'LumoRemote\x01','Expected encrypted pairings');
  if (!first || profile) await own('cp',path,path+'.before-samsung');
  try {
    if (!first) {
      await start();
      // The first power reading can change the height of a bottom-aligned remote after a restart.
      await until('the saved remote opens Settings',async () => {
        const nodes = await ui();
        if (nodes.some(n => n['content-desc'] === 'Back to Remote')) return true;
        const gear = nodes.find(n => n['content-desc'] === 'Settings' && n.enabled === 'true');
        if (gear) await touch(gear);
        return false;
      });
      await reveal('Paired devices');
      await tap('Paired devices');
      await reveal('Add a TV');
      await tap('Add a TV');
    }
    // The search result can move the button while it is being tapped, so tap until the field opens.
    await until('the address field opens',async () => {
      if (await shows('TV IP address')) return true;
      if (await shows('Enter IP address')) await tap('Enter IP address').catch(() => {});
      return false;
    },90000);
    await type('TV IP address','10.0.2.2');
    devices.setPhoneNetwork('none');
    const before = await stamp();
    if (!profile) await samsung.prompt('block');
    await tap('Connect by address');
    if (profile?.discoveryOnly) {
      await until('explain discovery without pairing',() => shows('didn’t offer encrypted pairing'));
      assert(await shows(samsung.model));
      const state = await samsung.screen();
      assert(!state.pending && !state.connected && !state.approved);
      assert.equal(await stamp(),before,'A discovery reply cannot approve a remote');
      console.log('PASS: Samsung profile',samsung.model,'discovery only, no pairing or key.');
      return;
    }
    if (!profile) {
      // The app must not wait out its minute for a prompt that this TV never shows.
      await until('a TV that ends the request is explained',() => shows('may not accept phone remotes'),30000);
      await samsung.prompt('wait');
      await tap('Try again');
      await until('the TV offers a choice',() => samsung.pending(),60000);
      await samsung.answer(false);
      await until('the refusal is explained',() => shows('The TV refused Lumo Remote'),60000);
      assert(await shows(samsung.model),'The Allow step should name the TV model');
      assert.equal(await stamp(),before,'A refused TV must not be saved');
      if (!first) {
        // The capability flag can be absent for either result. Only an actual grant allows saving.
        delete samsung.info.device.TokenAuthSupport;
        samsung.prompt('no-token');
        await tap('Try again');
        await until('a channel without a token is explained',() => shows('without giving Lumo a pairing token'));
        assert.equal(await stamp(),before,'The TV issued no reusable approval');
        assert.equal(samsung.tokens().length,0);
        samsung.prompt('wait');
      }
      await tap('Try again');
    }
    await until('the TV shows its prompt',() => samsung.pending(),60000);
    assert(await shows('Waiting for Allow on the TV'));
    assert.equal(await stamp(),before,'Nothing is saved before Allow');
    await samsung.answer(true);
    await until('the Samsung TV is saved',async () => (await stamp()) !== before,60000);
    const listed = await until('the saved TV is listed',async () => {
      const labels = (await ui()).flatMap(n => [n.text,n['content-desc']]).filter(Boolean);
      return labels.includes('Open TV remote') && labels.some(label => label.includes(samsung.model)) && labels;
    });
    for (const hidden of ['TV pairing PIN','Review terms on TV','Verified private at setup','Pair only','Pair and adjust'])
      assert(!listed.some(label => label.includes(hidden)),hidden+' is unavailable during Samsung setup');
    await tap('Open TV remote');
    await until('the paired TV is ready',() => shows('TV Home'));
    if (!profile)
      console.log('PASS: a Samsung TV is recognised by address, refused on Deny, and saved with its token after Allow.');

    // The paired TV is selected, so a fresh start opens its remote.
    await shell('am','force-stop',pkg);
    const earlier = samsung.readings?.length;
    await start();
    if (profile) return await checkSamsungProfile(context,shows);
    if (first) return await checkSamsungLab(context,shows,stamp);
    assert.equal(samsung.tokens().length,1,'The TV should have issued one token');
    assert(samsung.names.every(name => name === 'Lumo Remote'));
    assert.equal(samsung.keys.length,0,'Pairing must not press keys');
    const send = async (label, key, long = false) => {
      const count = samsung.keys.length;
      if (long) await hold(label);
      else await tap(label);
      const actions = long ? ['Press','Release'] : ['Click'];
      await until(label+' reaches the TV',() => samsung.keys.length >= count+actions.length);
      assert.deepEqual(samsung.keys.slice(count),actions.map(action => ({key,action})));
    };
    for (const [label, key] of [['TV Home','KEY_HOME'],['Volume up','KEY_VOLUP'],['Volume down','KEY_VOLDOWN'],
      ['Mute','KEY_MUTE'],['Up','KEY_UP'],['OK','KEY_ENTER'],['Back on TV','KEY_RETURN'],['Menu','KEY_MENU'],
      ['Source','KEY_SOURCE'],['Guide','KEY_GUIDE'],['Tools','KEY_TOOLS'],['Play','KEY_PLAY'],['Stop','KEY_STOP']]) {
      await send(label,key);
    }
    await send('Volume up','KEY_VOLUP',true);
    await send('Right','KEY_RIGHT',true);
    assert.equal(samsung.tokens().length,1,'The remote must reuse the saved token');
    await capture('samsung-remote','TV Home');
    await reveal('Keyboard',true);
    await type('Keyboard','abc');
    await until('typed text reaches the TV',() => samsung.typed.at(-1) === 'abc');
    // The TV replaces its whole field, so a second keyboard session must not bring back the first.
    await type('Keyboard','x',false,false);
    await until('a new session starts with an empty field',() => samsung.typed.at(-1) === 'x');
    assert(!samsung.typed.includes('abcx'),'Text from an earlier field was sent again');
    assert(!samsung.typed.includes(null),'Dismissing the phone keyboard must not submit the TV field');
    await shell('input','keyevent','ENTER');
    await until('Done finishes the TV field',() => samsung.typed.at(-1) === null);
    assert.deepEqual(samsung.typed.slice(-2),['x',null]);
    for (const absent of ['SmartCast devices','CURRENT INPUT:','Picture mode'])
      assert(!(await shows(absent)),absent+' needs a SmartCast TV');
    const readings = samsung.readings.slice(earlier);
    assert(readings.length > 3 && new Set(readings).size === 1,'Power readings must share one connection: '+readings);
    console.log('PASS: Samsung taps, holds, typing and only the selected TV’s controls.');
    await checkGuide(context,shows,true);
    const beforePower = samsung.keys.length;
    await hold('TV power · Turn off');
    await allowNetworkWake(context,shows);
    assert(!await shows('Eco Mode'));
    assert(!await shows('Save and allow wake'),'A TV-supplied address must not be editable');
    assert.equal(samsung.keys.length,beforePower,'Opening Power options should not switch off the TV');
    await goRemote();
    if (!await shows('Channel up')) {
      await tap('Settings');
      await reveal('Appearance',true);
      const directory = (await ui()).map(node => node.text);
      for (const hidden of ['TV privacy','Background controls','TV settings backups','Control without Wi-Fi'])
        assert(!directory.includes(hidden),hidden+' is unavailable on this TV');
      await tap('Appearance');
      await reveal('Show channel controls',true);
      await tap('Show channel controls');
      await until('channel controls enabled',async () => switchState(await ui(),'Show channel controls') === 'true');
      await goRemote();
    }
    await send('Channel up','KEY_CHUP',true);
    await send('Channel down','KEY_CHDOWN');
    await tap('Number pad');
    await until('number pad appears',() => shows('Previous channel'));
    assert(!(await shows('Dash for subchannels')));
    await capture('samsung-pad');
    await send('Channel list','KEY_CH_LIST');
    await tap('Number pad');
    await send('Previous channel','KEY_PRECH');
    for (const digit of '703') await send(digit,'KEY_'+digit);
    await send('OK','KEY_ENTER');
    console.log('PASS: the Samsung number pad sends digits, previous channel and OK.');
    await checkLandscape(context,'Samsung');
    const openApps = async (label, name) => {
      await tap('Apps');
      await until(label,() => shows('Open '+name+' on TV'),30000);
    };
    samsung.setNewer(true);
    await openApps('a silent TV is asked about common apps','YouTube');
    assert(await shows('Open Netflix on TV'));
    assert(!(await shows('Open Hulu on TV')),'An app the TV does not have must not be offered');
    assert(await shows('Lumo lists the common apps it knows'));
    await tap('Pin YouTube to Remote');
    await until('remote pin saved',() => shows('Unpin YouTube'));
    await capture('samsung-apps','Open YouTube on TV');
    await tap('Open YouTube on TV');
    await until('YouTube opens on the newer TV',() => samsung.front() === '111299001912');
    assert.deepEqual(samsung.launched,[{id:'111299001912', action:'https'}]);
    await until('the launch is confirmed',async () => !(await shows('Opening YouTube')));
    assert(!(await shows('confirm that the TV opened')));
    await tap('Back to Remote');
    samsung.setNewer(false);
    await openApps('an older TV sends its own list','Browser');
    await until('its list replaces the common apps',async () => !(await shows('Open Netflix on TV')));
    assert(!(await shows('Lumo lists the common apps it knows')));
    await tap('Open Browser on TV');
    await until('Browser opens on the older TV',() => samsung.front() === 'org.example.browser',30000);
    assert.deepEqual(samsung.launched.slice(1),
      [{id:'org.example.browser', action:'https'},{id:'org.example.browser', action:'NATIVE_LAUNCH'}]);
    await tap('Unpin YouTube');
    await tap('Pin Browser to Remote');
    await until('native app pinned',() => shows('Unpin Browser'));
    await tap('Back to Remote');
    await shell('am','force-stop',pkg);
    samsung.setNewer(false);
    await start();
    await until('the remote is back',() => shows('TV Home'));
    await reveal('Open Browser on TV');
    await capture('samsung-pins','Open Browser on TV');
    assert(!(await shows('Open YouTube on TV')));
    // Opening the pin reconnects the channel. Its new token must survive the launch confirmation.
    const original = samsung.tokens()[0];
    samsung.renewNext();
    await tap('Open Browser on TV');
    await until('the native pin launches on the TV after restart',() => samsung.front() === 'org.example.browser');
    await until('confirmation after token renewal',async () => !await shows('Opening Browser'));
    assert(!await shows('The selected remote changed'));
    assert(!await shows('confirm that the TV opened'));
    assert(!samsung.tokens().includes(original),'The TV must retire the previous token');
    await shell('am','force-stop',pkg);
    await start();
    await until('remote after token renewal',() => shows('TV Home'));
    await reveal('Open Browser on TV');
    await send('TV Home','KEY_HOME');
    assert.equal(samsung.pending(),0,'A new approval was needed after token renewal');
    assert.equal(samsung.tokens().length,1,'The TV must recognize the renewed token after restart');
    await goRemote();
    console.log('PASS: Samsung apps come from the TV or from the common apps it has, and open either way.');

    await send('TV power · Turn off','KEY_POWER');
    await until('standby is shown',() => shows('TV power · Turn on'),30000);
    const pressed = samsung.keys.length;
    const home = (await ui()).find(n => n['content-desc'] === 'TV Home');
    assert.equal(home?.enabled,'false','Home should be disabled while the TV is in standby');
    await touch(home);
    await capture('samsung-standby','TV power · Turn on');
    assert.equal(samsung.keys.length,pressed,'Keys must stay off while the TV is in standby');
    await checkSamsungWake(context);
    await until('power on is shown',() => shows('TV power · Turn off'),30000);
    devices.setPhoneNetwork('home');
    await checkMixedGroup(context,shows);
    await checkSamsungMove(context,stamp,shows);
  } catch (error) {
    // The cleanup below restarts the app, so keep the screen the check failed on.
    await capture('samsung-failed').catch(() => {});
    console.log('Samsung screen', (await ui().catch(() => [])).map(n => n.text || n['content-desc']).filter(Boolean));
    throw error;
  } finally {
    await shell('am','force-stop',pkg);
    devices.setPhoneNetwork('home');
    if (!first || profile) await own('mv',path+'.before-samsung',path);
    if (!first) {
      samsung.info.device.TokenAuthSupport = 'true';
      samsung.prompt('allow');
      await start();
    }
  }
}

async function checkGuide({tap, until, shell, reveal, samsung: tv}, shows, samsung) {
  await tap('Remote key guide');
  const source = 'Tap Source to choose an input';
  await until('key guide for the selected TV',() => shows(samsung ? source : guideInstruction));
  assert(!await shows(samsung ? guideInstruction : source));
  if (samsung) {
    await tap('Give feedback');
    await until('the TV report contains the selected model',() => shows(tv.model));
    await tap('Partly');
    await reveal('Review report');
    await tap('Review report');
    await until('review the Samsung TV report',() => shows('TV report · '+tv.model+' · Partly worked'));
    assert(!await shows('Diagnostic log'));
    await shell('input','keyevent','BACK');
    await until('back to the feedback editor',async () => await shows('TV report') || await shows('Review report'));
    console.log('PASS: the Samsung TV report can be reviewed without sharing or adding diagnostics.');
  }
  await shell('input','keyevent','BACK');
  await until('remote after closing guide',() => shows('TV Home'));
}

async function checkMixedGroup(context, shows) {
  const {devices, samsung, tap, hold, until, reveal, goRemote, capture, ui} = context;
  await hold('TV power · Turn off');
  await until('wake permission is still granted',async () => switchState(await ui(),'Allow network wake') === 'true');
  await tap('Allow network wake');
  await until('wake permission revoked',async () => switchState(await ui(),'Allow network wake') === 'false');
  await goRemote();
  await tap('Settings');
  await reveal('Show All devices remote',true);
  const all = switchState(await ui(),'Show All devices remote');
  assert(['true','false'].includes(all));
  if (all === 'false') await tap('Show All devices remote');
  await goRemote();
  await tap('Next remote');
  await until('all devices are selected',() => shows('Power on all'));
  const before = devices.keys.length, count = samsung.keys.length;
  await tap('Volume up on all devices');
  await until('the mixed group received volume',() => samsung.keys.length > count && devices.keys.length >= before+2);
  assert.deepEqual(samsung.keys.slice(count),[{key:'KEY_VOLUP',action:'Click'}]);
  assert.deepEqual(devices.keys.slice(before).sort(),[['bar',5,1],['tv',5,1]]);
  await until('group status',() => shows('3 of 3 devices without errors'));
  await capture('samsung-group');
  await tap('Power on all');
  await until('skip power toggle for an awake TV',() => shows('Already in this state'));
  const readings = samsung.readings.length;
  samsung.info.device.PowerState = 'standby';
  try {
    await expectSamsungWake(context,null,async () => {
      await tap('Power on all');
      await until('the other two devices completed',() => shows('2 of 3 devices without errors'));
      assert(samsung.readings.length > readings,'The group should check the paired TV before waking it');
    });
  } finally {
    samsung.info.device.PowerState = 'on';
  }
  console.log('PASS: revoking wake blocked a standby broadcast and left the two SmartCast devices available.');
  assert.equal(samsung.keys.length,count+1);
  await tap('Next remote');
  await until('SmartCast handset restored',() => shows('CURRENT INPUT:'));
  const checkDisplay = async () => {
    const remote = await ui();
    for (const label of ['Source','Tools','Guide','Open Browser on TV','TV power · Choose power action',
      'TV power · Set up wake'])
      assert(!remote.some(n => n.text === label || n['content-desc'] === label),label+' leaked onto the other TV');
    await hold('TV power · Turn off');
    await until('SmartCast power help',() => shows('Lumo can only turn on a device'));
    const labels = (await ui()).map(n => n.text).filter(Boolean);
    for (const hidden of ['Allow network wake','Save and allow wake','Forget wake address','MAC address'])
      assert(!labels.some(text => text.includes(hidden)),hidden+' leaked into SmartCast Power settings');
    await goRemote();
  };
  await checkDisplay();
  await checkGuide(context,shows,false);
  const at = devices.keys.length;
  await tap('Up');
  await until('SmartCast Up reached its own TV',() => devices.keys.length > at);
  assert.deepEqual(devices.keys.slice(at),[['tv',3,8]]);
  assert.equal(samsung.keys.length,count+1);
  const backToSamsung = async () => {
    await tap('Previous remote');
    await until('group restored',() => shows('Power on all'));
    await tap('Previous remote');
    await until('Samsung handset restored',() => shows('Source'));
  };
  await backToSamsung();
  console.log('PASS: one volume command per device and no Samsung controls or pins on the SmartCast remote.');

  const player = layoutHub();
  player.start();
  await devices.withLumoHub(player,async () => {
    await tap('Next remote');
    await until('group before Lumo TV',() => shows('Power on all'));
    await tap('Next remote');
    await until('Lumo Player on the paired display',() => shows('Lumo Player'));
    await checkDisplay();
    await reveal('Pause',true);
    await until('Lumo Player seek controls',() => shows('Forward 10 seconds'));
    await capture('samsung-switch-lumo');
    await tap('Pause');
    await until('only Lumo Player paused',player.paused);
    assert.equal(samsung.keys.length,count+1);
    await goRemote();
    await backToSamsung();
    await until('Samsung pin restored',() => shows('Open Browser on TV'));
    for (const label of ['Playback position','Back 10 seconds','Lumo Player','Shortcuts'])
      assert(!await shows(label),label+' leaked onto the Samsung TV');
    await tap('Play');
    await until('Play reached the Samsung TV',() => samsung.keys.length === count+2);
    assert.deepEqual(samsung.keys.at(-1),{key:'KEY_PLAY',action:'Click'});
    assert(player.paused(),'Samsung Play resumed the other TV');
  });
  console.log('PASS: Lumo Player and the Samsung handset keep separate playback controls and commands.');
}
