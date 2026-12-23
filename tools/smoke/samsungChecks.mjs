// Adds a simulated Samsung TV through the app's "Add a TV" screen: recognition by address, a Deny,
// then Allow, and the saved pairing. It restores the saved remotes afterwards. The simulated
// SmartCast devices share the emulator's host address, so they are out of reach during this check.
import assert from 'node:assert/strict';

export async function checkSamsung({shell, pkg, identity, ui, until, tap, type, reveal, devices, samsung}) {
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
    await until('TV search ends',() => shows('Enter IP address'),60000);
    await tap('Enter IP address');
    await type('TV IP address','10.0.2.2');
    samsung.prompt('deny');
    await tap('Show PIN on TV');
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
  } finally {
    await shell('am','force-stop',pkg);
    await own('mv',path+'.before-samsung',path);
    devices.setPhoneNetwork('home');
    samsung.prompt('allow');
    await start();
  }
}
