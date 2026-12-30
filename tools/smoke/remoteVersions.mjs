// Run from the isolated bluetooth_screens.mjs fixture with LUMO_VERSION_CHECK=1,
// LUMO_LIBRARY=1 LUMO_POINTER=1 and, on API 34+, LUMO_PERMISSION_TEST=1 LUMO_LIBRARY_BT=1.
// Use a fresh AVD with the two debug APKs.
// The test changes only its virtual radios and permissions.
import assert from 'node:assert/strict';
import {writeFile,rm} from 'node:fs/promises';
import {join} from 'node:path';

const option = 'Control without Wi-Fi';
const allowed = 'Using Wi-Fi.';
const denied = 'Allow Nearby devices in app settings.';
const permission = 'android.permission.BLUETOOTH_CONNECT';

export async function checkVersion({api,shell,ui,until,pkg,scratch,back,pointer,sync}) {
  const key = value => shell('input','keyevent','KEYCODE_'+value);
  const match = (node,label) => node.text === label || node['content-desc'] === label ||
    node['resource-id']?.endsWith('/'+label);
  const find = (nodes,label) => nodes.find(node => match(node,label));
  const wait = label => until(label, async () => {
    const nodes = await ui();
    return find(nodes,label) && nodes;
  },16000);
  async function tap(label,nodes) {
    const node = find(nodes ?? await wait(label),label);
    assert(node && node.enabled === 'true',label);
    const [x,y,right,bottom] = node.bounds.match(/\d+/g).map(Number);
    await shell('input','tap',String((x+right)>>1),String((y+bottom)>>1));
  }
  async function press(route='wifi') {
    const expected = {...back,[route]:back[route]+1};
    const nodes = await wait('Back on TV');
    assert.equal(Boolean(find(nodes,'Bluetooth')),route === 'bluetooth');
    await tap('Back on TV',nodes);
    await until('Back over '+route,() => back[route] >= expected[route],6000);
    assert.deepEqual(back,expected);
  }
  const launch = () => shell('am','start','-W','-n',pkg+'/.MainActivity');
  const settings = () => tap('Settings');
  const remote = () => key('BACK');

  await press();
  await settings();
  if (api < 34) {
    const nodes = await wait('Control without Wi-Fi needs Android 14 or later.');
    assert(!find(nodes,option));
    if (api === 33) {
      const details = await shell('dumpsys','package',pkg);
      const grant = details.split('\n').find(line => line.includes(permission+': granted='));
      assert(grant?.includes('granted=false') && !grant.includes('USER_SET'));
    }
    await remote();
    const priorReads = pointer.gets;
    await tap('Touchpad');
    await until('open touchpad read',() => pointer.gets > priorReads);
    await tap('Touchpad area');
    await until('click',() => pointer.U1 === 1);
    await tap('Touchpad');
    assert.equal(pointer.D1,1);
    for (const name of ['library-allow','library-open']) await writeFile(join(scratch,name),'1');
    try {
      sync();
      await tap('Shortcuts');
      await tap('Player library');
      await tap('Harbor Media');
      await wait('Films');
    } finally {
      for (const name of ['library-allow','library-open']) await rm(join(scratch,name),{force:true});
    }
    console.log('PASS API',api,'remote, no Bluetooth, Wi-Fi click, library folder.');
    return;
  }
  const flags = mode => shell('pm',mode+'-permission-flags',pkg,permission,'user-set','user-fixed');
  async function startVisit() {
    await shell('am','force-stop',pkg);
    await launch();
    await press();
    await settings();
  }
  async function state(label,on) {
    const nodes = await wait(label);
    const row = find(nodes,option);
    assert(row,option);
    const [,y] = row.bounds.match(/\d+/g).map(Number);
    assert(nodes.some(n => {
      if (n.checkable !== 'true') return false;
      const [,top,,bottom] = n.bounds.match(/\d+/g).map(Number);
      return top <= y && y < bottom && n.checked === String(on);
    }),label);
  }
  // A second tap goes to Android settings. No second Nearby devices dialog.
  async function toSettings() {
    await tap(option);
    await until('app settings',async () => (await ui()).some(n => n.package === 'com.android.settings'),15000);
    await remote();
    await state(denied,false);
    await remote();
    await press();
  }
  async function refusal() {
    await tap(option);
    await tap('permission_deny_button');
    await state(denied,false);
    await toSettings();
    console.log('PASS denial, app settings, Wi-Fi.');
    // Android normally makes a second denial permanent. The app never asks twice.
    await flags('set');
    await startVisit();
    await tap(option);
    const after = await until('fixed denial',async () => {
      const nodes = await ui();
      return nodes.some(n => n.package === 'com.android.settings') ? 'settings' : find(nodes,denied) && 'denied';
    });
    if (after === 'settings') {
      await remote();
      await remote();
      await press();
    } else await toSettings();
    console.log('PASS fixed denial, app settings, Wi-Fi.');
    await flags('clear');
  }
  async function systemRevoke() {
    // Opening Settings backgrounds the activity, which closes the live channel. Also
    // revoke by package manager below with the LE channel still carrying traffic.
    await shell('am','start','-W','-a','android.settings.APPLICATION_DETAILS_SETTINGS','-d','package:'+pkg);
    await tap('Permissions');
    await tap('Nearby devices');
    await tap('deny_radio_button');
    await until('revocation in Settings', async () => {
      const screen = await ui();
      if (find(screen,'button1')) await tap('button1',screen);
      return (await shell('dumpsys','package',pkg)).includes(permission+': granted=false');
    });
    await startVisit();
    await state(denied,true);
    await remote();
    await press();
    console.log('PASS revoked from Android settings, Wi-Fi.');
    await flags('clear');
    await shell('pm','grant',pkg,permission);
    await startVisit();
    await state(allowed,true);
    await remote();
  }
  try {
    // On Android 17 the system may already cover Bluetooth with the local network grant.
    if (api === 36) {
      await refusal();
      await startVisit();
    }
    await tap(option);
    const grant = await until('grant or existing permission',async () => {
      const nodes = await ui();
      return (find(nodes,'permission_allow_button') || find(nodes,allowed)) && nodes;
    });
    if (api < 37 || find(grant,'permission_allow_button')) await tap('permission_allow_button',grant);
    await state(allowed,true);
    await remote();
    await press();
    console.log('PASS allow and Wi-Fi.');
    if (api === 34) {
      await shell('svc','wifi','disable');
      await wait('Bluetooth');
      await press('bluetooth');
      console.log('PASS Android 14 virtual Bluetooth.');
      return;
    }
    await shell('svc','bluetooth','disable');
    await settings();
    await state('Turn on Bluetooth on your phone.',true);
    await remote();
    await press();
    await shell('svc','bluetooth','enable');
    await settings();
    await state(allowed,true);
    await remote();
    await press();
    console.log('PASS radio off and on, Wi-Fi.');
    await key('HOME');
    await until('background process killed',async () => {
      await shell('am','kill',pkg);
      return !(await shell('pidof',pkg).catch(() => ''));
    });
    await launch();
    await press();
    await settings();
    await state(allowed,true);
    await remote();
    console.log('PASS background kill, reopen, Wi-Fi.');
    if (api < 37) await systemRevoke();
    await shell('svc','wifi','disable');
    await wait('Bluetooth');
    await press('bluetooth');
    if (api === 37) {
      console.log('PASS Android 17 virtual Bluetooth.');
      return;
    }
    await shell('pm','revoke',pkg,permission);
    await shell('svc','wifi','enable');
    await until('Wi-Fi restored',async () => (await shell('ip','-4','addr','show','wlan0')).includes('inet '));
    await launch();
    await press();
    await settings();
    await state(denied,true);
    await remote();
    await press();
    console.log('PASS active link revoked, Wi-Fi recovery.');
  } finally {
    await shell('svc','bluetooth','enable');
    await shell('svc','wifi','enable');
  }
}
