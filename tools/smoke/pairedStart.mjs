// Starts Lumo with a paired TV and soundbar, in the state the setup flow leaves behind. It pairs over the
// simulated TV's own requests and writes the settings file in place of the app. The runner must have saved
// the TV's Wi-Fi first. When setup saves something new that a closing section needs, add it here too.
import assert from 'node:assert/strict';
import { X509Certificate } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import https from 'node:https';
import { join } from 'node:path';

const phone = {DEVICE_ID:'paired-start', DEVICE_NAME:'Lumo Remote'};
const powerMode = '/menu_native/dynamic/tv_settings/system/power_mode';

export async function startPaired(context, {customApps, shortcuts, channels, bottom, fullScreen} = {}) {
  const {adb, api, devices, identity, pkg, shell, temp} = context;
  const put = (path, body, auth = '') => new Promise((resolve, reject) => {
    const request = https.request({host:'127.0.0.1', port:devices.ports.tv, path, method:'PUT',
      rejectUnauthorized:false, headers:{'Content-Type':'application/json', auth}}, async response => {
      let text = '';
      for await (const part of response) text += part;
      const reply = JSON.parse(text);
      if (reply.STATUS.RESULT === 'SUCCESS') resolve(reply.ITEM);
      else reject(Error('The simulated TV refused '+path));
    });
    request.on('error',reject);
    request.end(JSON.stringify(body));
  });
  const {PAIRING_REQ_TOKEN} = await put('/pairing/start',phone);
  const {AUTH_TOKEN} = await put('/pairing/pair',
    {...phone, CHALLENGE_TYPE:1, RESPONSE_VALUE:'0123', PAIRING_REQ_TOKEN});
  await put(powerMode,{REQUEST:'MODIFY', HASHVAL:72, VALUE:'Quick Start'},AUTH_TOKEN);
  Object.assign(devices.settings,{smart_interactivity:'Off', limit_ad_tracking:'On', ad_replacement:'Off'});
  devices.tvAudio.tv_speakers = 'On';

  const certificate = new X509Certificate(await readFile(join(temp,'cert')));
  const pin = certificate.fingerprint256.replaceAll(':','').toLowerCase();
  const tv = {id:'paired-tv', kind:'tv', host:'10.0.2.2', port:devices.ports.tv, pin, model:'Test Display',
    serial:'fixture-a', name:phone.DEVICE_NAME, device_id:phone.DEVICE_ID, auth:AUTH_TOKEN,
    settings_pair:'paired-start-tv', home_input:'hdmi1', volume_output:'SOUNDBAR', volume_bar:'paired-bar',
    volume_sync:false, volume_share:50, privacy_setup:{'Viewing Data':'private', 'Limit Ad Tracking':'private',
      'Ad Replacement':'private', quickStart:'VERIFIED'}};
  const bar = {id:'paired-bar', kind:'soundbar', host:'10.0.2.2', pin, model:'Test Soundbar', serial:'fixture-b',
    settings_pair:'paired-start-bar'};
  const file = join(temp,'remote.json');
  await writeFile(file,JSON.stringify({devices:[tv,bar], selected:tv.id, last_tv:tv.id, setup_complete:true,
    custom_apps:customApps, shortcuts, pins_edited:shortcuts ? true : undefined,
    show_channels:channels, align_bottom:bottom, full_screen:fullScreen,
    linked_volume:false, show_all_devices:true, device_groups:[]}));
  await adb('push',file,'/data/local/tmp/lumo-test-remote.json');
  await shell('su',identity,'cp','/data/local/tmp/lumo-test-remote.json','/data/data/'+pkg+'/files/remote.json');
  if (api >= 37) await shell('pm','grant',pkg,'android.permission.ACCESS_LOCAL_NETWORK');
  await openRemote(context);
  assert.equal(devices.panel().powerMode,'Quick Start');
  console.log('PASS: started with a paired TV and soundbar.');
}

// Android can close a new app for low memory right after boot, so open it again if its remote never comes.
async function openRemote({pkg, shell, ui, until, labelMatches}) {
  for (let attempts = 3; ; attempts--) {
    await shell('am','start','-W','-n',pkg+'/.MainActivity');
    try {
      return await until('remote of the paired TV',async () =>
        (await ui()).some(n => labelMatches(n,'Menu',true) && n.enabled === 'true'),45000);
    } catch (error) {
      if (attempts === 1) throw error;
    }
  }
}
