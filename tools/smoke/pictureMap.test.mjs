// Validate the offline comparison tool with synthetic picture readings. No device access or saved logs.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {comparison} from '../picture-map.mjs';

function reading(stage, source = 'hdmi1') {
  const fields = [
    'auto_brightness_control','backlight','brightness','contrast','color','tint','sharpness','game_low_latency',
    'color_space','color_temperature','gamma','active_led_zones','black_detail','clear_action','film_mode',
    'reduce_judder','reduce_motion_blur','reduce_signal_noise','reduce_block_noise','hdmi_color'
  ];
  const controls = Object.fromEntries(fields.map(name=>[name,{state:'enabled',value:'0'}]));
  for (const key of ['game_low_latency','hdmi_color','color_space']) {
    const value = key === 'color_space' ? 'Auto' : key === 'game_low_latency' && stage === 'alternate' ? 'Off' : 'On';
    controls[key] = {value,state:'enabled',direct:'enabled',directValue:value};
  }
  if (stage !== 'alternate') controls.reduce_judder = {state:'disabled',hidden:true,value:'0'};
  const mode = ['start','end'].includes(stage) ? 'Saved' : 'Standard'+(stage === 'baseline' ? '' : '*');
  const signal = {resolution:'1080p',vertical_frequency:'120',source_type:'HDMI',hdr:'No'};
  return {mode,source,stage,controls,signal:source === 'cast' ? {source_type:'CAST'} : signal};
}

function log(list) {
  const lines = list.map(row=>'MAP row '+JSON.stringify(row));
  if (list[0].stage === 'start') lines.push('MAP verified original input, preset and values');
  return [...lines,'MAP finish '+list.length+' rows ok','INSTRUMENTATION_CODE: -1'].join('\r\n');
}

const full = () => [reading('start'),reading('baseline','cast'),reading('alternate','cast'),
  reading('restored','cast'),reading('end')];

test('picture map keeps both latency states, the HDMI return and an independent read', () => {
  const lines = comparison([log(full()),log([reading('read')])]).trimEnd().split('\n').map(x=>x.split('\t'));
  assert.equal(lines.length,5);
  assert(lines.every(r=>r.length === 25));
  assert.deepEqual(lines[1].slice(0,5),['SmartCast','Internal','Standard','baseline','On']);
  assert.deepEqual(lines[2].slice(0,5),['SmartCast','Internal','Standard','alternate','Off']);
  assert.deepEqual(lines[3].slice(0,5),['HDMI1','1080p / 120 Hz / SDR','Custom','end','On']);
  assert.equal(lines[4][3],'read');
  const at = lines[0].indexOf('Reduce Judder');
  assert.equal(lines[1][at],'disabled + hidden');
  assert.equal(lines[2][at],'enabled');
});

test('picture map rejects partial, failed, mismatched and unrestored runs', () => {
  const complete = log(full());
  for (const removed of ['verified original input, preset and values','finish 5 rows ok']) {
    assert.throws(()=>comparison([complete.replace(removed,'')]));
  }
  assert.throws(()=>comparison([complete.replace('5 rows ok','5 rows incomplete')]));
  assert.throws(()=>comparison([complete,complete.slice(0,200)]));
  for (const change of [
    rows=>rows.splice(3,1),
    rows=>rows[2].source = 'hdmi2',
    rows=>rows[2].mode = 'Movie',
    rows=>rows[3].controls.contrast.value = '4',
    rows=>rows[3].controls.color_space.directValue = 'RGB',
    rows=>delete rows[3].controls.hdmi_color.directValue,
    rows=>rows[3].controls.tint.state = 'unreported',
    rows=>rows[0].controls.tint.value = rows[4].controls.tint.value = 'other',
    rows=>rows[4].signal.vertical_frequency = '60',
    rows=>rows[4].controls.hdmi_color.value = 'Off',
    rows=>rows[2].controls.game_low_latency.value = 'On',
    rows=>delete rows[1].controls.sharpness
  ]) {
    const rows = full();
    change(rows);
    assert.throws(()=>comparison([log(rows)]));
  }
});

test('picture map excludes mixed signals even when each individual measurement pair matches', () => {
  const rows = ['start','baseline','alternate','restored','end'].map(stage=>reading(stage));
  assert.equal(comparison([log(rows)]).trimEnd().split('\n').length,3);
  for (const row of rows.slice(1,-1)) row.signal.vertical_frequency = '60';
  assert.throws(()=>comparison([log(rows)]));
});

test('picture map distinguishes disagreement from a failed direct read and drops unknown text', () => {
  const row = reading('read');
  row.mode = '=private';
  row.signal.resolution = 'private';
  row.signal.vertical_frequency = 'private';
  row.controls.color_space.direct = 'disabled';
  row.controls.hdmi_color.direct = 'unknown';
  row.controls.brightness.value = 'private';
  const text = comparison(['private\n'+log([row])]);
  assert(!text.includes('private'));
  assert(text.includes('Custom'));
  assert(text.includes('conflict'));
  assert(text.includes('unconfirmed'));
});
