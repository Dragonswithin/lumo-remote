// Convert the Android PictureMap instrumentation output to a tab-separated comparison.
// Read offline from saved logs. Validate each run and its restoration before writing any rows.
// Ignore unrelated Android output. Never copy raw values, mode labels or instrument errors.
import {readFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';

const inventory = readFileSync(new URL('../docs/reference/tv.tsv', import.meta.url),'utf8');
const labels = new Map();
for (const line of inventory.split('\n')) {
  const [path, label] = line.split('\t');
  if (/^picture\/(more_picture\/)?\w+$/.test(path)) labels.set(path.split('/').at(-1), label.replace('™',''));
}
labels.set('hdmi_color','HDMI Full UHD Color');
const modes = ['Standard','Calibrated','Calibrated Dark','Vivid','Game','Computer','Movie','Sports'];
const allowed = ['enabled','disabled','missing','read-only','no choices'];
const stages = ['start','baseline','alternate','restored','end','read'];
const direct = ['hdmi_color','color_space','game_low_latency'];

function check(ok) {
  if (!ok) throw Error('Check the picture test output and restoration before using these results.');
}

function flag(name, item) {
  check(allowed.includes(item?.state) && typeof item.value === 'string');
  check(item.hidden === undefined || typeof item.hidden === 'boolean');
  if (direct.includes(name) && item.state !== 'missing') {
    if (!item.direct || item.direct === 'unknown' || item.directValue === undefined) return 'unconfirmed';
    if (item.direct !== item.state || item.value !== item.directValue) return 'conflict';
  }
  return item.hidden ? item.state+' + hidden' : item.state;
}

function parseLog(log) {
  const readings = [];
  let verified = false, finished = false;
  for (const raw of log.split(/\r?\n/)) {
    const line = raw.trim().replace(/^MAP /,'');
    if (line.startsWith('row ')) {
      check(!finished && !verified);
      const row = JSON.parse(line.slice(4));
      check(stages.includes(row.stage) && /^(cast|hdmi[1-9]\d?)$/.test(row.source));
      check(typeof row.mode === 'string' && row.mode.length && row.signal && row.controls);
      row.mode = row.mode.replace(/\*$/,'');
      row.latency = row.controls.game_low_latency?.value;
      check(Object.keys(row.controls).length === 20);
      for (const [key, item] of Object.entries(row.controls)) {
        check(labels.has(key));
        flag(key, item);
      }
      readings.push(row);
    } else if (line === 'verified original input, preset and values') {
      check(!verified && !finished && readings.at(-1)?.stage === 'end');
      verified = true;
    } else if (line.startsWith('finish ')) {
      check(!finished && line === 'finish '+readings.length+' rows ok');
      finished = true;
    } else if (/^(warning |stopped |invalid test options)/.test(line)) check(false);
  }
  check(finished && readings.length);
  if (readings.length === 1) {
    check(readings[0].stage === 'read');
    return readings;
  }
  const first = readings[0], last = readings.at(-1);
  check(verified && first.stage === 'start' && first.source !== 'cast' && readings.length >= 3);
  compare(first, last, true);
  const anchor = readings[1].source === 'cast' ? readings[1] : first;
  const selected = readings[1].source;
  check(selected === 'cast' || selected === first.source);
  const result = [];
  for (let i=1; i<readings.length-1; i++) {
    const base = readings[i];
    check(base.stage === 'baseline' && base.source === selected);
    compareSignal(anchor, base);
    result.push(base);
    if (readings[i+1].stage !== 'alternate') {
      check(['baseline','end'].includes(readings[i+1].stage));
      continue;
    }
    const next = readings[++i], restored = readings[++i];
    check(restored?.stage === 'restored' && [base.latency,next.latency].sort().join() === 'Off,On');
    compare(base, next, false);
    compare(base, restored, true);
    result.push(next);
  }
  if (selected === 'cast') result.push(last);
  return result;
}

function compareSignal(a, b) {
  for (const key of ['resolution','vertical_frequency','source_type','hdr']) check(a.signal[key] === b.signal[key]);
}

function compare(a, b, restored) {
  check(a.source === b.source && a.mode === b.mode);
  compareSignal(a, b);
  if (restored) {
    for (const [k, v] of Object.entries(a.controls)) {
      const final = b.controls[k];
      check(v.value !== 'other' && v.value === final?.value);
      if (direct.includes(k) && v.state !== 'missing') {
        check(v.directValue === v.value && final.directValue === final.value);
      }
    }
  }
}

function signal(row) {
  if (row.source === 'cast') return 'Internal';
  const {resolution:res,vertical_frequency:hz,hdr} = row.signal;
  const size = /^(?:\d{3,4}p|\d{3,4}x\d{3,4}|4k)$/i.test(res) ? res : '?';
  const rate = /^\d{1,3}(?:\.\d{1,3})?(?:Hz)?$/i.test(hz) ? String(hz).replace(/Hz$/i,'') : '?';
  const range = hdr === 'No' ? 'SDR' : ['Yes','HDR','HDR10','Dolby Vision'].includes(hdr) ? 'HDR' : '?';
  return size+' / '+rate+' Hz / '+range;
}

export function comparison(logs) {
  const rows = logs.flatMap(parseLog);
  check(rows.length);
  const fields = Object.keys(rows[0].controls);
  check(fields.every(k => labels.has(k)) && direct.every(k => fields.includes(k)));
  const lines = [['Source','Signal','Preset','Stage','Latency tested',...fields.map(k=>labels.get(k))]];
  for (const row of rows) {
    const source = row.source === 'cast' ? 'SmartCast' : row.source.toUpperCase();
    const preset = modes.find(m=>m.toLowerCase() === row.mode.toLowerCase()) ?? 'Custom';
    const latency = ['On','Off'].includes(row.latency) ? row.latency : 'unknown';
    lines.push([source,signal(row),preset,row.stage,latency,...fields.map(k=>flag(k,row.controls[k]))]);
  }
  return lines.map(line=>line.join('\t')).join('\n')+'\n';
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const paths = process.argv.slice(2);
    if (!paths.length) throw Error('Supply an instrumentation log.');
    process.stdout.write(comparison(paths.map(file=>readFileSync(file,'utf8'))));
  } catch {
    console.error('No table written. Supply complete PictureMap logs and check that restoration succeeded.');
    process.exitCode = 1;
  }
}
