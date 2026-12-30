// Call only from the loopback-only API 37 fixture. Hold each Wi-Fi reply after the
// simulated TV has applied its write. The Android check restores Wi-Fi after one LE Back.
import assert from 'node:assert/strict';

export function handover({devices,shell,pointer}) {
  const original = devices.controls.request;
  const order = ['hold','volume','typing','drag'];
  const received = [];
  let stage = 0, hold, fault, cutting, reset = false, tail = 0;
  function require(value,message) {
    if (!value) fault ??= message;
  }
  function lose(name,path,le) {
    require(!le && !hold && order[stage] === name,'repeated or unexpected write');
    received.push(name);
    if (fault) return;
    hold = devices.holdReply('tv',path);
    cutting = new Promise(resolve => setImmediate(resolve)).then(async () => {
      require(hold?.waiting,'reply not held');
      if (!fault) await shell('svc','wifi','disable');
    }).catch(() => { fault = 'virtual Wi-Fi switch failed'; });
  }
  devices.controls.request = function(bar,path,method,body,le) {
    if (method === 'PUT' && path === '/key_command/') {
      const keys = body.KEYLIST;
      require(!bar && keys.every(k => k.ACTION === 'KEYPRESS'),'unexpected key target or action');
      const one = (set,code) => keys.length === 1 && keys[0].CODESET === set && keys[0].CODE === code;
      if (one(2,0)) lose('hold',path,le);
      else if (one(5,1)) lose('volume',path,le);
      else if (keys.length === 16 && keys.every(k => k.CODESET === 0 && k.CODE === 97)) lose('typing',path,le);
      else if (keys.length === 2 && keys.every((k,i) => k.CODESET === 0 && k.CODE === 98+i)) {
        require(!le && stage === 3 && !hold && ++tail === 1,'unexpected typing tail');
      }
      else if (one(4,0)) {
        if (le) {
          require(hold?.waiting,'missing held reply on LE');
          hold?.release();
          hold = undefined;
          received.push('LE');
        } else {
          require(received.at(-1) === 'LE','unexpected Wi-Fi Back');
          received.push('Wi-Fi');
          stage++;
        }
      } else require(false,'extra or partial write');
    }
    if (method === 'PUT' && path === '/lumo/pointer') {
      if (body.SEQ === 1 && pointer.counts.starts > 0) {
        require(body.EVENTS[0]?.T === 'X','new visit did not release first');
        reset = true;
      }
      for (const event of body.EVENTS) {
        if (event.T === 'M') {
          require(pointer.counts.D1 === 1 && event.DX === 5 && !event.DY,'drag without a button');
          lose('drag',path,le);
        }
      }
    }
    return original.call(this,bar,path,method,body,le);
  };
  return async instrument => {
    try {
      assert.equal(devices.panel().tvVolume,18);
      const log = await instrument();
      for (const line of log.split(/\r?\n/)) {
        if (/^INSTRUMENTATION_(STATUS|RESULT): (stage|result|line|failure|\w+Ms)=[-A-Za-z0-9 ]+$/.test(line))
          console.log(line);
      }
      await cutting;
      console.log('Virtual TV steps',received.join(' '));
      assert(!fault,fault);
      assert.match(log,/^INSTRUMENTATION_RESULT: result=PASS/m);
      assert.match(log,/^INSTRUMENTATION_CODE: -1/m);
      assert.deepEqual(received,order.flatMap(name => [name,'LE','Wi-Fi']));
      assert.equal(devices.panel().tvVolume,19);
      assert.equal(tail,1);
      const {D1,M,duplicate,invalid,held,lastX} = pointer.snapshot();
      assert(reset && !held && lastX && !duplicate && !invalid && D1 === 1 && M === 1);
      console.log('PASS interrupted seek, volume, typing and drag.');
    } finally {
      hold?.release();
      devices.controls.request = original;
      await shell('svc','wifi','enable');
    }
  };
}
