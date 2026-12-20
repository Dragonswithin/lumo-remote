// In-memory antenna fixture. Each SmartCast press affects the on-screen entry or tuned channel.
// Tuning is explicit with OK so tests and desktop users can enter a full subchannel at their own pace.
const channels = ['2-1', '5-1', '7-1', '7-2', '9-1', '12-1', '23-1'];

export function createTuner() {
  let current = '5-1', previous = '', entry = '';
  function tune(channel) {
    if (channel !== current) [previous, current] = [current, channel];
    entry = '';
  }
  return {
    get display() { return entry || current; },
    cancel() { entry = ''; },
    key(set, code) {
      if (set === 8) {
        entry = '';
        if (code === 2 && previous) tune(previous);
        if (code === 0 || code === 1) {
          const index = channels.indexOf(current);
          const next = index < 0 ? (code ? 0 : -1) : index + (code ? 1 : -1);
          tune(channels.at(next % channels.length));
        }
      } else if (set === 0) {
        if (code === 8) entry = entry.slice(0, -1);
        if (code === 45 && /^\d+$/.test(entry)) entry += '-';
        if (code >= 48 && code <= 57 && entry.split('-').at(-1).length < 3)
          entry += String.fromCharCode(code);
      } else if (set === 3 && code === 2 && entry) {
        if (/^\d+(-\d+)?$/.test(entry)) tune(entry.includes('-') ? entry : entry+'-1');
        else entry = '';
      } else if (set === 4 && (code === 0 || code === 3)) entry = '';
    },
  };
}
