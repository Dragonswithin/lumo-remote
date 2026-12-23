// Connects the visible emulator to the loopback fixtures and the desktop simulator controls.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { startWizardWifi } from './wizardWifi.mjs';
import { startPublisher } from './discovery.mjs';

export async function desktopWizard({adb, shell, pkg, emulator, devices, identity, sync, api}) {
  const publish = await startPublisher(adb,shell,api);
  const launch = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  devices.factoryReset('tv');
  devices.factoryReset('bar');
  const updateWifi = await startWizardWifi({shell, devices, identity, sync});
  await launch();
  const panel = spawn('python3',[fileURLToPath(new URL('./wizard_panel.py',import.meta.url))],
    {stdio:['pipe','pipe','inherit']});
  const commands = createInterface({input:panel.stdout});
  let last = '', notice = '', wifiNotice = '', running = true, requestedNetwork = null;
  function draw() {
    const state = JSON.stringify({...devices.panel(), notice:notice || wifiNotice});
    if (state !== last && !panel.stdin.destroyed) {
      panel.stdin.write(state+'\n');
      last = state;
    }
  }
  panel.stdin.on('error', error => { if (error.code !== 'EPIPE') console.error(error.message); });
  async function observe() {
    let advertised;
    while (running) {
      const target = requestedNetwork;
      requestedNetwork = null;
      try {
        wifiNotice = await updateWifi(target);
      } catch (error) {
        // The emulator shuts down its private radio service before its window exits.
        if (error.cause?.code === 'ECONNREFUSED') await delay(2000);
        throw error;
      }
      const {links, phoneNetwork} = devices.panel();
      const tv = phoneNetwork === 'home' && links.tv.reachable;
      const bar = phoneNetwork === 'home' && links.bar.reachable;
      const mask = Number(tv) + 2 * Number(bar);
      if (mask !== advertised) {
        await publish(tv,bar);
        advertised = mask;
      }
      draw();
      await delay(150);
    }
  }
  async function interact() {
    for await (const line of commands) {
      const [command, kind, control, enabled] = line.split(' ');
      if (command === 'press') devices.press(kind, control);
      else if (command === 'link') devices.setLink(kind, control, enabled === 'on');
      else if (command === 'save') devices.saveTestWifi(kind);
      else if (command === 'forget') devices.forgetWifi(kind);
      else if (command === 'factory-reset') devices.factoryReset(kind);
      else if (command === 'phone') {
        if (kind === 'home' || devices.panel().links[kind].hotspot) requestedNetwork = kind;
      } else if (command === 'reset') {
        notice = 'Restarting setup…';
        draw();
        assert.equal(await shell('pm','clear',pkg),'Success');
        requestedNetwork = 'home';
        await launch();
        notice = '';
      }
      draw();
    }
  }
  try {
    await Promise.race([once(emulator,'exit'),once(panel,'exit'),interact(),observe()]);
  } finally {
    running = false;
    commands.close();
    panel.kill();
  }
}
