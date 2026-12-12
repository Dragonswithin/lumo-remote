// Manage the disposable AVD's private Netsim radios. Only loopback control ports from this
// session are used. Netsim lists APs over HTTP and exposes radio changes via AccessPointService.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { connect } from 'node:http2';
import { join } from 'node:path';
import { networkNames } from './devices.mjs';

const radios = {
  home: {bssid:'02:15:B2:00:10:01', channel:6},
  tv: {bssid:'02:15:B2:00:10:02', channel:1},
  bar: {bssid:'02:15:B2:00:10:03', channel:11},
};

// The two protobuf wire types used by the SDK's netsim/access_point.proto.
function uint(field, value) {
  assert(Number.isSafeInteger(value) && value >= 0 && value <= 0xffffffff);
  const bytes = [field << 3];
  while (value >= 128) {
    bytes.push((value & 127) | 128);
    value >>>= 7;
  }
  return Buffer.from([...bytes, value]);
}

function bytes(field, value) {
  const data = Buffer.from(value);
  assert(data.length < 128, 'Fixture access point field too long');
  return Buffer.concat([Buffer.from([field << 3 | 2, data.length]), data]);
}

function createRequest(kind) {
  const {bssid, channel} = radios[kind];
  // Android Emulator 37.3.10 drops the WPA2 connection and sometimes reports an unknown SSID.
  // Use open radios inside this AVD. The simulated devices still validate the home password.
  const ap = Buffer.concat([
    bytes(2, networkNames[kind]), bytes(3, bssid), uint(4, channel), bytes(5, 'g'),
    uint(7, 100), bytes(8, 'US'), uint(9, 2), uint(12, 1),
  ]);
  return bytes(1, ap);
}

async function change(port, method, body) {
  const client = connect('http://127.0.0.1:' + port);
  const timeout = setTimeout(() => client.destroy(), 4000);
  try {
    const request = client.request({
      ':method':'POST', ':path':'/netsim.access_point.AccessPointService/' + method,
      'content-type':'application/grpc', te:'trailers',
    });
    client.on('error', error => request.destroy(error));
    let status;
    const recordStatus = headers => { status = headers['grpc-status'] ?? status; };
    request.on('response', recordStatus).on('trailers', recordStatus);
    const header = Buffer.alloc(5);
    header.writeUInt32BE(body.length, 1);
    request.end(Buffer.concat([header, body]));
    let size = 0;
    for await (const chunk of request) {
      size += chunk.length;
      assert(size <= 4096, 'Unexpected Netsim response size');
    }
    assert.equal(status, '0', 'Netsim failed to ' + method.toLowerCase() + ' a Wi-Fi access point');
  } finally {
    clearTimeout(timeout);
    client.destroy();
  }
}

export async function startAccessPoints(directory) {
  const ini = await readFile(join(directory, 'netsim.ini'), 'utf8');
  const grpc = Number(ini.match(/^grpc\.port=(\d+)$/m)?.[1]);
  const http = Number(ini.match(/^http\.port=(\d+)$/m)?.[1]);
  assert(grpc && http, 'The interactive wizard needs Android Emulator with Netsim access-point support.');
  async function list() {
    const response = await fetch('http://127.0.0.1:' + http + '/v1/aps',
      {signal:AbortSignal.timeout(3000), redirect:'error'});
    assert(response.ok, 'Cannot read the emulator Wi-Fi access points');
    const chunks = [];
    let size = 0;
    for await (const chunk of response.body) {
      size += chunk.length;
      assert(size <= 65536, 'Unexpected Netsim access point list size');
      chunks.push(chunk);
    }
    return JSON.parse(Buffer.concat(chunks).toString()).aps;
  }

  // Give all three networks their own BSSIDs. Retire the stock AndroidWifi radio
  // before Android can cache it in the first scan.
  const initial = await list();
  assert.equal(initial.length, 1, 'Expected a dedicated Netsim instance for the wizard');
  await change(grpc, 'Create', createRequest('home'));
  await change(grpc, 'Delete', uint(1, initial[0].id));
  return async function sync(links) {
    const points = await list();
    const active = points.find(point => point.associations.length > 0);
    const associated = Object.keys(networkNames).find(kind => networkNames[kind] === active?.config.ssid);
    let changed = false;
    for (const kind of Object.keys(links)) {
      const point = points.find(item => item.config.ssid === networkNames[kind]);
      if (Boolean(point) === links[kind].hotspot) continue;
      if (point) await change(grpc, 'Delete', uint(1, point.id));
      else await change(grpc, 'Create', createRequest(kind));
      changed = true;
    }
    return {associated, changed};
  };
}
