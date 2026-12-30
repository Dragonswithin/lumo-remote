// Android 17 guest-phone step for the isolated LUMO_LIBRARY_JOINT simulator only.
// Start on its paired remote with access granted, no playback and no fault markers.
// The TV handles PLAY, loses its answer and stays unreachable until the marker is removed.
import assert from 'node:assert/strict';
import {readFile,unlink,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';

export async function libraryRecovery({tap,wait,byLabel,shell}) {
  const path = name => join(process.env.TMPDIR,'library-'+name);
  const state = async () => JSON.parse(await readFile(path('state.json'),'utf8'));
  const mark = name => writeFile(path(name),'',{flag:'wx'});
  const clear = name => unlink(path(name));
  const until = async predicate => {
    const end = performance.now()+16000;
    while (performance.now()<end) {
      const current = await state();
      if (predicate(current)) return current;
      await delay(30);
    }
    throw Error('Missing simulator observation');
  };

  async function cut(ms,mode) {
    const before = await state();
    assert.equal(before.access,'READY');
    assert.equal(before.playback.state,'idle');
    assert.equal(before.offline,false);
    for (const key of ['shortcuts','library','sampleServer','films','sampleFilm']) await tap(key);
    const start = await wait('sampleStart');
    assert.equal(start.enabled,'true');
    const busy = mode === 'busy', away = mode === 'away', revoke = mode === 'revoke';
    const expired = ms >= 30000;
    const markers = [];
    async function arm(name) {
      await mark(name);
      markers.push(name);
    }
    try {
      if (busy) await arm('play-busy');
      await arm('cut-play');
      await tap('sampleStart');
      const cutState = await until(s => s.offline && s.playDrops === before.playDrops+1);
      const lost = performance.now();
      if (away) await shell('input','keyevent','BACK');
      if (revoke) await arm('revoke');
      if (expired) {
        // During the long cut there is time to recreate the activity without
        // delaying reconnection. This must not cancel or restart the request.
        try {
          await shell('wm','user-rotation','lock','1');
          await delay(1400);
        } finally { await shell('wm','user-rotation','lock','0'); }
        await wait('title during outage',nodes => byLabel(nodes,'sampleFilm') &&
          byLabel(nodes,'starting') && byLabel(nodes,'sampleStart'),10000);
      }
      await delay(Math.max(0,ms-(performance.now()-lost)));
      await clear('cut-play');
      markers.splice(markers.indexOf('cut-play'),1);
      const elapsed = Math.round(performance.now()-lost);
      assert.equal(elapsed >= 30000,expired);
      if (revoke) {
        await wait('revoked',nodes => byLabel(nodes,'grant') && !byLabel(nodes,'sampleFilm') &&
          !byLabel(nodes,'sampleStart') && !byLabel(nodes,'sampleServer'));
      } else if (busy) {
        await wait('busy title',nodes => byLabel(nodes,'sampleFilm') && byLabel(nodes,'busy') &&
          byLabel(nodes,'sampleStart')?.enabled === 'true');
      } else if (away) {
        await until(s => s.recoveredPlays === before.recoveredPlays+1);
        await wait('still on shortcuts',nodes => byLabel(nodes,'shortcuts') && !byLabel(nodes,'sampleFilm'));
        await shell('input','keyevent','BACK');
      }
      if (!busy && !revoke) await wait('pause');
      const after = await state();
      assert.equal(after.playPuts,before.playPuts+1);
      assert.equal(after.duplicates,before.duplicates);
      assert.equal(after.actualStarts,before.actualStarts+(busy ? 0 : 1));
      // Count all result reads too. After expiry or revocation the peer has
      // forgotten the original request and can no longer classify it as PLAY.
      assert.equal(after.polls,cutState.polls+(expired ? 0 : 1));
      if (!revoke) assert.equal(after.playPolls,before.playPolls+(expired ? 0 : 1));
      console.log('Player recovery',mode,elapsed,'ms','starts',after.actualStarts-before.actualStarts,
        'polls',after.polls-cutState.polls);
    } finally {
      for (const name of markers) await clear(name);
    }
    if (busy) {
      for (const label of ['films','sampleServer','sampleServer','shortcuts','ok']) {
        await shell('input','keyevent','BACK');
        await wait(label);
      }
    } else if (!revoke) {
      await tap('stop');
      await until(s => s.playback.state === 'idle');
    }
  }
  await cut(2800,'short');
  await cut(2800,'away');
  await cut(2800,'busy');
  await cut(32000,'expired');
  await cut(2800,'revoke');
}
