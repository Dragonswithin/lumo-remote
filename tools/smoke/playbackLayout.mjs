// Portrait playback on a fresh, isolated AVD. Use the same sample TV and HTTPS Jellyfin
// proxy as the other checks. Measure the untouched remote before any diagnostic scroll.
import assert from 'node:assert/strict';
import { checkPad, hasPlayback, tvPlaybackKeys } from './navigation.mjs';
import { startPaired } from './pairedStart.mjs';
import { trustJellyfin } from './trustStore.mjs';

const title = 'Across the Bay', about = 'A Coastal Journey';
const position = 'Playback position';
const media = ['Back 10 seconds','Pause','Stop','Forward 10 seconds'];
// This fixture advertises Lumo Hub. Its remote shows Lumo programs, which have their own IDs.
const pins = ['Weather','Field notes','Adventures','Music','Cinema','News'].map(label =>
  ({app:'lumo:app.'+label.toLowerCase().replaceAll(' ', ''),label}));

// The TV owns this item. The browser on the second Jellyfin profile has its own play state.
export function layoutHub() {
  let item;
  return {
    start(opening = false) {
      item = {kind:'film', id:'1.2.3', state:opening ? 'opening' : 'plays', title, about,
        position_ms:2130000, length_ms:opening ? null : 6120000, seekable:!opening, previous:false, next:false};
    },
    player(method, body) {
      if (method === 'PUT' && item && item.id === body.id) {
        if (body.action === 'stop') item = null;
        else if (body.action === 'pause') item.state = 'paused';
        else if (body.action === 'seek' && Number.isInteger(body.position_ms) &&
            body.position_ms >= 0 && body.position_ms <= item.length_ms) item.position_ms = body.position_ms;
        else throw Error('INVALID_PARAMETER');
      } else if (method !== 'GET') throw Error('INVALID_PARAMETER');
      return {ITEM:item ?? {state:'idle'}};
    },
    paused:() => item?.state === 'paused',
    fraction:() => item?.position_ms / item?.length_ms,
  };
}

export async function checkPlaybackLayout(context, hub) {
  const {devices, shell, pkg, ui, until, capture, labelMatches, scrollList, touch} = context;
  const page = 'https://player.example.test/web/';
  const customApps = [{id:'jellyfin-two', name:'Jellyfin Two', opens:'tv', url:page,
    jellyfin:{url:'https://10.0.2.2:'+devices.jellyfinPort+'/second', key:devices.secondKey}}];
  await trustJellyfin(context);
  const find = (rows,label) => rows.find(n => labelMatches(n,label,true));
  const bounds = (rows,label) => {
    const node = find(rows,label);
    assert(node, 'Missing '+label);
    return node.bounds.match(/\d+/g).map(Number);
  };
  const top = (rows,label) => bounds(rows,label)[1];
  for (const count of [3,6]) {
    const channels = count === 6;
    const shortcuts = pins.slice(0,count);
    const labels = shortcuts.map(pin => 'Open '+pin.label+' on TV');
    const keys = ['Settings','Shortcuts','TV power · Turn off',...labels,'Menu','Exit','Info','Up','Right',
      'Down','Left','OK','Volume up','Mute','Volume down','Back on TV','TV Home','Keyboard','Backspace on the TV'];
    if (channels) keys.push('Channel up','Channel down','Number pad');
    if (channels) await shell('am','force-stop',pkg);
    devices.picture.resolution = '1080p';
    devices.selectSource('HDMI-1');
    devices.setPlaying(true);
    await startPaired(context,{customApps, shortcuts, channels, bottom:true, fullScreen:true});
    const locations = rows => keys.map(label => [label,...bounds(rows,label)]);
    const sample = async (name, ready, controls = []) => {
      const shot = 'playback-'+count+'-'+name;
      const rows = await until(shot,async () => {
        const nodes = await ui();
        return find(nodes,'Keyboard') && find(nodes,labels.at(-1)) && ready(nodes) && nodes;
      });
      await capture(shot);
      const places = locations(rows);
      checkPad(rows,labelMatches);
      for (const key of ['Source','Guide','Tools','Channel list'])
        assert(!find(rows,key),shot+' shows a Samsung-only control');
      assert.equal(Boolean(find(rows,'Number pad')),channels);
      assert.equal(new Set(labels.map(label => top(rows,label))).size,channels ? 3 : 2,'Shortcut row count');
      if (rows.some(n => n.scrollable === 'true')) {
        await scrollList(true);
        const pixels = top(rows,'Menu')-top(await ui(),'Menu');
        assert.fail(shot+' overflows by '+pixels+' px');
      }
      const keyboard = bounds(rows,'Backspace on the TV')[3];
      assert(bounds(rows,'Down')[3] <= top(rows,'Keyboard'),shot+' keyboard must follow the navigation pad');
      for (const key of controls) assert(top(rows,key) >= keyboard,shot+' misplaced '+key);
      if (controls === media) {
        assert.equal(rows.filter(n => labelMatches(n,position,true)).length,1,shot+' needs one slider');
        const titleTop = top(rows,find(rows,title) ? title : 'Second server movie');
        const time = rows.find(n => n.text?.includes(' / '));
        assert(time && top(rows,time.text) === titleTop,shot+' clock must be next to the title');
        assert(titleTop >= bounds(rows,'Pause')[3] && top(rows,position) > titleTop,shot+' misplaced timeline');
      }
      console.log(shot, 'Settings, Menu, Keyboard y', ...['Settings','Menu','Keyboard'].map(k => top(rows,k)),
        'playback y',controls.map(k => top(rows,k)));
      return {rows, places};
    };
    // The paired endpoint can report a film before the slower input poll replaces the HDMI signal.
    const signal = rows => find(rows,'HDMI-1') && rows.find(n => n.text?.startsWith('1080p'));
    const idle = rows => signal(rows) && !hasPlayback(rows);
    const before = await sample('idle',idle);
    const prior = devices.secondSessionRequests.length;
    let opening;
    if (!channels) {
      hub.start(true);
      opening = await sample('opening',rows => find(rows,title) && find(rows,'Stop'));
      assert(!find(opening.rows,position),'Cannot seek before the TV knows the length');
    }
    hub.start();
    const playing = await sample('lumo',rows => signal(rows) && find(rows,position),media);
    assert(find(playing.rows,title) && find(playing.rows,about),'Missing title or subtitle');
    const shift = top(before.rows,'Menu') - top(playing.rows,'Menu');
    assert(shift > 0,'The controls did not move up');
    assert.deepEqual(playing.places,before.places.map(([key,l,t,r,b]) => [key,l,t-shift,r,b-shift]),
      'The remote must move together');
    if (channels) {
      const initial = hub.fraction();
      await context.hold('Forward 10 seconds');
      await until('holding seek still advances Lumo Player',() => hub.fraction() > initial);
    }
    if (!channels) {
      assert.deepEqual(opening.places,playing.places,'Receiving the duration moved the remote twice');
      const hold = devices.holdReply('tv','/lumo/player');
      try {
        await until('held playback reply',() => hold.waiting);
        const stale = await until('disabled playback keys',async () => {
          const rows = await ui();
          return media.every(key => find(rows,key)?.enabled === 'false') && rows;
        },6000);
        assert(find(stale,position) && find(stale,title));
        assert.deepEqual(locations(stale),playing.places,'A missing answer moved the keys');
      } finally {
        hold.release();
      }
      await until('controls recover',async () => find(await ui(),'Pause')?.enabled === 'true');
    }
    const pauseAndSeek = async (current, paused, fraction) => {
      await touch(find(current.rows,'Pause'));
      const pausedRows = await until('paused remote',async () => {
        const rows = await ui();
        return paused() && find(rows,'Play') && rows;
      });
      await touch(find(pausedRows,position));
      await until('middle of the seek bar',() => Math.abs(fraction()-.5) < .02);
      assert(paused(),'Scrubbing resumed playback');
      assert.deepEqual(locations(await ui()),current.places);
    };
    await pauseAndSeek(playing,hub.paused,hub.fraction);
    await touch(find(playing.rows,'Stop'));
    const after = await sample('stopped',idle);
    assert.deepEqual(after.places,before.places,'Idle remote changed after Stop');
    devices.selectSource('Lumo Hub');
    hub.start();
    const active = await sample('hub',rows => find(rows,'Lumo Player') && find(rows,position),media);
    await touch(find(active.rows,'Stop'));
    await until('idle Hub',async () => {
      const rows = await ui();
      return find(rows,'Lumo Player') && !hasPlayback(rows);
    });
    assert.equal(devices.secondSessionRequests.length,prior,'Hub playback reached Jellyfin');
    devices.selectSource('SmartCast',{NAME_SPACE:5, APP_ID:'44', MESSAGE:null});
    await sample('smartcast',rows => find(rows,'Rewind'),tvPlaybackKeys);
    devices.selectSource('SmartCast',{NAME_SPACE:4, APP_ID:'17', MESSAGE:page});
    const jellyfin = await sample('jellyfin',rows => find(rows,'Pause'),media);
    assert(find(jellyfin.rows,'Second server movie'),'Missing Jellyfin title');
    await pauseAndSeek(jellyfin,devices.isPaused,() => devices.playerPosition()/900);
    assert(!devices.secondSessionRequests.includes(false),'Jellyfin refused a request');
    assert.equal(devices.keys.length,0,'A playback gesture sent a TV key');
  }
  console.log('PASS: bottom-aligned playback order and restoration with three and six shortcuts.');
}
