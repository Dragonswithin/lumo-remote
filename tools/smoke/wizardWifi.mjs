// Coordinates the disposable emulator's real Wi-Fi associations and guest-only traffic rules.
// Access to the internet follows the Android network ID of the home SSID, including when the
// user switches radios in Android Settings or Lumo's system network picker.
import assert from 'node:assert/strict';
import { setTimeout as delay } from 'node:timers/promises';
import { networkNames } from './devices.mjs';

async function connectPhone(shell, kind) {
  // Hex encoding keeps spaces in both setup SSIDs intact through adb shell.
  const ssid = Buffer.from(networkNames[kind]).toString('hex');
  const disableAutojoin = kind === 'home' ? [] : ['-d'];
  await shell('cmd','wifi','connect-network',ssid,'open','-x','-r','none',...disableAutojoin);
}

async function homeNetwork(shell) {
  const info = await shell('dumpsys connectivity | grep -F NetworkAgentInfo | grep -F wlan0 | head -4');
  const home = info.split('\n').find(line => line.includes('SSID: "' + networkNames.home + '"') &&
    line.includes('InterfaceName: wlan0') && line.includes('0.0.0.0/0'));
  return home?.match(/NetworkAgentInfo\{network\{(\d+)\}/)?.[1];
}

async function restrictTraffic(shell, identity, ports) {
  const rules = (...args) => shell('su','0','iptables','-w','3',...args);
  await shell('svc','data','disable');
  await shell('su','0','ip6tables','-w','3','-I','OUTPUT','!','-o','lo','-j','REJECT');
  await rules('-N','LumoWifi');
  await rules('-N','LumoRoute');
  await rules('-N','LumoHome');
  // Android needs to acquire and renew its lease before it can use any device route.
  for (const address of ['255.255.255.255','10.0.2.2'])
    await rules('-A','LumoWifi','-o','wlan0','-d',address,'-p','udp','--sport','68','--dport','67','-j','RETURN');
  await rules('-A','LumoWifi','-o','wlan0','-j','LumoRoute');
  await rules('-A','LumoWifi','-j','REJECT');
  await rules('-I','OUTPUT','!','-o','lo','-j','LumoWifi');

  // DNS-SD is published by Android outside Lumo's UID. Keep home discovery inside the AVD.
  await rules('-I','INPUT','-p','udp','--dport','5353','!','-s','10.0.2.0/24','-j','DROP');
  await shell('su','0','ip6tables','-w','3','-I','INPUT','-p','udp','--dport','5353','-j','DROP');

  const owner = ['-m','owner','--uid-owner',identity];
  for (const [kind, port] of [['tv',7345], ['bar',9000]]) {
    await rules('-t','nat','-I','OUTPUT',...owner,'-d','10.0.2.0/24','-p','tcp','--dport',String(port),
      '-j','DNAT','--to-destination','10.0.2.2:' + ports[kind]);
  }

  // Keep Lumo away from the host LAN even when Android uses a working internet route.
  for (const subnet of ['10.0.0.0/8','172.16.0.0/12','192.168.0.0/16','169.254.0.0/16'])
    await rules('-A','LumoHome',...owner,'-d',subnet,'-j','REJECT');
  await rules('-A','LumoHome','-j','ACCEPT');

  // Flushing just our route chain leaves the default rejection in force during handoffs.
  return async (kind, netId) => {
    await rules('-F','LumoRoute');
    if (kind === 'none') return;
    const targets = kind === 'home' ? [ports.tv, ports.bar] : [ports[kind]];
    await rules('-A','LumoRoute',...owner,'-d','10.0.2.2','-p','tcp','-m','multiport',
      '--dports',targets.join(','),'-j','ACCEPT');
    if (kind !== 'home') return;
    await rules('-A','LumoRoute','-p','udp','-d','224.0.0.251','--dport','5353','-j','ACCEPT');
    await rules('-A','LumoRoute','-m','mark','--mark',netId + '/65535','-j','LumoHome');
  };
}

export async function startWizardWifi({shell, devices, identity, sync}) {
  const route = await restrictTraffic(shell, identity, devices.ports);
  devices.setPhoneNetwork('none');
  let active = 'none', homeId, nextCheck = 0;
  let pending, pendingUntil;

  async function update(requested) {
    const {links, phoneNetwork} = devices.panel();
    const {associated, changed} = await sync(links);
    if (changed) await shell('cmd','wifi','start-scan');
    const lostHotspot = links[active] && (!links[active].hotspot || phoneNetwork === 'none');
    if (lostHotspot) requested ??= 'home';
    const switching = requested !== associated && (requested === 'home' || links[requested]?.hotspot);
    const connected = switching ? undefined : associated;
    // Netsim sees the radio association before Android has assigned a network and a default
    // route. Keep the phone disconnected during this gap, then install the home rule first.
    let id = connected === 'home' ? homeId : undefined;
    if (connected === 'home' && (!id || Date.now() >= nextCheck)) {
      id = await homeNetwork(shell);
      nextCheck = Date.now() + 3000;
    }
    const kind = id ? 'home' : links[connected]?.hotspot ? connected : 'none';
    if (kind !== active || id !== homeId) {
      await route(kind, id);
      active = kind;
      homeId = id;
    }
    devices.setPhoneNetwork(kind);
    // Drop the previous network's rules before Android starts a panel-requested change.
    if (switching) {
      pending = requested;
      pendingUntil = Date.now() + 20000;
      if (!associated) await shell('svc','wifi','enable');
      await connectPhone(shell, requested);
    }
    if (pending === kind || Date.now() > pendingUntil) pending = null;
    return pending ? 'Connecting to ' + networkNames[pending] + '…' : '';
  }

  await update('home');
  const deadline = Date.now() + 45000;
  while (!homeId && Date.now() < deadline) {
    await delay(150);
    await update();
  }
  assert(homeId, 'Could not join the simulated home Wi-Fi.');
  return update;
}
