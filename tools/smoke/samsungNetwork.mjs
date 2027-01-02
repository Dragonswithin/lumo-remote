// Verify Samsung wake and LAN discovery on the disposable Android emulator. Redirect just this
// app's packets to loopback fixtures. The runner's ban on external traffic stays in place.
import assert from 'node:assert/strict';
import { createSocket } from 'node:dgram';
import { once } from 'node:events';
import { isDeepStrictEqual } from 'node:util';
import { publisherAvailable, startPublisher } from './discovery.mjs';

async function withRules({shell,identity}, check) {
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  const owner = ['-m','owner','--uid-owner',identity];
  const apply = (...args) => shell('su','0','iptables','-w','3',...args);
  const undo = [];
  async function add(table,chain,...args) {
    await apply('-t',table,'-I',chain,...args);
    undo.push(['-t',table,'-D',chain,...args]);
  }
  try { await check(add,owner); }
  finally { for (const rule of undo.reverse()) await apply(...rule); }
}

export async function checkSamsungWake(context) {
  await expectSamsungWake(context,context.samsung.info.device.wifiMac,() => context.tap('TV power · Turn on'));
  context.samsung.info.device.PowerState = 'on';
  console.log('PASS: one complete Samsung wake-up packet, redirected only to the loopback fixture.');
}

/** Check the entire packet against the TV's address or the one copied into Power options. */
export async function expectSamsungWake(context, mac, send) {
  const {until} = context;
  const address = mac.replaceAll(':','');
  assert.match(address,/^[a-f0-9]{12}$/i);
  const receiver = createSocket('udp4');
  receiver.bind(0,'127.0.0.1');
  await once(receiver,'listening');
  try {
    const port = String(receiver.address().port);
    const received = [];
    receiver.on('message',packet => received.push(packet));
    await withRules(context,async (add,owner) => {
      // No rule accepts broadcast. Only a packet rewritten to the test listener can leave the AVD.
      await add('nat','OUTPUT',...owner,'-d','255.255.255.255','-p','udp','--dport','9',
        '-j','DNAT','--to-destination','10.0.2.2:'+port);
      await add('filter','OUTPUT',...owner,'-d','10.0.2.2','-p','udp','--dport',port,'-j','ACCEPT');
      await send();
      await until('loopback wake-up packet',() => received.length);
      const expected = Buffer.from('ff'.repeat(6)+address.repeat(16),'hex');
      assert.deepEqual(received,[expected]);
    });
  } finally {
    receiver.close();
  }
}

export async function checkSamsungMove(context, saved, shows) {
  if (!await publisherAvailable()) return;
  const {adb, shell, api, until, samsung, tap, reveal, ui, capture} = context;
  const publish = await startPublisher(adb,shell,api);
  const before = await saved();
  const tv = state => state.devices.find(row => row.maker === 'samsung');
  assert.equal(before.selected,tv(before).id);
  const original = tv(before).host;
  assert.equal(original,'10.0.2.2');
  const port = String(samsung.port);
  const local = new Set((await shell('ip','-4','addr','show')).match(/10\.0\.2\.\d+(?=\/)/g));
  assert(local.size,'No emulator LAN address');
  const count = samsung.keys.length;
  const prompts = samsung.names.length;
  try {
    await withRules(context,async (add,owner) => {
      for (const ip of local) {
        await add('filter','INPUT','-p','udp','--dport','5353','-s',ip,'-j','ACCEPT');
        await add('nat','OUTPUT',...owner,'-d',ip,'-p','tcp','--dport',port,
          '-j','DNAT','--to-destination',original+':'+port);
      }
      await add('filter','OUTPUT',...owner,'-p','tcp','--dport',port,'-m','conntrack',
        '--ctorigdst',original,'-j','REJECT','--reject-with','tcp-reset');
      await publish(false,false,false,true);
      const after = await until('automatic Samsung address change',async () => {
        const state = await saved();
        return local.has(tv(state).host) && state;
      },75000);
      tv(before).host = tv(after).host;
      assert(isDeepStrictEqual(before,after),'Only the saved Samsung address may change');
      await until('Samsung TV reachable again',() => shows('TV power · Turn off'));
      assert.equal(samsung.keys.length,count);
      assert.equal(samsung.names.length,prompts,'Discovery must not open the remote channel');
      await tap('Source');
      await until('saved channel usable after move',() => samsung.keys.length === count+1);
      assert.deepEqual(samsung.keys.at(-1),{key:'KEY_SOURCE',action:'Click'});
      await tap('Settings');
      await reveal('Paired devices');
      await tap('Paired devices');
      await reveal('Add a TV');
      await tap('Add a TV');
      await until('saved Samsung TV offered in search',() => shows(tv(after).host+' · Open remote'));
      const labels = (await ui()).map(n => n.text);
      assert.equal(labels.filter(label => label?.includes('Test Living Room')).length,1);
      assert(!labels.some(label => label?.includes('Unrelated Speaker')));
      await capture('samsung-search');
      console.log('PASS: one Samsung listing for two services, verified address recovery and token reuse.');
      samsung.prompt('wait');
      await tap('Pair again');
      await until('the discovered TV requests approval',() => samsung.pending() === 1);
      assert(await shows('Waiting for Allow on the TV'));
      assert(!await shows('TV pairing PIN'));
      await shell('input','keyevent','BACK');
      await tap('Cancel setup');
      await until('the cancelled TV stops waiting',() => samsung.pending() === 0,15000);
      assert(isDeepStrictEqual(after,await saved()),'Cancel must keep the existing pairing and app pins');
      assert.equal(samsung.keys.length,count+1,'Pairing must not issue any remote key');
      console.log('PASS: choosing a Samsung listing asks for Allow and cancelling preserves the saved remote.');
    });
  } finally {
    await publish(false,false);
  }
}
