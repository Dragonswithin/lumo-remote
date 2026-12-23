// Checks the simulated Samsung TV with Node's own WebSocket client, so the simulator's framing
// is judged by an implementation Lumo did not write. Plain ws on loopback, nothing saved.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newerApps, samsungApps, startSamsung } from './samsung.mjs';

const name = Buffer.from('Lumo Remote').toString('base64');
const command = (method, params) => JSON.stringify({method, params});

// Opens the channel and collects events. next() resolves with the following event.
function connect(tv, token) {
  const socket = new WebSocket(`ws://127.0.0.1:${tv.port}/api/v2/channels/samsung.remote.control?name=${encodeURIComponent(name)}` +
    (token ? '&token=' + token : ''));
  const events = [], takers = [];
  socket.addEventListener('message', ({data}) => { const event = JSON.parse(data); takers.length ? takers.shift()(event) : events.push(event); });
  const closed = new Promise(resolve => socket.addEventListener('close', resolve));
  return {socket, closed, next: () => events.length ? Promise.resolve(events.shift()) : new Promise(resolve => takers.push(resolve))};
}

test('a new phone gets a token after Allow and reconnects with it without a new one', async () => {
  const tv = await startSamsung(null, 0);
  try {
    const first = connect(tv);
    const hello = await first.next();
    assert.equal(hello.event, 'ms.channel.connect');
    assert.match(hello.data.token, /^[0-9]+$/);
    assert.deepEqual(tv.names, ['Lumo Remote']);
    first.socket.close();
    const again = connect(tv, hello.data.token);
    assert.equal((await again.next()).data.token, undefined);
    again.socket.close();
    assert.deepEqual(tv.tokens(), [hello.data.token]);
  } finally { await tv.close(); }
});

test('the Allow prompt can wait, be denied, and a forgotten phone is asked again', async () => {
  const tv = await startSamsung(null, 0);
  try {
    tv.prompt('wait');
    const held = connect(tv);
    let arrived = false;
    const answer = held.next().then(event => { arrived = true; return event; });
    await new Promise(resolve => setTimeout(resolve, 150));
    assert.equal(arrived, false);
    tv.answer(true);
    const token = (await answer).data.token;
    held.socket.close();
    tv.prompt('deny');
    const stranger = connect(tv, 'not-a-token');
    assert.equal((await stranger.next()).event, 'ms.channel.unauthorized');
    await stranger.closed;
    tv.forget();
    const forgotten = connect(tv, token);
    assert.equal((await forgotten.next()).event, 'ms.channel.unauthorized');
    await forgotten.closed;
  } finally { await tv.close(); }
});

test('a TV that takes no phone remotes ends the request without asking, even for a known phone', async () => {
  const tv = await startSamsung(null, 0);
  try {
    const known = connect(tv);
    const token = (await known.next()).data.token;
    known.socket.close();
    tv.prompt('block');
    for (const phone of [connect(tv), connect(tv, token)]) {
      assert.deepEqual(await phone.next(), {event: 'ms.channel.timeOut'});
      phone.socket.close();
    }
    assert.equal(tv.pending(), 0);
  } finally { await tv.close(); }
});

test('keys, typing, the app list and launches are recorded, and unknown methods get an error', async () => {
  const tv = await startSamsung(null, 0);
  try {
    const phone = connect(tv);
    await phone.next();
    const key = (Cmd, DataOfCmd) => command('ms.remote.control', {Cmd, DataOfCmd, Option:'false', TypeOfRemote:'SendRemoteKey'});
    phone.socket.send(key('Click', 'KEY_HOME'));
    phone.socket.send(key('Press', 'KEY_VOLUP'));
    phone.socket.send(command('ms.remote.control', {Cmd: Buffer.from('Tést 1').toString('base64'), DataOfCmd:'base64', TypeOfRemote:'SendInputString'}));
    phone.socket.send(command('ms.remote.control', {TypeOfRemote:'SendInputEnd'}));
    phone.socket.send(command('ms.channel.emit', {event:'ed.installedApp.get', to:'host'}));
    const list = await phone.next();
    assert.deepEqual(list, {event:'ed.installedApp.get', data:{data: samsungApps}});
    phone.socket.send(command('ms.channel.emit', {event:'ed.apps.launch', to:'host', data:{action_type:'DEEP_LINK', appId:'111299001912', metaTag:''}}));
    phone.socket.send(command('ms.remote.control', {Cmd:'x'.repeat(70000), DataOfCmd:'base64', TypeOfRemote:'SendInputString'}));
    phone.socket.send(command('ms.unknown', {}));
    assert.deepEqual(await phone.next(), {event:'ms.error', data:{message:'unrecognized method value : ms.unknown'}});
    assert.deepEqual(tv.keys, [{key:'KEY_HOME', action:'Click'}, {key:'KEY_VOLUP', action:'Press'}]);
    assert.deepEqual(tv.typed.slice(0, 2), ['Tést 1', null]);
    assert.equal(tv.typed.length, 3);
    assert.deepEqual(tv.launched, [{id:'111299001912', action:'DEEP_LINK'}]);
    phone.socket.close();
    await phone.closed;
  } finally { await tv.close(); }
});

test('the device description names the model and says a token is needed', async () => {
  const tv = await startSamsung(null, 0);
  try {
    const info = await (await fetch(`http://127.0.0.1:${tv.port}/api/v2/`)).json();
    assert.equal(info.device.TokenAuthSupport, 'true');
    assert.equal(info.device.modelName, 'QN00TEST');
    assert.equal((await fetch(`http://127.0.0.1:${tv.port}/other`)).status, 404);
  } finally { await tv.close(); }
});

test('an older TV opens apps from its channel, and a newer one only over a web request', async () => {
  const tv = await startSamsung(null, 0);
  const web = (id, method = 'GET') => fetch('http://127.0.0.1:'+tv.port+'/api/v2/applications/'+id,{method});
  const launch = id => command('ms.channel.emit', {event:'ed.apps.launch', to:'host', data:{action_type:'DEEP_LINK', appId:id, metaTag:''}});
  const settle = async phone => { phone.socket.send(command('ms.unknown', {})); await phone.next(); };
  try {
    const phone = connect(tv);
    await phone.next();
    const [video] = samsungApps.map(app => app.appId);
    assert.equal(await (await web(video,'POST')).json(),true);
    assert.equal((await (await web(video)).json()).visible,false);
    phone.socket.send(launch(video));
    await settle(phone);
    assert.equal((await (await web(video)).json()).visible,true);
    tv.setNewer(true);
    assert.equal(tv.front(),'');
    assert.equal((await web('org.example.browser')).status,404);
    phone.socket.send(command('ms.channel.emit', {event:'ed.installedApp.get', to:'host'}));
    phone.socket.send(launch(newerApps[1]));
    await settle(phone);
    assert.equal(tv.front(),'');
    await web(newerApps[1],'POST');
    assert.equal(tv.front(),newerApps[1]);
    phone.socket.close();
    await phone.closed;
  } finally { await tv.close(); }
});
