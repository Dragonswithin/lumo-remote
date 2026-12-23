// Adds a simulated Samsung TV through the app's "Add a TV" screen: recognition by address, a TV that
// takes no phone remotes, a Deny, then Allow, and the saved pairing. Then it uses the TV's remote:
// keys, typing, the apps of an older and a newer TV, and the power state. It restores the saved
// remotes afterwards. The simulated SmartCast devices share the emulator's host address, so they
// are out of reach during this check.
import assert from 'node:assert/strict';

export async function checkSamsung({
  shell, pkg, identity, ui, until, tap, touch, type, reveal, capture, devices, samsung,
}) {
  const path = '/data/data/'+pkg+'/files/remote.json';
  const own = (...args) => shell('su',identity,...args);
  const saved = async () => JSON.parse(await own('cat',path));
  const shows = async text => (await ui()).some(n => [n.text, n['content-desc']].some(v => v?.includes(text)));
  const start = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  await shell('am','force-stop',pkg);
  const before = (await saved()).devices;
  await own('cp',path,path+'.before-samsung');
  devices.setPhoneNetwork('none');
  try {
    await start();
    await tap('Settings');
    await reveal('Paired devices');
    await tap('Paired devices');
    await reveal('Add a TV');
    await tap('Add a TV');
    // The search result can move the button while it is being tapped, so tap until the field opens.
    await until('the address field opens',async () => {
      if (await shows('TV IP address')) return true;
      if (await shows('Enter IP address')) await tap('Enter IP address').catch(() => {});
      return false;
    },90000);
    await type('TV IP address','10.0.2.2');
    samsung.prompt('block');
    await tap('Show PIN on TV');
    // The app must not wait out its minute for a prompt that this TV never shows.
    await until('a TV that ends the request is explained',() => shows('may not accept phone remotes'),30000);
    samsung.prompt('deny');
    await tap('Try again');
    await until('the refusal is explained',() => shows('The TV refused Lumo Remote'),60000);
    assert(await shows('QN00TEST'),'The Allow step should name the TV model');
    assert.equal((await saved()).devices.length,before.length,'A refused TV must not be saved');
    samsung.prompt('wait');
    await tap('Try again');
    await until('the TV shows its prompt',() => samsung.pending() > 0,60000);
    assert(await shows('Waiting for Allow on the TV'));
    assert.equal((await saved()).devices.length,before.length,'Nothing is saved before Allow');
    samsung.answer(true);
    await until('the Samsung TV is saved',async () => (await saved()).devices.length === before.length + 1,60000);
    const row = (await saved()).devices.find(device => device.maker === 'samsung');
    assert.equal(row.kind,'tv');
    assert.equal(row.port,samsung.port);
    assert.equal(row.model,'QN00TEST');
    assert.match(row.pin,/^[0-9a-f]{64}$/);
    assert(samsung.tokens().includes(row.auth),'The saved token should be the one the TV handed out');
    assert(samsung.names.every(name => name === 'Lumo Remote'));
    for (const absent of ['privacy_setup','serial','shortcuts']) assert(!(absent in row),absent+' belongs to SmartCast TVs');
    assert.equal(samsung.keys.length,0,'Pairing must not press keys');
    await until('the saved TV is listed',() => shows('QN00TEST'));
    console.log('PASS: a Samsung TV is recognised by address, refused on Deny, and saved with its token after Allow.');

    // The paired TV is selected, so a fresh start opens its remote.
    await shell('am','force-stop',pkg);
    const earlier = samsung.readings.length;
    await start();
    const sent = name => samsung.keys.some(({key, action}) => key === name && action === 'Click');
    // Keys stay off until the first power reading says the TV is on.
    await until('Home reaches the TV',async () => { await tap('TV Home'); return sent('KEY_HOME'); },60000);
    for (const [label, key] of [['Volume up','KEY_VOLUP'],['Mute','KEY_MUTE'],['Up','KEY_UP'],['OK','KEY_ENTER'],
      ['Back on TV','KEY_RETURN'],['Menu','KEY_MENU'],['Play','KEY_PLAY']]) {
      await reveal(label,true);
      await tap(label);
      await until(label+' reaches the TV',() => sent(key));
    }
    assert.deepEqual(samsung.tokens(),[row.auth],'Opening the remote must reuse the saved token');
    await capture('samsung-remote','TV Home');
    await reveal('Keyboard',true);
    await type('Keyboard','abc');
    await until('typed text reaches the TV',() => samsung.typed.at(-1) === 'abc');
    // The TV replaces its whole field, so a second keyboard session must not bring back the first.
    await type('Keyboard','x');
    await until('a new session starts with an empty field',() => samsung.typed.at(-1) === 'x');
    assert(!samsung.typed.includes('abcx'),'Text from an earlier field was sent again');
    for (const absent of ['SmartCast devices','CURRENT INPUT:','Picture mode'])
      assert(!(await shows(absent)),absent+' needs a SmartCast TV');
    const readings = samsung.readings.slice(earlier);
    assert(readings.length > 3 && new Set(readings).size === 1,'Power readings must share one connection: '+readings);
    const openApps = async (label, name) => {
      await tap('Apps');
      await until(label,() => shows('Open '+name+' on TV'),30000);
    };
    samsung.setNewer(true);
    await openApps('a silent TV is asked about common apps','YouTube');
    assert(await shows('Open Netflix on TV'));
    assert(!(await shows('Open Hulu on TV')),'An app the TV does not have must not be offered');
    assert(await shows('Lumo lists the common apps it knows'));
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
    await tap('Back to Remote');
    await until('the remote is back',() => shows('TV Home'));
    console.log('PASS: Samsung apps come from the TV or from the common apps it has, and open either way.');

    samsung.info.device.PowerState = 'standby';
    await until('standby is shown',() => shows('TV power · Turn on'),30000);
    const pressed = samsung.keys.length;
    const home = (await ui()).find(n => n['content-desc'] === 'TV Home');
    assert.equal(home?.enabled,'false','Home should be disabled while the TV is in standby');
    await touch(home);
    await capture('samsung-standby','TV power · Turn on');
    assert.equal(samsung.keys.length,pressed,'Keys must stay off while the TV is in standby');
    samsung.info.device.PowerState = 'on';
    await until('power on is shown',() => shows('TV power · Turn off'),30000);
    console.log('PASS: the Samsung remote sends keys and typed text over one channel and follows the TV\'s power state.');
  } catch (error) {
    // The cleanup below restarts the app, so keep the screen the check failed on.
    await capture('samsung-failed').catch(() => {});
    throw error;
  } finally {
    await shell('am','force-stop',pkg);
    await own('mv',path+'.before-samsung',path);
    devices.setPhoneNetwork('home');
    samsung.prompt('allow');
    await start();
  }
}
