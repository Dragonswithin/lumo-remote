// One disposable Android 17 AVD and the paired loopback TV. The peer keeps sequence
// numbers and aggregate counts only. Screenshots show only empty or masked fields.
import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';

const sample = '73';
const uncertain = '8', pending = '246', discarded = '59';
const modifiers = new Set(['CTRL','ALT','SHIFT','SUPER']);
const specials = new Set(['ESC','TAB','ENTER','BACKSPACE','DELETE','INSERT','HOME','END','PAGE_UP','PAGE_DOWN',
  'UP','DOWN','LEFT','RIGHT','SPACE','SUPER']);
const functionKey = /^F([1-9]|1[0-2])$/;
const exact = (obj,...fields) => obj && typeof obj === 'object' && !Array.isArray(obj) &&
  Object.keys(obj).length === fields.length && fields.every(key => Object.hasOwn(obj,key));

function validEvent(event) {
  if (event?.T === 'S') {
    const text = event.TEXT;
    return exact(event,'T','TEXT') && typeof text === 'string' && text.length > 0 && [...text].length <= 256 &&
      !/[\p{Cc}\p{Cs}]/u.test(text) && Buffer.from(text,'utf8').toString('utf8') === text;
  }
  if (event?.T !== 'K' || (!exact(event,'T','KEY') && !exact(event,'T','KEY','MODS'))) return false;
  const {KEY,MODS = []} = event;
  if (typeof KEY !== 'string' || !Array.isArray(MODS) || new Set(MODS).size !== MODS.length ||
      !MODS.every(value => modifiers.has(value))) return false;
  return specials.has(KEY) || functionKey.test(KEY) ||
    (/^([A-Z0-9]|MINUS|EQUAL)$/.test(KEY) && MODS.some(value => value !== 'SHIFT'));
}

function blocked({KEY,MODS = []}) {
  return (KEY === 'BACKSPACE' || functionKey.test(KEY)) && MODS.includes('CTRL') && MODS.includes('ALT');
}

export function desktopKeys() {
  const counts = {gets:0,batches:0,characters:0,keys:0,shiftTab:0,plainTab:0,rejected:0,duplicate:0,invalid:0,
    drops:0,closedTab:0,startTab:0,start:0};
  const visits = new Map();
  const error = RESULT => ({STATUS:{RESULT}});
  let expected = sample, sampleMatches = true, dropNext = false, lost, closed = false;
  const typed = () => sampleMatches && counts.characters === expected.length;
  function invalid() {
    counts.invalid++;
    return error('INVALID_PARAMETER');
  }
  function request(method,body,available) {
    if (closed) available = false;
    if (!available) visits.clear();
    if (method === 'GET') {
      counts.gets++;
      return {ITEM:{VERSION:1,AVAILABLE:available}};
    }
    if (method !== 'PUT' || !exact(body,'VERSION','VISIT','SEQ','EVENTS') || body.VERSION !== 1 ||
        !Number.isInteger(body.VISIT) || body.VISIT < 0 || body.VISIT > 0xffffffff ||
        !Number.isSafeInteger(body.SEQ) || body.SEQ < 1 || !Array.isArray(body.EVENTS) ||
        body.EVENTS.length < 1 || body.EVENTS.length > 32 || Buffer.byteLength(JSON.stringify(body),'utf8') > 1024 ||
        !body.EVENTS.every(validEvent)) return invalid();
    const {VISIT,SEQ,EVENTS} = body;
    const first = EVENTS[0];
    const digit = EVENTS.length === 1 && first.T === 'S' && first.TEXT === uncertain;
    if (lost && VISIT === lost.visit && SEQ === lost.seq) {
      if (!digit) return invalid();
      counts.drops++;
      return {dropReply:true};
    }
    if (!available) {
      if (closed) {
        if (EVENTS.length !== 1 || first.KEY !== 'TAB' || first.MODS?.length) return invalid();
        counts.closedTab++;
      }
      return error('BLOCKED');
    }
    const last = visits.get(VISIT) ?? 0;
    if (SEQ <= last) {
      counts.duplicate++;
      return {};
    }
    if (SEQ !== last+1) return invalid();
    if (dropNext && !digit) return invalid();
    visits.delete(VISIT);
    visits.set(VISIT,SEQ);
    if (visits.size > 8) visits.delete(visits.keys().next().value);
    counts.batches++;
    if (EVENTS.some(blocked)) {
      counts.rejected++;
      return error('BLOCKED');
    }
    for (const {T,TEXT,KEY,MODS = []} of EVENTS) {
      if (T === 'S') {
        sampleMatches &&= expected.startsWith(TEXT,counts.characters);
        counts.characters += [...TEXT].length;
      } else {
        counts.keys++;
        if (KEY === 'TAB' && MODS.length === 1 && MODS[0] === 'SHIFT') counts.shiftTab++;
        if (KEY === 'TAB' && MODS.length === 1 && MODS[0] === 'SUPER') counts.startTab++;
        if (KEY === 'SUPER' && MODS.length === 0) counts.start++;
        if (KEY === 'TAB' && MODS.length === 0) counts.plainTab++;
      }
    }
    if (dropNext) {
      dropNext = false;
      lost = {visit:VISIT,seq:SEQ};
      counts.drops++;
      return {dropReply:true};
    }
    return {};
  }
  return {
    request,counts,typed,
    loseReply() { expected += uncertain; dropNext = true; },
    allowSend() { expected += pending; },
    setClosed(value) { closed = value; },
  };
}

export async function checkDesktop({desktop,pointer,devices,shell,ui,until,pkg,capture}) {
  const {counts} = desktop;
  const find = (nodes,label) => nodes.find(n => n.package === pkg && (n.text === label || n['content-desc'] === label));
  const wait = label => until('desktop control',async () => find(await ui(),label),16000);
  const touch = async node => {
    assert(node?.enabled === 'true');
    const [left,top,right,bottom] = node.bounds.match(/\d+/g).map(Number);
    assert(right > left && bottom > top);
    await shell('input','tap',String((left+right)>>1),String((top+bottom)>>1));
  };
  const tap = async label => touch(await until('enabled desktop control',async () => {
    const key = find(await ui(),label);
    return key?.enabled === 'true' && key;
  },16000));
  // Filter on the AVD so no input-method contents reach the host.
  const ime = () => shell("dumpsys input_method | grep -o 'mInputShown=true' | head -1");
  const field = 'Type on the desktop';
  const pad = 'Touchpad area';
  const privateEditor = nodes => nodes.some(n => n.package === pkg && n['content-desc'] === field &&
    n.class === 'android.widget.EditText' && n.focused === 'true' && n.password === 'true' && !n.text);
  const layouts = [];
  let stage = 'preparation';
  async function layout(name,width,height,density) {
    stage = name+' display';
    if (await ime()) {
      await shell('input','keyevent','KEYCODE_BACK');
      await until('IME dismissal',async () => !(await ime()));
    }
    const rotation = width > height ? '1' : '0';
    await shell('wm','density',String(density));
    await shell('wm','size',Math.min(width,height)+'x'+Math.max(width,height));
    // Android can restore rotation 0 a few seconds after resizing, after a first
    // landscape frame has already been drawn. Let the resized display settle first.
    await shell('wm','user-rotation','lock','0');
    if (rotation === '1') await delay(4500);
    const screen = await until('desktop remote settled',async () => {
      if (await shell('wm','user-rotation') !== 'lock '+rotation)
        await shell('wm','user-rotation','lock',rotation);
      const nodes = await ui();
      if (await shell('wm','user-rotation') !== 'lock '+rotation) return false;
      return nodes[0]?.bounds === '[0,0]['+width+','+height+']' && find(nodes,'Touchpad') &&
        (find(nodes,'Keyboard') || find(nodes,field)) && (find(nodes,pad) || find(nodes,'Down')) && nodes;
    });
    stage = name+' touchpad';
    if (!find(screen,pad)) await tap('Touchpad');
    await wait(pad);
    const controls = await until('typing field',async () => {
      const nodes = await ui();
      return (find(nodes,field) || find(nodes,'Keyboard')) && nodes;
    });
    if (!find(controls,field) || !(await ime())) await tap(find(controls,field) ? field : 'Keyboard');
    stage = name+' keyboard';
    await until('desktop IME visible',ime);
    const rows = await until('desktop field with IME',async () => {
      const nodes = await ui();
      return nodes[0]?.bounds === '[0,0]['+width+','+height+']' && privateEditor(nodes) && await ime() && nodes;
    });
    // Keep all three empty-field captures even if one of the layouts clips controls.
    await capture(name,width,height);
    const controlsVisible = Boolean(find(rows,'Tab') && find(rows,'Start key') && find(rows,pad) &&
      !rows.some(n => n.package === pkg && n.scrollable === 'true'));
    console.log('Desktop IME',name,'tab='+Number(!!find(rows,'Tab')),'pad='+Number(!!find(rows,pad)));
    layouts.push(controlsVisible);
    return rows;
  }

  const showIme = 'show_ime_with_hard_keyboard';
  const previous = await shell('settings','get','secure',showIme);
  try {
    await shell('settings','put','secure',showIme,'1');
    await layout('small',720,1520,320);
    await layout('landscape',2340,1080,420);
    await layout('large',1080,2340,420);
    stage = 'layout visibility';
    assert(layouts.every(Boolean));
    stage = 'touchpad click with IME';
    await tap(pad);
    await until('single pointer click',() => pointer.counts.U1 === 1);
    assert(await ime());
    stage = 'masked input';
    await shell('input','text',sample);
    await until('desktop text delivery',desktop.typed,8000);
    stage = 'one-shot modifier';
    await tap('Shift');
    await tap('Tab');
    await until('modified key',() => counts.shiftTab === 1,8000);
    await tap('Tab');
    await until('unmodified key',() => counts.plainTab === 1,8000);
    stage = 'Start label and wire key';
    await tap('Start key');
    await tap('Tab');
    await until('Start modifier',() => counts.startTab === 1,8000);
    await tap('Show function keys');
    await wait('F12');
    await capture('function',1080,2340);
    await tap('Show navigation keys');
    await wait('Start key');
    await capture('navigation',1080,2340);
    await tap('Start key');
    await until('standalone Start key',() => counts.start === 1,8000);
    await tap('Show main keys');
    stage = 'refused shortcut';
    await tap('Ctrl');
    await tap('Alt');
    await tap('Show function keys');
    await tap('F1');
    await wait('The TV declined that shortcut.');
    await delay(600);
    assert(counts.gets > 0 && desktop.typed() && counts.keys === 4 && counts.rejected === 1 &&
      !counts.invalid && !counts.duplicate && !devices.keys.length);
    assert(pointer.counts.D1 === 1 && pointer.counts.U1 === 1 && !pointer.snapshot().held);
    console.log('PASS desktop IME layouts, touchpad, masked typing, latch and refusal.');

    const small = await layout('small',720,1520,320);
    stage = 'lost reply';
    const before = counts.batches;
    desktop.loseReply();
    await shell('input','text',uncertain);
    await until('first lost reply',() => counts.drops > 0,5000);
    const started = performance.now();
    // Use the already measured key. A fresh UI dump would consume part of the retry window.
    await shell('input','text',pending);
    await touch(find(small,'Tab'));
    await shell('input','text',discarded);
    const queued = await ui();
    assert(privateEditor(queued) && !find(queued,'Send') && await ime());
    await capture('small-draft',720,1520);
    assert(performance.now()-started < 10000);
    await delay(Math.max(0,10000-(performance.now()-started)));
    stage = 'masked pending draft';
    const draft = await until('loss notice and Send',async () => {
      const nodes = await ui();
      return find(nodes,'Connection lost. Pending keys and text after them were dropped.') &&
        find(nodes,'Send')?.enabled === 'true' && privateEditor(nodes) && await ime() && nodes;
    },12000);
    assert(!draft.some(n => [pending,discarded].some(part =>
      n.text?.includes(part) || n['content-desc']?.includes(part))));
    assert(desktop.typed() && counts.batches === before+1 && counts.keys === 4 && !counts.invalid);
    await capture('small-loss',720,1520);
    stage = 'explicit Send';
    const drops = counts.drops;
    desktop.allowSend();
    await touch(find(draft,'Send'));
    await until('only the text before the pending key',desktop.typed,8000);
    const sent = await until('resumed desktop',async () => {
      const nodes = await ui();
      return privateEditor(nodes) && !find(nodes,'Send') && find(nodes,'Tab')?.enabled === 'true' && nodes;
    });
    assert(counts.batches === before+2 && counts.keys === 4 && !counts.invalid && !counts.duplicate);
    console.log('PASS desktop masked draft, one explicit Send and no delayed keys.');

    stage = 'desktop closed';
    desktop.setClosed(true);
    await touch(find(sent,'Tab'));
    await wait('The desktop closed on the TV.');
    await until('desktop dismissal',async () => !(await ime()) && find(await ui(),'Keyboard'));
    stage = 'ordinary TV keyboard';
    await tap('Keyboard');
    await until('empty ordinary TV field',async () => {
      const nodes = await ui();
      return find(nodes,'Type on the TV') && !find(nodes,field) && !find(nodes,'Tab') &&
        nodes.some(n => n.package === pkg && n.class === 'android.widget.EditText' &&
          n.focused === 'true' && n.password === 'false' && !n.text) && await ime();
    });
    await shell('input','keyevent','KEYCODE_BACK');
    const remote = await until('ordinary keyboard dismissal',async () => {
      const nodes = await ui();
      return !(await ime()) && find(nodes,'Keyboard') && (find(nodes,pad) || find(nodes,'Down')) && nodes;
    });
    if (find(remote,pad)) {
      await touch(find(remote,'Touchpad'));
      await wait('Down');
    }
    desktop.setClosed(false);
    assert(desktop.typed() && counts.closedTab === 1 && counts.batches === before+2 && counts.keys === 4 &&
      counts.drops === drops && !counts.invalid && !counts.duplicate && !devices.keys.length);
    console.log('PASS desktop closed, ordinary keyboard empty and dismissed with no TV keys.');
  } catch (error) {
    console.error('Desktop check failed during',stage);
    throw error;
  } finally {
    console.log('Desktop',Object.entries(counts).map(([name,value]) => name+'='+value).join(' '));
    if (previous === 'null') await shell('settings','delete','secure',showIme);
    else await shell('settings','put','secure',showIme,previous);
  }
}
