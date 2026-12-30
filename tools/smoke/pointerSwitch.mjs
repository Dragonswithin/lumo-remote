// Called only after bluetooth_screens.mjs verifies the disposable API 37 AVD, isolated
// network and paired virtual TV. Keep the simulator's counters and release order in RAM.
import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';

export async function checkPointerSwitch({devices,pointer,shell,pkg,until,back,radio},instrument) {
  const services = 'enabled_accessibility_services';
  const talkback = 'com.google.android.marvin.talkback/.TalkBackService';
  const original = devices.controls.request;
  let serviceChanged = false, lastRead = 0, gapMs = 0, fault;
  let refused = false, released = false, rechecked = false;
  await shell('am','force-stop',pkg);
  // Exclude discovery by the launcher visit before am instrument creates its own visit.
  assert.equal(pointer.counts.packets,0);
  pointer.counts.gets = 0;
  const route = radio ? 'bluetooth' : 'wifi';
  devices.controls.request = function(bar,path,method,body,le) {
    if (!bar && path === '/test/pointer-counts' && method === 'GET') {
      if (le !== radio) fault ??= 'wrong counter route';
      return {ITEM:{...pointer.snapshot(),backs:back[route],gapMs,bluetooth:le}};
    }
    if (!bar && path === '/lumo/pointer') {
      if (le !== radio) fault ??= 'wrong pointer route';
      if (method === 'GET') {
        const now = performance.now();
        gapMs = Math.round(now-lastRead);
        lastRead = now;
        if (refused && !rechecked) {
          if (!released || devices.panel().source !== 'HDMI-1') fault ??= 'read before release';
          rechecked = true;
        }
      } else if (method === 'PUT') {
        const events = body.EVENTS;
        // First click, interrupted drag, second click, then another stationary drag.
        // Refuse its first heartbeat without accepting the sequence or resetting the timer.
        if (!refused && pointer.counts.D1 === 4 && pointer.snapshot().held && events.length === 0) {
          devices.selectSource('HDMI-1');
          refused = true;
          return {STATUS:{RESULT:'BLOCKED'}};
        }
        if (refused && !rechecked) {
          if (released || events.length !== 1 || events[0].T !== 'X') fault ??= 'expected release after refusal';
          released = true;
        }
        if (devices.panel().source !== 'Lumo Hub' && events.some(event => event.T !== 'X'))
          fault ??= 'gesture on HDMI';
      }
    }
    return original.call(this,bar,path,method,body,le);
  };
  try {
    if (radio) {
      await shell('svc','wifi','disable');
      await until('virtual Wi-Fi off',async () =>
        !(await shell('ip','-4','addr','show','wlan0').catch(() => '')).includes('inet '),10000);
    }
    const enabled = await shell('settings','get','secure',services);
    assert(enabled === 'null','Use a fresh AVD without enabled accessibility services.');
    await shell('settings','put','secure',services,talkback);
    serviceChanged = true;
    await delay(4000);
    if ((await shell('dumpsys','window')).split('\n').some(line =>
      line.includes('mCurrentFocus') && line.includes('GrantPermissionsActivity'))) {
      await shell('input','keyevent','KEYCODE_BACK');
      await delay(1000);
    }
    const log = await instrument();
    for (const line of log.split(/\r?\n/)) {
      if (/^INSTRUMENTATION_(STATUS|RESULT): (stage|result|line|failure|noteSignals|noteLabels|\w+Ms)=[-A-Za-z0-9 ]+$/.test(line))
        console.log(line);
    }
    console.log('Pointer switch',route,'refused='+Number(refused),'released='+Number(released),
      'rechecked='+Number(rechecked),'fault='+(fault ?? 'none'));
    assert.match(log,/^INSTRUMENTATION_RESULT: result=PASS/m);
    assert.match(log,/^INSTRUMENTATION_CODE: -1/m);
    assert(!fault && refused && released && rechecked);
    const {held,lastX,expired,duplicate,invalid,D1,U1,D2,U2,M,W} = pointer.snapshot();
    assert(!held && lastX && !expired && !duplicate && !invalid && !D2 && !U2 && !M && !W);
    assert.equal(D1,5);
    assert.equal(U1,3);
    assert.equal(back[route],5);
    assert.equal(back[radio ? 'wifi' : 'bluetooth'],0);
    console.log('PASS closed discovery, disabled note, timer and key refresh, held release, refusal and recovery.');
  } finally {
    devices.controls.request = original;
    if (serviceChanged) await shell('settings','delete','secure',services);
    if (radio) await shell('svc','wifi','enable');
  }
}
