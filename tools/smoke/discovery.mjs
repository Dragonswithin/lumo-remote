// Publish the desktop fixtures through Android DNS-SD on the disposable emulator only.
// The TV address test redirects only the guest app's local traffic to the loopback fixture.
import assert from 'node:assert/strict';
import { access } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual } from 'node:util';

const helper = 'app.lumoremote.test';
const apk = fileURLToPath(new URL('../../app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',import.meta.url));

export async function startPublisher(adb, shell) {
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  await adb('install','-t','-r','--no-streaming',apk);
  await shell('pm','grant',helper,'android.permission.ACCESS_LOCAL_NETWORK');
  await shell('cmd','deviceidle','whitelist','+'+helper);
  return async (tv, bar) => {
    const started = await shell('am','startservice','-n',helper+'/app.lumoremote.simulator.DiscoveryPublisher',
      '--ez','tv',String(tv),'--ez','bar',String(bar));
    assert(!started.includes('Error'),started);
  };
}

export async function checkMovedTv({adb, shell, pkg, identity, devices, ui, until}) {
  try { await access(apk); }
  catch (error) {
    if (error.code !== 'ENOENT') throw error;
    console.log('SKIP: build assembleDebugAndroidTest for the Android discovery check.');
    return;
  }
  const publish = await startPublisher(adb,shell);
  const saved = async () => JSON.parse(await shell('su',identity,'cat','/data/data/'+pkg+'/files/remote.json'));
  const current = state => state.devices.find(row => row.kind === 'tv' && row.id === state.selected);
  const before = await saved();
  const old = current(before);
  assert.equal(old?.host,'10.0.2.2');
  const port = String(devices.ports.tv);
  assert.equal(String(old.port),port);
  const previous = devices.pairing.length;
  const owner = ['-m','owner','--uid-owner',identity];
  const rules = (...args) => shell('su','0','iptables','-w','3',...args);
  // Only the guest's own advertisements can pass the smoke runner's inbound multicast block.
  // Existing connections to the fixture's old address must stop working too.
  const local = (await shell('ip','-4','addr','show')).match(/10\.0\.2\.\d+(?=\/)/g) ?? [];
  assert(local.length,'No emulator LAN address');
  for (const ip of new Set(local)) {
    await rules('-I','INPUT','-p','udp','--dport','5353','-s',ip,'-j','ACCEPT');
    await rules('-t','nat','-I','OUTPUT',...owner,'-d',ip,'-p','tcp','--dport',port,
      '-j','DNAT','--to-destination',old.host+':'+port);
  }
  await rules('-I','OUTPUT',...owner,'-p','tcp','--dport',port,'-m','conntrack','--ctorigdst',old.host,
    '-j','REJECT','--reject-with','tcp-reset');
  await until('old TV address unavailable',async () =>
    (await ui()).some(n => n['content-desc'] === 'TV power · Try power on'));
  await publish(true,false);
  const after = await until('automatic TV address change',async () => {
    const state = await saved();
    return local.includes(current(state)?.host) && state;
  });
  old.host = current(after).host;
  assert(isDeepStrictEqual(before,after),'The move must change only the TV address');
  const connected = async () => (await ui()).some(n => n['content-desc'] === 'TV power · Turn off');
  await until('remote recovered without another PIN',connected);
  await shell('am','force-stop',pkg);
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await until('new address survives restart',connected);
  assert.equal(devices.pairing.length,previous);
  console.log('PASS: automatic TV rediscovery after an address change, saved remote and restart.');
}
