// Native shortcut, Jellyfin playback and Home checks on the smoke runner's offline fixtures.
import assert from 'node:assert/strict';
import { checkBrowser } from './browser.mjs';
import { checkTerms, checkTvAppSwitch } from './termsChecks.mjs';
import { hasPlayback } from './navigation.mjs';
import { trustJellyfin } from './trustStore.mjs';
import { setTimeout as delay } from 'node:timers/promises';

const phoneUrl = 'https://requests.invalid/watchlist';
const phoneLabel = 'Open Requests on phone';
const tvLabel = 'Open Cinema on TV';

const openPhoneLink = context => checkBrowser(context,phoneLabel,phoneUrl,context.pkg+'.shortcut.apps');

async function rotate(shell) {
  try {
    await shell('wm','user-rotation','lock','1');
    await delay(1400);
  } finally { await shell('wm','user-rotation','lock','0'); }
  await delay(1400);
}

export async function checkApps(context) {
  const {catalog, shell, tap, capture, reveal, scrollList, ui, until, type, devices, checkTvStandby} = context;
  await catalog();
  await capture('apps','On the Remote');
  await reveal('Other',true);
  await tap('Other');
  await until('bottom of catalog',async () => {
    if ((await ui()).some(n => n.text === 'Back to search')) return true;
    await scrollList(true);
    return false;
  },90000);
  await until('scroll from bottom back to pinned apps',async () => {
    if ((await ui()).some(n => n.text === 'On the Remote')) return true;
    await scrollList(false);
    return false;
  },90000);
  await tap('Shortcuts');
  // This offline fixture has an authenticated TV and no available Cast display. A pin should
  // try that receiver first and must never silently give SmartCast the original website.
  const launches = devices.launched.length;
  await tap('Add shortcut');
  await tap('TV mode via Cast');
  await type('Name','Library');
  await type('Web address','https://fixture.invalid/library');
  await tap('Save shortcut');
  await capture('saved-cast','TV mode via Cast · fixture.invalid');
  await context.goRemote();
  await tap('Cast Library in TV mode');
  await capture('cast-unavailable','Use Android’s display picker (picture only)');
  assert((await ui()).some(n => n.text?.includes('Google Cast receiver')));
  assert((await ui()).some(n => n.text?.includes('Cast Settings → Check Cast connection')));
  assert.equal(devices.launched.length,launches);
  await tap('Cancel');
  await catalog();
  await tap('Shortcuts');
  await tap('Remove Library');
  await tap('Remove');
  console.log('PASS: a Cast pin tries the paired receiver without launching a TV browser or Android Settings.');
  await tap('Add shortcut');
  await capture('shortcut-destination','TV web page');
  const destinations = await ui();
  const bounds = label => destinations.find(n => n.text === label).bounds.match(/\d+/g).map(Number);
  const [,tvTop,,tvBottom] = bounds('TV web page');
  const [,phoneTop,,phoneBottom] = bounds('Phone browser');
  assert.equal(tvTop,phoneTop,'Shortcut destination labels should share one row.');
  assert.equal(tvBottom,phoneBottom,'Phone browser should fit on one line like TV web page.');
  await tap('Save shortcut');
  await capture('shortcut-errors','Enter a name.');
  await tap('TV web page');
  await type('Name','Cinema');
  await type('Web address','https://fixture.invalid/player');
  await tap('Save shortcut');
  await capture('saved-shortcut','On TV · fixture.invalid');
  await tap('Add shortcut');
  await tap('Phone browser');
  await type('Name','Requests');
  await type('Web address',phoneUrl);
  await capture('typed-address',phoneUrl);
  await rotate(shell);
  // The form shows https:// in front of the field, so the restored address does not repeat it.
  await capture('restored-draft',phoneUrl.replace('https://',''));
  await tap('Save shortcut');
  await capture('saved-link','On phone · requests.invalid');
  await tap('Remove Requests');
  await capture('confirm-link','Remove Requests?');
  await tap('Cancel');
  await tap('Back to Apps');
  await tap('On the Remote');
  await capture('pins','Reorder pins');
  await tap('Reorder pins');
  await tap('Move YouTube down');
  await tap('Move YouTube up');
  await capture('moved','Move YouTube down');
  await tap('Done');
  devices.requireTerms();
  await context.goRemote();
  await checkTerms(context,tvLabel,phoneLabel);
  await checkTvAppSwitch(context,tvLabel,phoneLabel);
  await capture('pinned',phoneLabel);
  await tap(tvLabel);
  await until('pinned TV launch', () => devices.launched.some(p =>
    p.NAME_SPACE === 4 && p.APP_ID === '17' && p.MESSAGE === 'https://fixture.invalid/player'));
  const before = devices.launched.length;
  devices.setTvPower(false);
  await checkTvStandby(phoneLabel,tvLabel);
  devices.setTvPower(false);
  await until('TV is back in standby', async () => (await ui()).some(n => n['content-desc'] === 'TV power · Turn on'));
  await openPhoneLink(context);
  await catalog();
  await tap('Shortcuts');
  await openPhoneLink(context);
  assert.equal(devices.launched.length,before,'Phone links must never launch on the TV.');
  devices.setTvPower(true);
  console.log('PASS: offline shortcut edits, pin order, standby, power warning and phone browser from both screens.');
}

export async function checkPlayers(context) {
  const {catalog, shell, ui, devices, tap, type, until, reveal, capture, touch} = context;
  const api = 'https://10.0.2.2:' + devices.jellyfinPort;
  const firstPage = 'https://player.example.test/web/lumo-remote.html';
  const secondPage = 'https://another.example.test/web/';
  async function enterAddress(label, example, value) {
    await reveal(example,true);
    const before = await ui();
    const field = before.find(n => n['content-desc'] === label);
    assert(field && before.some(n => n.class === 'android.widget.EditText' && n.bounds === field.bounds && !n.text),
      label+' must show the example without pre-filling the editable value.');
    await type(label,value);
    await until(label+' replaces the example',async () => {
      const nodes = await ui();
      return nodes.some(n => n.class === 'android.widget.EditText' && n.text === value) &&
        !nodes.some(n => n.text === example);
    });
  }
  async function setServer(name, page, server, key, requests) {
    await type('Shortcut name',name,true);
    await enterAddress('Web address the TV opens','https://media.example.org/web/',page);
    if (name === 'One') await rotate(shell);
    await reveal(page,true);
    await reveal('Create an API key',true);
    await enterAddress('Server address the phone uses','https://media.example.org',server);
    await reveal('API key',true);
    await type('API key',key);
    await reveal('Test API connection',true);
    await tap('Test API connection');
    await until('test API requested',() => requests.at(-1) === true);
    await reveal('Phone connected to the server.');
    assert(!JSON.stringify(await ui()).includes(key), 'Entered key must stay masked.');
    await capture('tested-'+name);
    await reveal('Save',true);
    await tap('Save');
    await capture('server-'+name,'Open on TV');
    assert(!(await ui()).some(n => n.text === 'Add Jellyfin server'), 'Add server belongs in the editor.');
  }
  await trustJellyfin(context);
  await catalog();
  await reveal('Streaming services',true);
  await tap('Streaming services');
  await reveal('Set up Jellyfin',true);
  await tap('Set up Jellyfin');
  await capture('new-server','Shortcut name');
  await setServer('One',firstPage,api,devices.jellyfinKey,devices.sessionRequests);
  await tap('Open on TV');
  await until('first player launch',() => devices.launched.some(p => p.MESSAGE === firstPage));
  await tap('Edit JellyfinOne');
  await reveal('Add Jellyfin server',true);
  await tap('Add Jellyfin server');
  await setServer('Two',secondPage,api+'/second',devices.secondKey,devices.secondSessionRequests);
  await tap('Back to Apps');
  await reveal('Open Jellyfin on TV',true);
  await tap('Open Jellyfin on TV');
  await capture('servers','Choose server to open');
  assert(!(await ui()).some(n => n.text === 'Add Jellyfin server'), 'Server chooser is for launching saved servers.');
  await tap('Open JellyfinTwo on TV');
  await until('second player launch',() => devices.launched.some(p => p.MESSAGE === secondPage));
  await context.goRemote();
  const requests = () => devices.secondSessionRequests.filter(Boolean).length;
  const opened = requests();
  await until('polling while browsing',() => requests() > opened);
  // On a Jellyfin page without a video, the keys stay off until a player reports or the user picks TV keys.
  const idlePlayer = async (name, hdmi = false) => {
    if (!hdmi) await reveal('Play',true);
    await until(name,async () => {
      const nodes = await ui();
      const ready = hdmi ? !hasPlayback(nodes) && nodes.some(n => n.text === 'HDMI-1') :
        nodes.some(n => n.text.startsWith('Waiting for playback on this TV.')) &&
        nodes.some(n => n.text === 'Use TV keys') && ['Play','Stop'].every(key =>
          nodes.some(n => n['content-desc'] === key && n.enabled === 'false'));
      const warning = /Check player|Check Jellyfin|Using TV playback|matching player|active session|movie/;
      return ready && !nodes.some(n => warning.test(n.text) || n['content-desc'] === 'Playback position');
    });
    await capture(name);
  };
  await idlePlayer('browsing');
  devices.setApiOnline(false);
  await capture('browsing-offline','Check player');
  devices.setApiOnline(true);
  await tap('Check player');
  await idlePlayer('browsing-retry');
  devices.setPlaying(true);
  await capture('auto-detected','Playing · JellyfinTwo');
  await reveal('Second server movie',true);
  await reveal('Pause',true);
  await capture('now-playing','Playing · JellyfinTwo');
  const seeking = enabled => until('seek state',async () => (await ui()).some(n =>
    n['content-desc'] === 'Back 10 seconds' && n.enabled === String(enabled)));
  await seeking(true);
  devices.setCanSeek(false);
  await seeking(false);
  await capture('no-seek');
  await tap('Pause');
  await until('session pauses',devices.isPaused);
  await capture('paused','Paused · JellyfinTwo');
  const tvKeys = devices.keys.length;
  devices.setCanSeek(true);
  await seeking(true);
  await tap('Forward 10 seconds');
  await until('paused forward',() => devices.playerPosition() === 60);
  await tap('Back 10 seconds');
  await until('paused rewind',() => devices.playerPosition() === 50);
  assert(devices.isPaused(), 'A Jellyfin seek resumed a paused video.');
  assert.equal(devices.keys.length,tvKeys,'A Jellyfin seek sent a TV key.');
  await tap('Play');
  await until('session resumes',() => !devices.isPaused() && devices.isPlaying());
  await capture('resumed-toggle','Playing · JellyfinTwo');
  const beforeStop = devices.keys.length;
  await tap('Stop');
  await until('Stop ends the video',() => !devices.isPlaying());
  await idlePlayer('stopped-browsing');
  assert.equal(devices.keys.length,beforeStop,'Jellyfin Stop also sent a TV key');
  devices.setPlaying(true);
  await capture('restart-after-stop','Playing · JellyfinTwo');
  const before = devices.keys.length;
  async function checkBlocked(name) {
    await capture(name,'Check player');
    await reveal('Play',true);
    const nodes = await ui();
    for (const key of ['Play','Stop']) {
      const button = nodes.find(n => n['content-desc'] === key);
      assert.equal(button.enabled,'false');
      await touch(button);
    }
    await delay(500);
    assert.equal(devices.keys.length,before);
  }
  devices.setApiOnline(false);
  await checkBlocked('lost-api');
  devices.setApiOnline(true);
  await tap('Check player');
  await seeking(true);
  devices.setPlaying(false);
  await checkBlocked('lost-session');
  await tap('Use TV keys');
  await reveal('Stop (sends Back on TV)',true);
  await tap('Play');
  await until('explicit TV playback',() => devices.keys.length > before);
  devices.press('tv','input');
  assert.equal(devices.panel().source,'HDMI-1');
  await idlePlayer('hdmi-after-tv-keys',true);
  devices.setPlaying(true);
  for (let i = 0; i < 4; i++) devices.press('tv','input');
  await capture('resumed-jellyfin','Playing · JellyfinTwo');
  devices.setApiOnline(false);
  await capture('offline-before-hdmi','Check player');
  devices.press('tv','input');
  await idlePlayer('hdmi-after-failed-check',true);
  devices.setApiOnline(true);
  const onHdmi = requests();
  const native = devices.keys.length;
  await delay(2300);
  assert.equal(requests(),onHdmi,'Lumo kept polling Jellyfin on HDMI.');
  assert(!hasPlayback(await ui()),'Jellyfin buttons returned on HDMI.');
  assert.equal(devices.keys.length,native,'A delayed player response sent a key on HDMI.');
  assert(!devices.sessionRequests.includes(false) && !devices.secondSessionRequests.includes(false),
    'Each API endpoint must receive only its own credential.');
  await catalog();
  await tap('Shortcuts');
  await reveal('Edit JellyfinTwo',true);
  await tap('Edit JellyfinTwo');
  await reveal(secondPage,true);
  await reveal(api+'/second',true);
  await reveal('Leave blank to keep');
  assert(!JSON.stringify(await ui()).includes(devices.secondKey),'Saved API key must stay masked.');
  await reveal('Remove server from this phone',true);
  await tap('Remove server from this phone');
  await capture('disconnect','Cancel');
  await tap('Cancel');
  await shell('input','keyevent','BACK');
  console.log('PASS: Jellyfin isolation, proxy playback, retry, toggle, Stop, seek, fallback and HDMI recovery.');
}

export async function checkHome(context) {
  const {devices, catalog, tap, ui, type, capture, shell, pkg, reveal, until, api} = context;
  const service = async () =>
    /isForeground=true|isForeground: true/.test(await shell('dumpsys','activity','services',pkg));
  const toggle = 'Keep controls active in the background';
  const background = async () => {
    await context.goRemote();
    await tap('Settings');
    await reveal('Background controls',true);
    await tap('Background controls');
    await until('background switch',async ()=>(await ui()).some(n=>n.text===toggle));
    assert(!(await ui()).some(n=>n.text==='Use SmartCast Home'));
  };
  await background();
  assert.equal((await ui()).find(n => n.text === toggle).enabled,'false');
  await context.goRemote();
  await context.hold('TV Home');
  await capture('background-idle','Use SmartCast Home');
  assert(!(await service()));
  assert(!(await ui()).some(n=>n.text===toggle),'The background preference appeared twice');
  await tap('Use SmartCast Home');
  await type('Search','nosuchapp');
  await capture('empty-home','No TV apps match.');
  await tap('Clear search');
  await type('Search','44');
  await tap('Example app 44');
  assert(!(await service()));
  await tap('Apply');
  await capture('home-changed','Example app 44');
  await background();
  await tap(toggle);
  // Android 13 added the notification request. Earlier versions start the service without it.
  if (api >= 33) {
    await tap('Don’t allow');
    await reveal('Notification settings',true);
    await capture('denied-notice','Notification settings');
  }
  await until('background service running',service);
  await shell('input','keyevent','HOME');
  const previousLaunches = devices.launched.length;
  devices.showSmartCastHome();
  await until('catalog app replaces Home in background',() =>
    devices.launched.slice(previousLaunches).some(p => p.NAME_SPACE === 5 && p.APP_ID === '44'));
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await reveal(toggle,true);
  await tap(toggle);
  await until('settings Stop',async () => !(await service()));
  if (api >= 33) await shell('pm','grant',pkg,'android.permission.POST_NOTIFICATIONS');
  await tap(toggle);
  await until('service ready',service);
  await context.goRemote();
  await tap('Next remote');
  await until('soundbar suspends service',async () => !(await service()));
  await tap('Previous remote');
  await until('TV resumes service',service);
  await catalog();
  await tap('Allow TV apps in Lumo');
  await context.goRemote();
  await context.hold('TV Home');
  // The fallback is the Home input an earlier section saved, or the TV's first input.
  const fallback = await until('fallback Home input',async () =>
    (await ui()).find(n => /^HDMI-\d$/.test(n.text ?? ''))?.text);
  await capture('input-background',fallback);
  await until('Home input uses the existing service',service);
  await shell('input','keyevent','HOME');
  const count = devices.launched.length;
  devices.showSmartCastHome();
  await until('background input replaces SmartCast',() => devices.panel().source === fallback);
  assert.equal(devices.launched.length,count,'The paused Home app launched');
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await catalog();
  await tap('Allow TV apps in Lumo');
  await context.goRemote();
  await context.hold('TV Home');
  await capture('app-home-reenabled','Example app 44');
  await shell('cmd','statusbar','expand-notifications');
  await delay(1150);
  await capture('service');
  // AOSP can collapse the silent service notification. Expose its actions first.
  const shade = await ui();
  if (!shade.some(n => n.text?.toLowerCase() === 'stop')) {
    const title = shade.find(n => n.text === 'Lumo Remote' && n.package === 'com.android.systemui')
      ?? shade.find(n => n.text === 'Lumo Remote');
    assert(title, 'No Lumo service notification');
    const y = Number(context.center(title)[1]);
    const expand = shade.filter(n => n['resource-id']?.includes('expand_button'))
      .find(n => Math.abs(Number(context.center(n)[1]) - y) < 150);
    if (expand) await context.touch(expand);
    else {
      const width = Number((await shell('wm','size')).match(/(\d+)x\d+/)[1]);
      await shell('input','tap',String(Math.round(width * 0.89)),String(y + 12));
    }
    await delay(1100);
    await capture('expanded-controls');
  }
  const action = (await ui()).find(n => n.text?.toLowerCase() === 'stop');
  await tap(action?.text ?? 'Stop');
  await until('notification Stop',async () => !(await service()));
  await shell('cmd','statusbar','collapse');
  await background();
  assert((await ui()).some(n => n.checkable === 'true' && n.checked === 'false'));
  await context.goRemote();
  await context.hold('TV Home');
  await tap('Example app 44');
  await tap('Use SmartCast Home');
  await tap('Apply');
  await capture('home-restored','Use SmartCast Home');
  await context.goRemote();
  console.log('PASS: background access, Home selection, denied notifications, service pause and both Stops.');
}
