// Use only the disposable AVD and the TV fixture. Lumo never accepts the SmartCast terms.
import assert from 'node:assert/strict';

const review = 'Review terms on TV';
const pending = 'The TV still requires acceptance. You can close this guide and finish later.';
const confirmed = 'The TV confirmed acceptance. TV apps are available.';

export async function checkSetupTerms({devices, capture, tap, until, ui}) {
  const before = devices.keys.length;
  await tap(review);
  await capture('setup-terms','Show SmartCast');
  await tap('Check again');
  await until('pending terms at pairing',async () => (await ui()).some(n => n.text === pending));
  await tap('Close');
  assert.equal(devices.keys.length,before,'Reviewing the status sent a key');
  assert.equal(devices.panel().termsAccepted,false);
  assert.equal(devices.panel().source,'HDMI-1');
  console.log('PASS: setup offers a read-only terms check and can be skipped without changing inputs.');
}

export async function checkTerms(context, tvLabel = 'Open YouTube on TV', phoneLabel) {
  const {devices, capture, ui, shell, tap, touch, until, goRemote, catalog, labelMatches} = context;
  const launches = devices.launched.length;
  const keys = devices.keys.length;
  const button = (label, enabled) => until(label+' enabled='+enabled, async () =>
    (await ui()).find(n => labelMatches(n,label,true) && n.enabled === String(enabled)));
  await button('TV Home',true);
  if (phoneLabel) await button(phoneLabel,true);
  const remote = await until('terms hide TV pins', async () => {
    const nodes = await ui();
    return nodes.some(n => labelMatches(n,'TV Home',true)) &&
      !nodes.some(n => labelMatches(n,tvLabel,true)) && nodes;
  });
  for (const label of [review,tvLabel,'Pin apps to this remote'])
    assert(!remote.some(n => labelMatches(n,label,true)),'Handset still shows '+label);
  assert(!remote.some(n => n.text?.includes('accept the SmartCast terms')));
  await capture(phoneLabel ? 'terms-shortcuts' : 'terms-remote');
  if (!phoneLabel) {
    await tap('Settings');
    await tap('TV privacy');
    await button('Verified private · 3 of 3',true);
    await context.reveal('Refresh',true);
    await capture('privacy-pending','SmartCast terms · Not accepted');
    assert(!(await ui()).some(n => n.text === 'Factory reset options'));
    assert.equal(devices.panel().termsAccepted,false);
    await goRemote();
  }
  await context.hold('TV Home');
  await button('Home input',true);
  await button('HDMI-1',true);
  await capture('terms-home');
  devices.showSmartCastHome();
  await until('pending terms return to the Home input',() => devices.panel().source === 'HDMI-1');
  await catalog();
  await button(review,true);
  assert(!(await ui()).some(n => ['Home app','Home input'].includes(n.text)),'Apps still links the Home choice');
  await capture('terms-apps');
  await tap(phoneLabel ? 'Shortcuts' : 'On the Remote');
  const blocked = await button(tvLabel,false);
  await touch(blocked);
  if (phoneLabel) await button(phoneLabel,true);
  await capture(phoneLabel ? 'terms-web' : 'terms-pins',review);
  await tap(review);
  if (!phoneLabel) {
    try {
      await shell('wm','user-rotation','lock','1');
      await until('guide in landscape',async () => {
        const nodes = await ui();
        return nodes.some(n => n.text === 'SmartCast setup') &&
          !nodes.some(n => labelMatches(n,'Back on TV',true));
      });
      await tap('Check again');
      await capture('terms-landscape',pending);
    } finally { await shell('wm','user-rotation','lock','0'); }
    await until('guide in portrait',async () => (await ui()).some(n => labelMatches(n,'Back on TV',true)));
  }
  assert.equal(devices.keys.length,keys,'Lumo sent a key before the user chose to switch inputs');
  await tap('Show SmartCast');
  await until('SmartCast on fixture',() => devices.panel().source === 'SmartCast');
  await tap('Menu');
  await tap('OK');
  await tap('OK');
  await until('TV offers Skip first',() => devices.panel().termsScreen.includes('Skip'));
  assert.equal(devices.panel().termsAccepted,false);
  await tap('Left');
  await tap('OK');
  await until('TV accepted simulated choice',() => devices.panel().termsAccepted);
  if (!phoneLabel) {
    await tap('Check again');
    await capture('terms-ready',confirmed);
  }
  await tap('Close');
  await button(tvLabel,true);
  assert(!(await ui()).some(n => n.text === review));
  await goRemote();
  await button(tvLabel,true);
  assert.equal(devices.launched.length,launches,'Blocked app or custom Home launched');
  devices.press('tv','input');
  assert.equal(devices.panel().source,'HDMI-1');
  console.log('PASS: pending terms gate '+(phoneLabel ? 'TV web shortcuts independently of phone links' :
    'TV pins and custom Home until the TV confirms acceptance')+'.');
}

// The switch and input belong to the selected TV. No app launch or SmartCast key is needed.
export async function checkTvAppSwitch(context, tvLabel, phoneLabel) {
  const {devices,ui,until,capture,shell,pkg,tap,catalog,goRemote,labelMatches} = context;
  const launches = devices.launched.length;
  const keys = devices.keys.length;
  const toggle = 'Allow TV apps in Lumo';
  const button = (label, enabled = true) => until(label+' enabled='+enabled, async () =>
    (await ui()).find(n => labelMatches(n,label,true) && n.enabled === String(enabled)));
  const source = name => until('TV on '+name, () => devices.panel().source === name);
  const previousColor = {...devices.hdmiColor};
  assert(devices.panel().termsAccepted);
  await catalog();
  await tap(toggle);
  await capture('tv-apps-off');
  await goRemote();
  await context.hold('TV Home');
  await button('Home input');
  await tap('HDMI-1');
  await capture('home-input-picker','HDMI-2');
  assert(!(await ui()).some(n => n.text === 'SmartCast' || n.text?.includes('UHD')));
  await tap('HDMI-2');
  await tap('Apply');
  await button('HDMI-2');
  assert.equal(devices.panel().source,'HDMI-1','Choosing a destination changed the current input');
  await goRemote();
  await button(phoneLabel);
  assert(!(await ui()).some(n => [tvLabel,review].some(label => labelMatches(n,label,true))));
  await tap('TV Home');
  await source('HDMI-2');
  devices.showSmartCastHome();
  await source('HDMI-2');
  await shell('am','force-stop',pkg);
  devices.showSmartCastHome();
  await shell('am','start','-W','-n',pkg+'/.MainActivity');
  await source('HDMI-2');
  await button(phoneLabel);
  await catalog();
  await tap('Shortcuts');
  await button(tvLabel,false);
  await button(phoneLabel);
  await tap('Back to Apps');
  await tap(toggle);
  await goRemote();
  await context.hold('TV Home');
  await button('Home app');
  await goRemote();
  await button(tvLabel);
  assert.equal(devices.keys.length,keys);
  assert.equal(devices.launched.length,launches);
  assert.deepEqual(devices.hdmiColor,previousColor);
  assert(devices.panel().termsAccepted);
  console.log('PASS: per-TV switch, hidden pins, phone links and Home input persist across restart without changing UHD.');
}
