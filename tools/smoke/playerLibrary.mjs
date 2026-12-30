// One paired phone, one Wi-Fi TV. Touch/remove these files under $TMPDIR while running
// bluetooth_screens.mjs with LUMO_LIBRARY=1. No real media, users or network sources.
// library-open selects Player, library-closed forces CLOSED even there. library-allow
// grants access, removing it revokes access. library-old hides the endpoint, library-version
// reports a future version. library-slow-search and library-slow-art defer results 2 and 12 s.
// library-locked changes parental locks, library-unavailable makes the first film disappear
// on recheck. library-stale expires the next non-art read once. library-lost-play drops the
// HTTP reply after starting playback. library-many adds 1,000 artists under Harbor Media.
// library-lost-list drops just the first LIST or SEARCH reply at offset 500 or later.
// With LUMO_LIBRARY_JOINT=1, use real remote keys for the simulated TV question.
// library-revoke removes the grant, library-eight caps returned pages at eight rows
// and library-hold-list keeps a page at offset >=500 pending until removed.
// Use one library-play-* marker at a time. busy and unavailable are final ITEM states.
// pending accepts the request and finishes it after 2 s. rejected returns a BUSY error
// without accepting. legacy also returns that error but runs the same delayed PLAY.
// Only fixed operation names and counters go to stdout.
import {isDeepStrictEqual} from 'node:util';
import {playerQuestion} from './playerQuestion.mjs';

// Numeric keys are performers on the same sample album. Only opaque references go on the wire.
const firstNames = ('Ada Alba Ali Alma Ana Aron Ava Ben Cal Cara Carlo Clare Dara Dean Elin Erin Finn Hugo '+
  'Iris June Kai Leon Mira Nora Zoe').split(' ');
const lastNames = ('Avery Bell Blake Brooks Chen Cruz Diaz Ellis Flores Ford Gray Green Hall Hill James Jones '+
  'King Lane Lee Lewis Liu Long Martin Miles Moon Moore Moss Park Quinn Reed Rose Singh Stone Sun Taylor '+
  'Tran Vega West Wood Young').split(' ');
const artists = Array.from({length:1000},(_,i) => i+1);
const sources = {
  ROOT:['','',['server','usb']],
  server:['source','Harbor Media',['films','music','artists']],
  films:['shelf','Films',['lights','run','city']],
  music:['shelf','Music',['tide']],
  artists:['shelf','Artists',artists],
  tide:['album','Morning Tide',['blue','dawn']],
  usb:['source','USB Drive',['trips']],
  trips:['folder','Trips',['shore','letters']],
};
const titles = {
  lights:['film','Harbor Lights','Drama · 2024',5400000,724000,'Two friends restore an old lighthouse.'],
  run:['film','Harbor Run','Adventure · 2025',6480000,null,'A race along the coast.'],
  city:['film','City Gates','Documentary · 2023',3600000,null,'A walk around the old city.'],
  blue:['song','Blue Hour','Morning Tide',185000,null,'First track on Morning Tide.'],
  dawn:['song','At Dawn','Morning Tide',236000,null,'Second track on Morning Tide.'],
  shore:['video','Shore Walk','Trips',96000,null,'A short walk along the shore.'],
  letters:['video','Letters from the Northern Shore — A Field Guide to the Last Fishing Villages of the Outer Isles',
    'Trips',1425000,null,'A summer diary filmed on small islands.'],
};
// Baseline 64 × 64 grayscale JPEG. Each block codes a DC change of +32 or -32 and EOB.
const art = Buffer.from('ffd8ffdb004300'+'10'.repeat(64)+'ffc0000b080040004001011100'+
  'ffc400260001'+'00'.repeat(15)+'061001'+'00'.repeat(15)+'00ffda0008010100003f00'+
  '403e3e40'.repeat(16)+'ffd9','hex').toString('base64');

const fields = {
  ASK:[], LIST:['REF','OFFSET','LIMIT'], SEARCH:['REF','QUERY','OFFSET','LIMIT'],
  TITLE:['REF'], ART:['REF'], PLAY:['LIST','REF','MODE'],
};
const hex = value => typeof value === 'string' && /^[0-9a-f]{32}$/.test(value);
const range = (n,min,max) => Number.isInteger(n) && n >= min && n <= max;
const error = RESULT => ({STATUS:{RESULT}});
function valid(body) {
  const {VERSION,VISIT,SEQ,OP,REF,OFFSET,LIMIT,QUERY,LIST,MODE} = body;
  if (VERSION !== 1 || !hex(VISIT) || !range(SEQ,1,0xffffffff) || typeof OP !== 'string' ||
      !Object.hasOwn(fields,OP) || Buffer.byteLength(JSON.stringify(body)) > 4096 ||
      Object.keys(body).length !== fields[OP].length+4 || !fields[OP].every(k => Object.hasOwn(body,k))) return false;
  if (OP === 'ASK') return true;
  if (!hex(REF) && !(OP === 'LIST' && REF === 'ROOT')) return false;
  if (OP === 'PLAY') return hex(LIST) && ['START','RESUME'].includes(MODE);
  if (OP === 'SEARCH' && (typeof QUERY !== 'string' || !QUERY.trim() || [...QUERY].length > 128 ||
      /[\ud800-\udfff]/u.test(QUERY))) return false;
  return !['LIST','SEARCH'].includes(OP) || (range(OFFSET,0,5000) && range(LIMIT,1,20));
}

function row(key,REF,saved) {
  if (typeof key === 'number') {
    const first = firstNames[Math.floor((key-1)/lastNames.length)];
    const last = lastNames[(key-1)%lastNames.length];
    return {REF,KIND:'artist',NAME:first+' '+last,SUBTITLE:'Artist '+String(key).padStart(4,'0'),
      DURATION_MS:null,RESUME_MS:null,FLAGS:['LIST']};
  }
  const [KIND,NAME,detail,duration,initial] = sources[key] ?? titles[key];
  const resume = saved ?? initial;
  const FLAGS = sources[key] ? ['LIST'] : ['TITLE','ART','PLAY'];
  if (key === 'server') FLAGS.push('SEARCH');
  if (resume) FLAGS.push('RESUME');
  return {REF,KIND,NAME,SUBTITLE:sources[key] ? '' : detail,DURATION_MS:duration ?? null,RESUME_MS:resume ?? null,FLAGS};
}

export function playerLibrary(flag,opened,now = () => performance.now(),log = console.log,schedule = setTimeout) {
  const question = flag('joint') ? playerQuestion(now) : null;
  const counts = {gets:0,asks:0,polls:0,pending:0,cancelled:0,stale:0,unavailable:0,art:0,playPuts:0,
    starts:0,resumes:0,drops:0,duplicates:0,invalid:0,pages:0,rows:0,maxOffset:0,peakLists:0,peakRefs:0,
    evictedLists:0,evictedRefs:0,pageDrops:0,recoveredPages:0,playDrops:0,recoveredPlays:0,
    playPolls:0,playBusy:0,playUnavailable:0,playRejected:0,playLegacy:0,playPending:0,
    actualStarts:0,replacements:0,savedPositions:0,lastSavedMs:null,nexts:0,titles:0,searches:0,
    heldPages:0,releasedPages:0,lastOffset:0,lastLimit:0,lastRows:0};
  const report = (...op) => log('Library',...op,Object.entries(counts).map(([k,v]) => k+'='+v).join(' '));
  let serial = 0, visit, next, last, rejectedPlay, allowed, locked, many, stale = false, lostList = false;
  const token = () => (++serial).toString(16).padStart(32,'0');
  const lists = new Map();
  const saved = new Map();
  const hidden = key => (key === 'lights' && (locked || flag('unavailable'))) ||
    (!many && (key === 'artists' || typeof key === 'number'));
  const result = (SEQ,STATE,extra) => ({ITEM:{VERSION:1,SEQ,STATE,...extra}});
  function sync() {
    const open = opened() && !flag('closed');
    const grant = question ? question.sync(open,flag('revoke')) : flag('allow');
    const lock = flag('locked');
    if (!open || !visit || (allowed && !grant) || lock !== locked || next >= 0xffffffff) {
      if (last && !last.reply) counts.cancelled++;
      lists.clear();
      last = undefined;
      rejectedPlay = undefined;
      visit = open ? token() : undefined;
      next = 1;
    }
    if (!open) playing = undefined;
    allowed = grant;
    locked = lock;
    many = Boolean(question) || flag('many');
    if (!flag('stale')) stale = false;
    if (!flag('lost-list')) lostList = false;
    if (last && now()-last.at >= 30000) last = undefined;
    return !open ? 'CLOSED' : grant ? 'READY' : 'ALLOW_ON_TV';
  }

  function keypress(keys,bluetooth = false) {
    sync();
    question?.keypress(keys,bluetooth);
    sync();
  }

  let playing, track = 0;
  function position() {
    const {item,at} = playing;
    const elapsed = item.state === 'plays' ? Math.floor(now()-at) : 0;
    return Math.min(item.length_ms,item.position_ms+elapsed);
  }
  function observe() {
    const access = sync();
    const playback = playing ? {
      kind:playing.item.kind,state:playing.item.state,positionMs:position(),lengthMs:playing.item.length_ms,
      startMs:playing.startMs,queueIndex:playing.index,queueLength:playing.queue.length,
    } : {state:'idle'};
    return {...counts,...question?.status(),access,playback,heldPage:Boolean(last?.held && !last.reply)};
  }
  function start(queue,index,position) {
    const [kind,name,about,length_ms] = titles[queue[index]];
    // The playback endpoint has a shorter label limit than the library.
    const title = name.length <= 64 ? name : name.slice(0,63)+'…';
    const item = {kind,title,about,length_ms,state:'plays',position_ms:position,seekable:true,
      previous:index > 0,next:index+1 < queue.length,id:'1.1.'+(++track)};
    playing = {queue,index,item,at:now(),startMs:position};
    return item.id;
  }
  function player(method,body) {
    sync();
    if (!playing) return {ITEM:{state:'idle'}};
    const {queue,index,item} = playing;
    if (method === 'PUT') {
      if (body.id !== item.id) return error('INVALID_PARAMETER');
      item.position_ms = position();
      playing.at = now();
      if (body.action === 'pause') item.state = 'paused';
      else if (body.action === 'play') item.state = 'plays';
      else if (body.action === 'stop') playing = undefined;
      else if (body.action === 'seek' && range(body.position_ms,0,item.length_ms)) item.position_ms = body.position_ms;
      else if (body.action === 'next' && item.next && !hidden(queue[index+1])) {
        counts.nexts++;
        start(queue,index+1,0);
      }
      else if (body.action === 'previous' && item.previous && !hidden(queue[index-1])) start(queue,index-1,0);
      else return error('INVALID_PARAMETER');
    }
    return {ITEM:playing ? {...playing.item,position_ms:position()} : {state:'idle'}};
  }

  function items(parent,query) {
    if (query === undefined) return typeof parent === 'number' ? ['tide'] : sources[parent]?.[2];
    if (parent !== 'server') return;
    const candidates = Object.keys(titles).filter(id => !sources.trips[2].includes(id));
    if (many) candidates.push(...artists);
    const term = query.trim().toLowerCase();
    return candidates.filter(id => {
      const {NAME,SUBTITLE} = row(id);
      return (NAME+' '+SUBTITLE).toLowerCase().includes(term);
    });
  }

  function page(parent,query,seq,offset,limit) {
    // OFFSET and LIMIT locate a page within a list, never a new list.
    let list = [...lists.values()].find(entry => entry.parent === parent && entry.query === query);
    const at = now();
    const fresh = !list || offset === 0 || at-list.readAt > 60000;
    const visible = fresh ? items(parent,query)?.filter(id => !hidden(id)) : list.snapshot;
    if (!visible) return result(seq,'UNAVAILABLE');
    if (!list) {
      if (lists.size === 8) {
        lists.delete(lists.keys().next().value);
        counts.evictedLists++;
      }
      list = {id:token(),parent,query,refs:new Map()};
      lists.set(list.id,list);
      counts.peakLists = Math.max(counts.peakLists,lists.size);
    }
    list.snapshot = visible;
    list.readAt = at;
    // Keep the short Films pages for the existing early-page check.
    const size = Math.min(limit,parent === 'films' ? 2 : question && flag('eight') ? 8 : 20);
    const rows = visible.slice(offset,offset+size).map(id => {
      const prior = [...list.refs].find(([,key]) => key === id)?.[0];
      if (prior) list.refs.delete(prior);
      if (list.refs.size === 200) {
        list.refs.delete(list.refs.keys().next().value);
        counts.evictedRefs++;
      }
      const ref = prior ?? token();
      list.refs.set(ref,id);
      return row(id,ref,saved.get(id));
    });
    counts.pages++;
    counts.lastLimit = limit;
    counts.lastRows = rows.length;
    counts.lastOffset = offset;
    counts.rows += rows.length;
    counts.maxOffset = Math.max(counts.maxOffset,offset);
    counts.peakRefs = Math.max(counts.peakRefs,list.refs.size);
    const end = offset+rows.length;
    return result(seq,'PAGE',{LIST:list.id,ROWS:rows,NEXT_OFFSET:end < visible.length ? end : null});
  }

  function execute({OP,SEQ,REF,OFFSET,LIMIT,QUERY,LIST,MODE},refusal) {
    if (!allowed || OP === 'ASK') return result(SEQ,allowed ? 'READY' : 'ALLOW_ON_TV');
    if (OP !== 'ART' && OP !== 'PLAY' && !stale && flag('stale')) {
      stale = true;
      return result(SEQ,'STALE');
    }
    const owner = [...lists.values()].find(list => list.refs.has(REF));
    const key = REF === 'ROOT' ? 'ROOT' : owner?.refs.get(REF);
    if (!key || (OP === 'PLAY' && !lists.has(LIST))) return result(SEQ,'STALE');
    if (hidden(key)) return result(SEQ,'UNAVAILABLE');
    if (OP === 'LIST' || OP === 'SEARCH') return page(key,QUERY,SEQ,OFFSET,LIMIT);
    if (!titles[key]) return result(SEQ,'UNAVAILABLE');
    if (OP === 'TITLE') {
      counts.titles++;
      return result(SEQ,'TITLE',{ROW:row(key,REF,saved.get(key)),ABOUT:titles[key][5]});
    }
    if (OP === 'ART') {
      counts.art++;
      return result(SEQ,'ART',{JPEG:art});
    }
    const resume = MODE === 'RESUME';
    const from = resume ? saved.get(key) ?? titles[key][4] : 0;
    if (owner.id !== LIST || !owner.snapshot.includes(key) || (resume && !from)) return result(SEQ,'UNAVAILABLE');
    const queue = items(owner.parent,owner.query)?.filter(id => titles[id] && !hidden(id));
    const index = queue?.indexOf(key) ?? -1;
    if (index < 0) return result(SEQ,'UNAVAILABLE');
    if (refusal) return result(SEQ,refusal);
    // All membership, lock and resume checks precede any change to the current item.
    if (playing) {
      counts.replacements++;
      if (['film','video'].includes(playing.item.kind)) {
        counts.lastSavedMs = position();
        saved.set(playing.queue[playing.index],counts.lastSavedMs);
        counts.savedPositions++;
      }
    }
    counts[resume ? 'resumes' : 'starts']++;
    counts.actualStarts++;
    return result(SEQ,'STARTED',{ID:start(queue,index,from)});
  }

  function answer() {
    if (last.reply) return last.reply;
    if (last.delayedPlay || now() < last.due || (last.held && flag('hold-list'))) {
      counts.pending++;
      return result(last.body.SEQ,'PENDING');
    }
    if (last.held) counts.releasedPages++;
    return last.reply = execute(last.body,last.refusal);
  }
  function request(body,poll) {
    const {SEQ,OP} = body;
    if (!visit) return result(SEQ,'CLOSED');
    if (!allowed && (body.VISIT !== visit || poll)) return result(SEQ,'ALLOW_ON_TV');
    if (body.VISIT !== visit) return result(SEQ,'STALE');
    if (poll) {
      if (rejectedPlay === SEQ || (last?.body.SEQ === SEQ && last.body.OP === 'PLAY')) counts.playPolls++;
      if (last?.body.SEQ !== SEQ) return result(SEQ,'STALE');
      const reply = answer();
      if (last.droppedPage && reply.ITEM.STATE === 'PAGE') {
        counts.recoveredPages++;
        last.droppedPage = false;
      }
      if (last.droppedPlay && reply.ITEM.STATE === 'STARTED') {
        counts.recoveredPlays++;
        last.droppedPlay = false;
      }
      return reply;
    }
    if (OP === 'PLAY') counts.playPuts++;
    if (last?.body.SEQ === SEQ) {
      if (!isDeepStrictEqual(last.body,body)) return error('INVALID_PARAMETER');
      counts.duplicates++;
      return answer();
    }
    if (SEQ !== next) return error('INVALID_PARAMETER');
    const play = allowed && OP === 'PLAY';
    if (play && flag('play-rejected')) {
      rejectedPlay = SEQ;
      counts.playRejected++;
      return error('BUSY');
    }
    if (last && !last.reply) {
      if (last.body.OP === 'PLAY' || !['LIST','SEARCH','TITLE','PLAY'].includes(OP)) return error('BUSY');
      counts.cancelled++;
    }
    rejectedPlay = undefined;
    next++;
    if (OP === 'ASK') {
      counts.asks++;
      if (!allowed) question?.ask(Boolean(playing));
    }
    if (OP === 'SEARCH') counts.searches++;
    const wait = OP === 'SEARCH' && flag('slow-search') ? 2000 : OP === 'ART' && flag('slow-art') ? 12000 : 0;
    last = {body,at:now(),due:now()+(allowed ? wait : 0)};
    if (play) {
      const legacy = flag('play-legacy');
      if (legacy || flag('play-pending')) {
        counts.playPending++;
        const job = last;
        job.delayedPlay = true;
        // This is TV work. Polling only observes it, and a revoked visit cannot finish it.
        schedule(() => {
          sync();
          if (last === job) job.reply = execute(body);
        },2000);
        if (legacy) {
          counts.playLegacy++;
          return error('BUSY');
        }
      } else if (flag('play-busy')) {
        counts.playBusy++;
        last.refusal = 'BUSY';
      } else if (flag('play-unavailable')) {
        counts.playUnavailable++;
        last.refusal = 'UNAVAILABLE';
      }
    }
    if (question && allowed && body.OFFSET >= 500 && flag('hold-list')) {
      last.held = true;
      counts.heldPages++;
    }
    const reply = answer();
    if (play && (reply.ITEM.STATE === 'STARTED' || last.refusal) && flag('lost-play')) {
      last.droppedPlay = true;
      counts.playDrops++;
      counts.drops++;
      return {dropReply:true};
    }
    if (!lostList && body.OFFSET >= 500 && flag('lost-list') && ['PAGE','PENDING'].includes(reply.ITEM.STATE)) {
      lostList = last.droppedPage = true;
      counts.pageDrops++;
      counts.drops++;
      return {dropReply:true};
    }
    return reply;
  }
  function library(path,method,body) {
    const state = sync();
    if (flag('old')) return error('URI_NOT_FOUND');
    if (flag('version')) return {ITEM:{VERSION:2,STATE:'CLOSED'}};
    const poll = path.includes('?');
    if (method === 'GET' && !poll) {
      counts.gets++;
      report('GET');
      return {ITEM:{VERSION:1,STATE:state,...(visit ? {VISIT:visit,NEXT:next} : {})}};
    }
    if (poll && method === 'GET') {
      const params = new URLSearchParams(path.slice(path.indexOf('?')+1));
      body = {VISIT:params.get('VISIT'),SEQ:Number(params.get('SEQ'))};
      if ([...params].length !== 2 || !hex(body.VISIT) || !range(body.SEQ,1,0xffffffff)) body = null;
      counts.polls++;
    } else if (method !== 'PUT' || poll || !body || !valid(body)) body = null;
    const reply = body ? request(body,poll) : error('INVALID_PARAMETER');
    if (reply.STATUS?.RESULT === 'INVALID_PARAMETER') counts.invalid++;
    if (reply.ITEM?.STATE === 'STALE') counts.stale++;
    if (reply.ITEM?.STATE === 'UNAVAILABLE') counts.unavailable++;
    if (body) report(poll ? 'POLL' : body.OP,'seq='+body.SEQ,...(body.OFFSET == null ? [] : ['offset='+body.OFFSET]));
    else report();
    return reply;
  }
  return {library,player,report,keypress,observe};
}
