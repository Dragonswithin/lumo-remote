// Headless Player v1 protocol rehearsal. No Android runtime, sockets or filesystem.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {playerLibrary} from './playerLibrary.mjs';

function fixture(...initial) {
  let clock = 0;
  const flags = new Set(initial), logs = [], timers = [];
  const schedule = (run,ms) => timers.push({run,at:clock+ms});
  function advance(ms) {
    const end = clock+ms;
    while (timers[0]?.at <= end) {
      const {run,at} = timers.shift();
      clock = at;
      run();
    }
    clock = end;
  }
  const {library,player,keypress,observe} = playerLibrary(key => flags.has(key),() => flags.has('open'),() => clock,
    (...parts) => logs.push(parts.join(' ')),schedule);
  const path = '/lumo/player/library';
  const get = () => library(path,'GET');
  const put = body => library(path,'PUT',body);
  const poll = ({VISIT,SEQ}) => library(path+'?VISIT='+VISIT+'&SEQ='+SEQ,'GET').ITEM;
  const session = () => {
    const {VISIT,NEXT} = get().ITEM;
    let seq = NEXT;
    const request = (OP,params) => ({VERSION:1,VISIT,SEQ:seq++,OP,...params});
    const send = (...args) => put(request(...args)).ITEM;
    const list = (REF = 'ROOT',OFFSET = 0) => send('LIST',{REF,OFFSET,LIMIT:20});
    return {request,send,list};
  };
  const press = (CODESET,CODE,bluetooth = false) => keypress([{ACTION:'KEYPRESS',CODESET,CODE}],bluetooth);
  return {flags,logs,get,put,poll,session,player,press,keypress,observe,advance};
}

function joint(...flags) {
  const tv = fixture('open','joint',...flags);
  const visit = tv.session();
  assert.equal(visit.send('ASK').STATE,'ALLOW_ON_TV');
  tv.advance(700);
  tv.press(3,0);
  tv.press(3,2);
  assert.equal(tv.get().ITEM.STATE,'READY');
  return {...tv,...visit};
}

test('the displayed question requires a fresh arrow and later OK, while audio keys leave it open', () => {
  const {session,put,get,advance,press,keypress,observe} = fixture('open','joint','allow');
  const {request} = session();
  const ask = request('ASK');
  assert.equal(put(ask).ITEM.STATE,'ALLOW_ON_TV');
  assert.equal(observe().selection,'Not Now');
  advance(699);
  press(3,0);
  press(3,2);
  assert.equal(observe().earlyOkMs,699);
  assert.equal(observe().selection,'Not Now');
  assert.equal(put(ask).ITEM.STATE,'ALLOW_ON_TV');
  assert.equal(observe().questions,1);
  advance(1);
  keypress([{ACTION:'KEYDOWN',CODESET:3,CODE:0},{ACTION:'KEYUP',CODESET:3,CODE:2}]);
  assert.equal(observe().selection,'Not Now');
  keypress([0,2].map(CODE => ({ACTION:'KEYPRESS',CODESET:3,CODE})));
  assert.equal(observe().ignoredOk,1);
  assert.equal(get().ITEM.STATE,'ALLOW_ON_TV');
  for (const code of [1,0,4,4]) press(5,code);
  assert.equal(observe().selection,'Allow');
  assert.equal(observe().volumeKeys,2);
  assert.equal(observe().muteKeys,2);
  press(3,8,true);
  assert.equal(observe().selection,'Not Now');
  press(3,7,true);
  press(3,2,true);
  assert.equal(observe().bluetoothKeys,3);
  assert.equal(observe().acceptedMs,700);
  assert.equal(observe().grants,1);
  assert.equal(observe().question,false);
  assert.equal(get().ITEM.STATE,'READY');
});

test('Off, Home and timeout do not grant or count as a refusal. Two refusals suppress further prompts', () => {
  const {session,advance,press,observe} = fixture('open','joint');
  const {send} = session();
  for (const [set,code] of [[11,0],[4,15]]) {
    send('ASK');
    assert.equal(observe().question,true);
    press(set,code);
    assert.equal(observe().question,false);
  }
  assert.equal(observe().offDismissals,1);
  assert.equal(observe().homeDismissals,1);
  send('ASK');
  advance(30000);
  press(3,2);
  assert.equal(observe().timeouts,1);
  assert.equal(observe().refusals,0);
  for (let i = 1; i <= 2; i++) {
    send('ASK');
    advance(700);
    press(3,2);
    assert.equal(observe().refusals,i);
  }
  assert.equal(send('ASK').STATE,'ALLOW_ON_TV');
  assert.equal(observe().question,false);
  assert.equal(observe().grants,0);
});

test('the eight-row Wi-Fi option shortens pages and preserves the next offset', () => {
  const {list,flags,observe} = joint('eight');
  const shelf = list(list().ROWS[0].REF).ROWS.find(row => row.NAME === 'Artists');
  const first = list(shelf.REF);
  assert.equal(observe().lastLimit,20);
  assert.equal(first.ROWS.length,8);
  assert.equal(first.NEXT_OFFSET,8);
  flags.delete('eight');
  const next = list(shelf.REF,first.NEXT_OFFSET);
  assert.equal(next.LIST,first.LIST);
  assert.equal(next.ROWS.length,20);
  assert.equal(next.NEXT_OFFSET,28);
});

test('release and revoke held pages independently of the radio limit and discard revoked cursor data', () => {
  for (const LIMIT of [8,20]) {
    const {flags,request,list,put,poll,advance,observe,get} = joint('hold-list','lost-list');
    const source = list().ROWS[0];
    const shelf = list(source.REF).ROWS.find(row => row.NAME === 'Artists');
    const offset = LIMIT === 8 ? 504 : 500;
    const page = OFFSET => request('LIST',{REF:shelf.REF,OFFSET,LIMIT});
    assert.equal(put(page(0)).ITEM.ROWS.length,LIMIT);
    const middle = page(offset);
    assert.equal(put(middle).dropReply,true);
    assert.equal(observe().heldPage,true);
    advance(500);
    assert.equal(poll(middle).STATE,'PENDING');
    flags.delete('hold-list');
    advance(1000);
    assert.equal(poll(middle).ROWS.length,LIMIT);
    assert.equal(observe().recoveredPages,1);
    assert.equal(observe().releasedPages,1);
    flags.add('hold-list');
    const next = page(offset+LIMIT);
    assert.equal(put(next).ITEM.STATE,'PENDING');
    flags.add('revoke');
    assert.equal(observe().heldPage,false);
    assert.equal(observe().revocations,1);
    assert.equal(observe().cancelled,1);
    assert.deepEqual(poll(next),{VERSION:1,SEQ:next.SEQ,STATE:'ALLOW_ON_TV'});
    flags.delete('revoke');
    assert.equal(get().ITEM.STATE,'ALLOW_ON_TV');
    assert.notEqual(get().ITEM.VISIT,next.VISIT);
  }
});

function filmPlay(tv) {
  const server = tv.list().ROWS[0];
  const {LIST,ROWS} = tv.list(tv.list(server.REF).ROWS[0].REF);
  return index => tv.request('PLAY',{LIST,REF:ROWS[index].REF,MODE:'START'});
}

test('final PLAY refusal consumes SEQ and preserves the current film and its queue', () => {
  const tv = joint(), play = filmPlay(tv);
  tv.put(play(0));
  tv.advance(3000);
  const before = tv.player('GET');
  for (const state of ['BUSY','UNAVAILABLE']) {
    const flag = 'play-'+state.toLowerCase();
    tv.flags.add(flag);
    const request = play(1);
    const ITEM = {VERSION:1,SEQ:request.SEQ,STATE:state};
    assert.deepEqual(tv.put(request),{ITEM}); // devices.mjs supplies STATUS.SUCCESS.
    tv.flags.delete(flag);
    assert.deepEqual(tv.poll(request),ITEM);
    assert.equal(tv.get().ITEM.NEXT,request.SEQ+1);
    assert.deepEqual(tv.player('GET'),before);
  }
  assert.equal(tv.observe().playBusy,1);
  assert.equal(tv.observe().playUnavailable,1);
  assert.equal(tv.observe().actualStarts,1);
  assert.equal(tv.observe().savedPositions,0);
});

test('PLAY rejected before reservation leaves NEXT alone and one poll returns STALE', () => {
  const tv = joint('play-rejected'), request = filmPlay(tv)(0);
  assert.deepEqual(tv.put(request),{STATUS:{RESULT:'BUSY'}});
  assert.deepEqual(tv.poll(request),{VERSION:1,SEQ:request.SEQ,STATE:'STALE'});
  assert.equal(tv.get().ITEM.NEXT,request.SEQ);
  assert.equal(tv.observe().playPuts,1);
  assert.equal(tv.observe().playPolls,1);
  assert.equal(tv.observe().actualStarts,0);
});

test('a lost refusal stays on the same sequence and cannot start an item on reconnect', () => {
  for (const state of ['BUSY','UNAVAILABLE']) {
    const tv = joint('lost-play','play-'+state.toLowerCase());
    const request = filmPlay(tv)(0);
    assert.deepEqual(tv.put(request),{dropReply:true});
    tv.advance(2800);
    assert.deepEqual(tv.poll(request),{VERSION:1,SEQ:request.SEQ,STATE:state});
    assert.equal(tv.observe().playPuts,1);
    assert.equal(tv.observe().playPolls,1);
    assert.equal(tv.observe().actualStarts,0);
  }
});

for (const mode of ['pending','legacy']) test('delayed PLAY starts once without polling to finish it, '+mode, () => {
  const tv = joint('play-'+mode), request = filmPlay(tv)(0);
  const pending = {VERSION:1,SEQ:request.SEQ,STATE:'PENDING'};
  assert.deepEqual(tv.put(request),mode === 'legacy' ? {STATUS:{RESULT:'BUSY'}} : {ITEM:pending});
  tv.flags.delete('play-'+mode);
  tv.advance(250);
  if (mode === 'legacy') assert.deepEqual(tv.poll(request),pending);
  const list = tv.request('LIST',{REF:'ROOT',OFFSET:0,LIMIT:20});
  assert.equal(tv.put(list).STATUS.RESULT,'BUSY');
  assert.equal(tv.get().ITEM.NEXT,request.SEQ+1);
  tv.advance(1749);
  assert.equal(tv.observe().actualStarts,0);
  tv.advance(501);
  const {id,position_ms} = tv.player('GET').ITEM;
  assert.equal(position_ms,500);
  assert.deepEqual(tv.poll(request),{VERSION:1,SEQ:request.SEQ,STATE:'STARTED',ID:id});
  assert.equal(tv.observe().actualStarts,1);
  assert.equal(tv.observe().playPuts,1);
  assert.equal(tv.observe().duplicates,0);
  assert.equal(tv.put(list).ITEM.STATE,'PAGE');
});

test('a revoked visit cannot finish a reserved PLAY', () => {
  const tv = joint('play-pending'), request = filmPlay(tv)(0);
  assert.equal(tv.put(request).ITEM.STATE,'PENDING');
  tv.flags.add('revoke');
  tv.advance(2000);
  assert.equal(tv.poll(request).STATE,'ALLOW_ON_TV');
  assert.equal(tv.observe().actualStarts,0);
});

test('one lost PLAY starts once. Browsing and invalid replacements leave the old film running', () => {
  const {flags,list,request,send,put,poll,observe,advance,player} = joint('lost-play');
  const source = list().ROWS[0];
  const films = list(list(source.REF).ROWS[0].REF);
  const [first,second] = films.ROWS;
  const play = request('PLAY',{LIST:films.LIST,REF:first.REF,MODE:'RESUME'});
  assert.equal(put(play).dropReply,true);
  assert.equal(observe().actualStarts,1);
  advance(500);
  const {ID} = poll(play);
  assert.equal(poll(play).ID,ID);
  assert.equal(observe().recoveredPlays,1);
  assert.equal(observe().playback.startMs,724000);
  flags.delete('lost-play');
  // Opening a second title and returning to the list has no playback side effect.
  assert.equal(send('TITLE',{REF:second.REF}).STATE,'TITLE');
  assert.equal(list().STATE,'PAGE');
  assert.equal(observe().playPuts,1);
  assert.equal(send('PLAY',{LIST:list().LIST,REF:second.REF,MODE:'START'}).STATE,'UNAVAILABLE');
  flags.add('unavailable');
  assert.equal(send('PLAY',{LIST:films.LIST,REF:first.REF,MODE:'START'}).STATE,'UNAVAILABLE');
  flags.delete('unavailable');
  assert.equal(observe().actualStarts,1);
  assert.equal(observe().savedPositions,0);
  assert.equal(player('GET').ITEM.id,ID);
  advance(734);
  const replacement = send('PLAY',{LIST:films.LIST,REF:second.REF,MODE:'START'});
  assert.equal(replacement.STATE,'STARTED');
  assert.equal(observe().actualStarts,2);
  assert.equal(observe().replacements,1);
  assert.equal(observe().lastSavedMs,725234);
  assert.equal(observe().playback.startMs,0);
  assert.equal(send('TITLE',{REF:first.REF}).ROW.RESUME_MS,725234);
  assert.equal(player('PUT',{id:replacement.ID,action:'next'}).ITEM.title,'City Gates');
  assert.equal(observe().nexts,1);
  assert.equal(observe().actualStarts,2);
  assert.equal(observe().playback.queueIndex,2);
  flags.add('locked');
  assert.equal(send('PLAY',{LIST:films.LIST,REF:first.REF,MODE:'START'}).STATE,'STALE');
  assert.equal(player('GET').ITEM.title,'City Gates');
});

test('a replaced USB video preserves its paused position. Revoke while playing shows a notice only', () => {
  const {flags,list,session,send,player,observe,advance} = joint('eight');
  const [server,usb] = list().ROWS;
  const artists = list(server.REF).ROWS.find(row => row.NAME === 'Artists');
  assert.equal(list(artists.REF).ROWS.length,8);
  const {LIST,ROWS:[first,second]} = list(list(usb.REF).ROWS[0].REF);
  const {ID:id} = send('PLAY',{LIST,REF:first.REF,MODE:'START'});
  advance(3199);
  player('PUT',{id,action:'pause'});
  advance(1000);
  send('PLAY',{LIST,REF:second.REF,MODE:'START'});
  assert.equal(observe().lastSavedMs,3199);
  const row = send('TITLE',{REF:first.REF}).ROW;
  assert(row.FLAGS.includes('RESUME'));
  assert.equal(row.RESUME_MS,3199);
  send('PLAY',{LIST,REF:first.REF,MODE:'RESUME'});
  assert.equal(observe().playback.positionMs,3199);
  flags.add('revoke');
  assert.equal(observe().access,'ALLOW_ON_TV');
  flags.delete('revoke');
  session().send('ASK');
  assert.equal(observe().notices,1);
  assert.equal(observe().question,false);
  assert.equal(player('GET').ITEM.state,'plays');
});

test('access, slow search and interruption never disclose data without permission', () => {
  const {flags,get,session,put,poll,advance,logs} = fixture('slow-search','slow-art');
  assert.deepEqual(get().ITEM,{VERSION:1,STATE:'CLOSED'});
  flags.add('open');
  const {send,list,request} = session();
  assert.equal(send('ASK').STATE,'ALLOW_ON_TV');
  assert.equal(list().STATE,'ALLOW_ON_TV');
  flags.add('allow');
  assert.equal(get().ITEM.STATE,'READY');
  const [server,usb] = list().ROWS;
  assert(!usb.FLAGS.includes('SEARCH'));
  const query = request('SEARCH',{REF:server.REF,QUERY:'Harbor',OFFSET:0,LIMIT:20});
  assert.equal(put(query).ITEM.STATE,'PENDING');
  advance(500);
  assert.equal(poll(query).STATE,'PENDING');
  advance(1600);
  const [film] = poll(query).ROWS;
  const art = request('ART',{REF:film.REF});
  assert.equal(put(art).ITEM.STATE,'PENDING');
  assert.deepEqual(send('TITLE',{REF:film.REF}).ROW,film);
  assert.equal(poll(art).STATE,'STALE');
  flags.delete('slow-art');
  const image = request('ART',{REF:film.REF});
  assert.match(put(image).ITEM.JPEG,/^\/9j\//);
  flags.delete('allow');
  assert.deepEqual(poll(image),{VERSION:1,SEQ:image.SEQ,STATE:'ALLOW_ON_TV'});
  assert.notEqual(get().ITEM.VISIT,image.VISIT);
  flags.add('old');
  assert.equal(get().STATUS.RESULT,'URI_NOT_FOUND');
  assert(!logs.some(line => /Harbor|[a-f0-9]{32}/i.test(line)));
});

test('paging, lost resume, queue, unavailable title and lock rotation', () => {
  const {flags,get,session,put,poll,player,logs} = fixture('open','allow','lost-play');
  const {send,list,request} = session();
  const server = list().ROWS[0], films = list(server.REF).ROWS[0];
  const {LIST,ROWS,NEXT_OFFSET} = list(films.REF);
  assert.equal(list(films.REF,NEXT_OFFSET).ROWS.length,1);
  const REF = ROWS[0].REF;
  const play = request('PLAY',{LIST,REF,MODE:'RESUME'});
  assert.equal(put(play).dropReply,true);
  const {ID} = poll(play);
  assert.equal(player('GET').ITEM.position_ms,ROWS[0].RESUME_MS);
  assert.equal(put(play).ITEM.ID,ID);
  assert.equal(put({...play,MODE:'START'}).STATUS.RESULT,'INVALID_PARAMETER');
  assert.equal(player('PUT',{id:ID,action:'next'}).ITEM.title,ROWS[1].NAME);
  assert(logs.some(line => line.includes('resumes=1') && line.includes('duplicates=1')));
  flags.add('unavailable');
  assert.equal(send('PLAY',{LIST,REF,MODE:'START'}).STATE,'UNAVAILABLE');
  flags.add('locked');
  assert.equal(send('TITLE',{REF}).STATE,'STALE');
  assert.notEqual(get().ITEM.VISIT,play.VISIT);
});

test('only a page renews the snapshot while title, art and play always check live', () => {
  for (const search of [false,true]) {
    const {flags,advance,get,session} = fixture('open','allow');
    const {send,list} = session();
    const server = list().ROWS[0], films = list(server.REF).ROWS[0];
    const page = OFFSET => search ?
      send('SEARCH',{REF:server.REF,QUERY:'Harbor',OFFSET,LIMIT:1}) :
      send('LIST',{REF:films.REF,OFFSET,LIMIT:1});
    const {LIST,ROWS:[{REF}]} = page(0);
    flags.add('unavailable');
    advance(59000);
    const second = page(1);
    assert.equal(second.ROWS[0].NAME,'Harbor Run');
    advance(2000);
    assert.deepEqual(page(1).ROWS,second.ROWS);
    advance(59000);
    get();
    for (const op of ['TITLE','ART']) assert.equal(send(op,{REF}).STATE,'UNAVAILABLE');
    assert.equal(send('PLAY',{LIST,REF,MODE:'START'}).STATE,'UNAVAILABLE');
    advance(1001);
    const expired = page(1);
    assert.equal(expired.LIST,LIST);
    assert.equal(expired.ROWS[0]?.NAME,search ? undefined : 'City Gates');
    flags.delete('unavailable');
    const fresh = page(0);
    assert.equal(fresh.LIST,LIST);
    assert.equal(fresh.ROWS[0].NAME,'Harbor Lights');
    assert.deepEqual(page(1).ROWS,second.ROWS);
  }
});

test('evicting a source list leaves later lists usable and requires new source references', () => {
  const {get,session} = fixture('open','allow');
  const visit = get().ITEM.VISIT;
  const {list,send} = session();
  const server = list().ROWS[0];
  const films = list(server.REF).ROWS[0];
  const movies = list(films.REF);
  assert.equal(list(films.REF,movies.NEXT_OFFSET).LIST,movies.LIST);
  const search = (QUERY,OFFSET = 0) => send('SEARCH',{REF:server.REF,QUERY,OFFSET,LIMIT:1});
  const matches = search('Harbor');
  assert.notEqual(matches.LIST,movies.LIST);
  assert.equal(search('Harbor',1).LIST,matches.LIST);
  for (const query of ['Lights','Run','City','Blue']) assert.equal(search(query).STATE,'PAGE');
  // Eight lists are still live. A ninth distinct list evicts the oldest.
  assert.equal(list(server.REF).ROWS[0].REF,films.REF);
  assert.equal(search('Dawn').STATE,'PAGE');
  assert.equal(list(server.REF).STATE,'STALE');
  assert.equal(list(films.REF).STATE,'PAGE');
  assert.equal(get().ITEM.VISIT,visit);
  const fresh = list().ROWS[0];
  assert.notEqual(fresh.REF,server.REF);
  assert.equal(list(fresh.REF).STATE,'PAGE');
});

for (const limit of [20,8]) test('1,000 artists down and up, one loss and revoke, limit '+limit, () => {
  const {flags,logs,session,put,poll} = fixture('open','allow','many','lost-list');
  const {list,request} = session();
  const server = list().ROWS[0], shelf = list(server.REF).ROWS.find(row => row.NAME === 'Artists');
  const names = new Set();
  let id, first, last, latest, drops = 0;
  function read(OFFSET) {
    latest = request('LIST',{REF:shelf.REF,OFFSET,LIMIT:limit});
    const reply = put(latest);
    if (reply.dropReply) {
      drops++;
      assert.equal(OFFSET,Math.ceil(500/limit)*limit);
    }
    const page = reply.dropReply ? poll(latest) : reply.ITEM;
    id ??= page.LIST;
    assert.equal(page.LIST,id);
    assert.equal(page.NEXT_OFFSET,OFFSET === 1000-limit ? null : OFFSET+limit);
    assert.equal(page.ROWS.length,limit);
    for (const [i,row] of page.ROWS.entries()) {
      assert.equal(row.SUBTITLE,'Artist '+String(OFFSET+i+1).padStart(4,'0'));
      names.add(row.NAME);
    }
    return page.ROWS[0].REF;
  }
  for (let offset = 0; offset < 1000; offset += limit) {
    last = read(offset);
    first ??= last;
  }
  assert.equal(names.size,1000);
  assert.equal(list(first).STATE,'STALE');
  assert.equal(list(last).STATE,'PAGE');
  assert.equal(read(1000-limit),last);
  for (let offset = 1000-2*limit; offset > 0; offset -= limit) read(offset);
  const refreshed = read(0);
  assert.notEqual(refreshed,first);
  assert.equal(drops,1);
  assert(logs.some(line => line.includes('peakRefs=200') && line.includes('evictedRefs=1600') &&
    line.includes('pageDrops=1') && line.includes('recoveredPages=1')));
  assert.equal(list(last).STATE,'STALE');
  assert.equal(list(refreshed).STATE,'PAGE');
  read(0);
  flags.delete('allow');
  assert.deepEqual(poll(latest),{VERSION:1,SEQ:latest.SEQ,STATE:'ALLOW_ON_TV'});
  flags.add('allow');
  assert.equal(session().list(refreshed).STATE,'STALE');
});

test('search pages recover on their own list, separate from the browsed shelf', () => {
  const {session,put,poll} = fixture('open','allow','many','lost-list');
  const {request,list} = session();
  const server = list().ROWS[0];
  const shelf = list(server.REF).ROWS.find(row => row.NAME === 'Artists');
  const browse = list(shelf.REF);
  const query = OFFSET => request('SEARCH',{REF:server.REF,QUERY:'Artist',OFFSET,LIMIT:20});
  const search = put(query(0)).ITEM, middle = query(500);
  assert.notEqual(search.LIST,browse.LIST);
  assert.equal(put(middle).dropReply,true);
  assert.equal(poll(middle).LIST,search.LIST);
  assert.equal(put(query(520)).ITEM.ROWS[0].SUBTITLE,'Artist 0521');
  assert.equal(list(shelf.REF,500).LIST,browse.LIST);
});

test('long USB titles fit both library and narrower playback labels', () => {
  const {session,player} = fixture('open','allow');
  const {list,send} = session();
  const usb = list().ROWS[1], trips = list(usb.REF).ROWS[0];
  const {LIST,ROWS} = list(trips.REF);
  const {REF,NAME} = ROWS[1];
  assert([...NAME].length >= 90 && [...NAME].length <= 96);
  assert.equal(send('TITLE',{REF}).ROW.NAME,NAME);
  assert.equal(send('PLAY',{LIST,REF,MODE:'START'}).STATE,'STARTED');
  assert.equal(player('GET').ITEM.title.length,64);
});
