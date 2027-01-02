// Verify a 1.11.0 upgrade on the runner's disposable emulator. Pair through the old screens,
// keep its app data, then exercise the same two simulated remotes with encrypted storage.
// Both APKs must have the same signer. No pairing credentials leave the app or the fixtures.
import assert from 'node:assert/strict';
import { switchState, checkDamagedFile } from './resilience.mjs';
import { expectSamsungWake } from './samsungNetwork.mjs';

export async function checkUpgrade(context,apk,connectByAddress) {
  const {shell,pkg,adb,identity,devices,samsung,tap,type,until,ui,hold,goRemote,labelMatches,reveal} = context;
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  const version = async () => (await shell('dumpsys','package',pkg)).match(/versionCode=(\d+)/)?.[1];
  assert.equal(await version(),'25');
  const dir = '/data/data/'+pkg;
  const file = dir+'/files/remote.json';
  const own = (...args) => shell('su',identity,...args);
  const oldId = () => own('grep','-c','device_id',dir+'/shared_prefs/tv_pairing.xml','||','true');
  const open = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  const visible = label => until(label,async () => (await ui()).some(n =>
    labelMatches(n,label,true) && n.enabled === 'true'),60000);
  await connectByAddress();
  await type('TV pairing PIN','0123',false,false);
  await visible('Open TV remote');
  await tap('Add another device');
  await reveal('Add a TV');
  await tap('Add a TV');
  devices.setPhoneNetwork('none');
  await connectByAddress();
  await tap('Open TV remote');
  await visible('TV power · Turn off');
  await hold('TV power · Turn off');
  const auto = 'Turn on when Lumo opens';
  await tap(auto);
  await until('old automatic wake enabled',async () => switchState(await ui(),auto) === 'true');
  await shell('am','force-stop',pkg);
  assert.equal(await own('head','-c','1',file),'{');
  assert.equal(await oldId(),'1');
  assert.equal(samsung.tokens().length,1);
  const challenges = devices.pairing.length;
  samsung.prompt('deny');
  samsung.info.device.PowerState = 'off';
  devices.setPhoneNetwork('home');
  await adb('install','-r','--no-streaming',apk);
  assert(Number(await version()) > 25);
  assert.equal((await shell('pm','list','packages','-U',pkg)).match(/uid:(\d+)/)[1],identity);
  await expectSamsungWake(context,null,async () => {
    // Deny the first staged write on this disposable AVD. Keep the original readable so
    // startup must handle a write failure after reading the two existing pairings.
    const files = dir+'/files';
    const mode = await own('stat','-c','%a',files);
    assert.match(mode,/^[0-7]{3,4}$/);
    const stamp = () => own('sha256sum',file);
    const before = await stamp();
    try {
      await own('chmod','500',files);
      await open();
      await visible('Try again');
      assert.equal(await stamp(),before,'The failed upgrade changed the previous file');
      assert.equal(await oldId(),'1');
    } finally {
      await own('chmod',mode,files);
    }
    await tap('Try again');
    await visible('TV power · Set up wake');
    console.log('PASS: failed staged write kept the old record and installation ID, and retry succeeded.');
    await tap('TV power · Set up wake');
    await visible('Allow network wake');
    const rows = await ui();
    assert.equal(switchState(rows,'Allow network wake'),'false');
    assert.equal(switchState(rows,auto),'true');
    assert(rows.some(n => n.text?.includes('Automatic wake stays paused')));
  });
  assert.equal(await own('head','-c','11',file),'LumoRemote\x01');
  assert.equal(await oldId(),'0');
  assert(!(await own('ls',dir+'/files')).includes('remote.json.upgrade'));
  await tap(auto);
  await until('paused preference removable without permission',async () => switchState(await ui(),auto) === 'false');
  await goRemote();
  await shell('am','force-stop',pkg);
  samsung.info.device.PowerState = 'on';
  await open();
  await visible('TV power · Turn off');
  await tap('Volume up');
  await until('Samsung approval survived restart',() => samsung.keys.at(-1)?.key === 'KEY_VOLUP');
  assert.equal(samsung.tokens().length,1);
  await tap('Previous remote');
  await visible('Menu');
  const keys = devices.keys.length;
  await tap('Up');
  await until('SmartCast approval survived restart',() => devices.keys.length > keys);
  assert.deepEqual(devices.keys.at(-1),['tv',3,8]);
  assert.equal(devices.pairing.length,challenges);
  console.log('PASS: upgraded 1.11.0, encrypted both remotes and kept previous automatic wake paused.');
  await checkDamagedFile(context);
}
