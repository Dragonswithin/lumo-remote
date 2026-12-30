// The simulated display presents a question synchronously on ASK. One authenticated
// KEYPRESS batch has one arrival time. A new selection needs a later batch to confirm.
// No generic pointer, held key or fixture flag can pick Allow for the controller.
export function playerQuestion(now) {
  let granted = false, revoked = false, prompt;
  const counts = {
    questions:0, grants:0, refusals:0, timeouts:0, revocations:0, notices:0,
    earlyOk:0, earlyOkMs:null, ignoredOk:0, acceptedMs:null, volumeKeys:0, muteKeys:0,
    offDismissals:0, homeDismissals:0, wifiKeys:0, bluetoothKeys:0,
  };
  function sync(open,revoke) {
    revoked = revoke;
    if (revoke && granted) {
      granted = false;
      counts.revocations++;
    }
    if (!open || revoke) prompt = undefined;
    if (prompt && now()-prompt.shown >= 30000) {
      counts.timeouts++;
      prompt = undefined;
    }
    return granted;
  }
  function ask(playing) {
    if (revoked || granted || prompt || counts.refusals >= 2) return;
    if (playing) {
      counts.notices++;
      return;
    }
    counts.questions++;
    prompt = {shown:now(),allow:false};
  }
  function keypress(keys,bluetooth) {
    const at = now();
    let moved = false;
    for (const {CODESET:set,CODE:code,ACTION} of keys) {
      if (!prompt || ACTION !== 'KEYPRESS') continue;
      counts[bluetooth ? 'bluetoothKeys' : 'wifiKeys']++;
      if (set === 5) {
        if (code === 4) counts.muteKeys++;
        if (code === 0 || code === 1) counts.volumeKeys++;
        continue; // The normal simulated audio path applies these independently.
      }
      if ((set === 11 && code === 0) || (set === 4 && code === 15)) {
        counts[set === 11 ? 'offDismissals' : 'homeDismissals']++;
        prompt = undefined;
        break;
      }
      const age = Math.floor(at-prompt.shown);
      if (age < 700) {
        if (set === 3 && code === 2) {
          counts.earlyOk++;
          counts.earlyOkMs = age;
        }
        continue;
      }
      if (set === 4 && code === 0) prompt = undefined;
      if (set !== 3) continue;
      if ([0,1,7,8].includes(code)) {
        const allow = code === 0 || code === 7;
        if (prompt.allow !== allow) moved = true;
        prompt.allow = allow;
      } else if (code === 2) {
        if (moved) {
          counts.ignoredOk++;
          continue;
        }
        if (prompt.allow) {
          granted = true;
          counts.grants++;
          counts.acceptedMs = age;
        } else counts.refusals++;
        prompt = undefined;
      }
    }
  }
  function status() {
    return {...counts, question:Boolean(prompt), selection:prompt ? (prompt.allow ? 'Allow' : 'Not Now') : null,
      questionMs:prompt ? Math.floor(now()-prompt.shown) : null};
  }
  return {sync,ask,keypress,status};
}
