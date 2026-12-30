// Headless Player v1 protocol rehearsal. No Android runtime, sockets or filesystem.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {playerLibrary} from './playerLibrary.mjs';

function fixture(...initial) {
  let clock = 0;
  const flags = new Set(initial), logs = [];
  const {library,player} = playerLibrary(key => flags.has(key),() => flags.has('open'),() => clock,
    (...parts) => logs.push(parts.join(' ')));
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
  return {flags,logs,get,put,poll,session,player,advance:ms => clock += ms};
}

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

test('one artist list survives scrolling 1,000 rows down and up, losing one reply and revoking access', () => {
  const {flags,logs,session,put,poll} = fixture('open','allow','many','lost-list');
  const {list,request} = session();
  const server = list().ROWS[0], shelf = list(server.REF).ROWS.find(row => row.NAME === 'Artists');
  const names = new Set();
  let id, first, last, latest, drops = 0;
  function read(OFFSET) {
    latest = request('LIST',{REF:shelf.REF,OFFSET,LIMIT:20});
    const reply = put(latest);
    if (reply.dropReply) {
      drops++;
      assert.equal(OFFSET,500);
    }
    const page = reply.dropReply ? poll(latest) : reply.ITEM;
    id ??= page.LIST;
    assert.equal(page.LIST,id);
    assert.equal(page.NEXT_OFFSET,OFFSET === 980 ? null : OFFSET+20);
    assert.equal(page.ROWS.length,20);
    for (const [i,row] of page.ROWS.entries()) {
      assert.equal(row.SUBTITLE,'Artist '+String(OFFSET+i+1).padStart(4,'0'));
      names.add(row.NAME);
    }
    return page.ROWS[0].REF;
  }
  for (let offset = 0; offset <= 980; offset += 20) {
    last = read(offset);
    first ??= last;
  }
  assert.equal(names.size,1000);
  assert.equal(list(first).STATE,'STALE');
  assert.equal(list(last).STATE,'PAGE');
  assert.equal(read(980),last);
  for (let offset = 960; offset > 0; offset -= 20) read(offset);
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
