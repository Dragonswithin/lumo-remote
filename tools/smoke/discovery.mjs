// Publish the desktop fixtures through Android DNS-SD on the disposable emulator only.
// Address tests redirect only the guest app's local traffic to the loopback fixtures.
import assert from 'node:assert/strict';
import { access } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const helper = 'app.lumoremote.test';
const apk = fileURLToPath(new URL('../../app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',import.meta.url));

export async function publisherAvailable() {
  try { await access(apk); return true; }
  catch (error) {
    if (error.code !== 'ENOENT') throw error;
    console.log('SKIP: build assembleDebugAndroidTest for the Android discovery check.');
    return false;
  }
}

export async function installTestApp(adb, shell) {
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  await adb('install','-t','-r','--no-streaming',apk);
  return helper;
}

export async function startPublisher(adb, shell, api) {
  await installTestApp(adb,shell);
  // Android 17 added this permission. Earlier versions let any app advertise on the LAN.
  if (api >= 37) await shell('pm','grant',helper,'android.permission.ACCESS_LOCAL_NETWORK');
  await shell('cmd','deviceidle','whitelist','+'+helper);
  return async (tv, bar, nativeBar = false, samsung = false) => {
    const started = await shell('am','startservice','-n',helper+'/app.lumoremote.simulator.DiscoveryPublisher',
      '--ez','tv',String(tv),'--ez','bar',String(bar),'--ez','nativeBar',String(nativeBar),
      '--ez','samsung',String(samsung));
    assert(!started.includes('Error'),started);
  };
}

export async function checkMovedDevices({adb, shell, pkg, identity, devices, ui, until, tap, api, goRemote}) {
  if (!await publisherAvailable()) return;
  // The preceding section can leave Shortcuts open. Recovery runs on the visible handset.
  await goRemote();
  const publish = await startPublisher(adb,shell,api);
  const path = '/data/data/'+pkg+'/files/remote.json';
  const own = (...args) => shell('su',identity,...args);
  const start = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  const visible = async label => (await ui()).some(n => n['content-desc'] === label || n.text === label);
  const previous = devices.pairing.length;
  const keys = devices.keys.length;
  const writes = devices.audioWrites.length;
  const owner = ['-m','owner','--uid-owner',identity];
  const rules = (...args) => shell('su','0','iptables','-w','3',...args);
  // Only the guest's own advertisements can pass the smoke runner's inbound multicast block.
  const local = (await shell('ip','-4','addr','show')).match(/10\.0\.2\.\d+(?=\/)/g) ?? [];
  assert(local.length,'No emulator LAN address');
  for (const ip of new Set(local))
    await rules('-I','INPUT','-p','udp','--dport','5353','-s',ip,'-j','ACCEPT');

  async function disconnect(kind, silent = false) {
    const port = devices.ports[kind];
    const host = devices.lastHost[kind];
    assert.equal(host,'10.0.2.2');
    for (const ip of new Set(local))
      await rules('-t','nat','-I','OUTPUT',...owner,'-d',ip,'-p','tcp','--dport',String(port),
        '-j','DNAT','--to-destination',host+':'+port);
    // Also block existing pooled connections. A silent loss outlasts the TV's volume poll.
    await rules('-I','OUTPUT',...owner,'-p','tcp','--dport',String(port),'-m','conntrack','--ctorigdst',host,
      '-j',...(silent ? ['DROP'] : ['REJECT','--reject-with','tcp-reset']));
  }
  const verifyMove = (kind,timeout = 30000) => until('automatic '+kind+' address change',
    () => local.includes(devices.lastHost[kind]),timeout);

  const connected = () => visible('TV power · Turn off');
  await until('TV connected before the address change',connected);
  await disconnect('tv');
  await until('old TV address unavailable',() => visible('TV power · Try power on'));
  await publish(true,false);
  await verifyMove('tv');
  await until('remote recovered without another PIN',connected);
  await shell('am','force-stop',pkg);
  await publish(false,false);
  await start();
  await until('new address survives restart',connected);
  console.log('PASS: automatic TV rediscovery after an address change, saved remote and restart.');

  // Save a second starting point for the same outage with the soundbar remote selected.
  await tap('Next remote');
  const barReady = () => visible('Soundbar power · Standby');
  await until('soundbar ready',barReady);
  await own('cp',path,path+'.before-move');
  await tap('Previous remote');
  // The meter reads its level out as a state description, which uiautomator dumps leave out.
  // Its presence shows the route, and requests at the new address prove the bar came back. The
  // longer wait covers the silent timeout that used to show as a meter without a reading.
  const meter = () => visible('Volume · Soundbar');
  await until('TV soundbar meter before outage',meter);
  await disconnect('bar',true);
  await publish(true,true);
  await verifyMove('bar',60000);
  await until('soundbar meter kept without switching remotes',meter);
  assert(await connected());
  console.log('PASS: linked soundbar rediscovery after a silent timeout while TV controls stay connected.');

  await publish(true,false);
  await shell('am','force-stop',pkg);
  await own('mv',path+'.before-move',path);
  devices.lastHost.bar = '';
  await start();
  await until('old soundbar address unavailable',() =>
    visible('Soundbar unavailable. Check its power and network connection.'));
  await publish(true,false,true);
  await verifyMove('bar');
  await until('soundbar controls recovered',barReady);
  await shell('am','force-stop',pkg);
  await publish(false,false);
  await start();
  await until('saved soundbar address survives restart',barReady);
  assert.equal(devices.pairing.length,previous);
  assert.equal(devices.keys.length,keys);
  assert.equal(devices.audioWrites.length,writes);
  console.log('PASS: SmartCast-only soundbar recovers at start and stays connected without sending commands.');
}
