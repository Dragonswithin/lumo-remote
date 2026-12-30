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
