// Model the TV's own Network and terms screens. Only simulated remote keys can confirm a choice.
// Pairing and factory reset leave the new TV usable for HDMI without accepting terms.
export function tvTerms() {
  let accepted = true, view = '';
  const review = 'Network  ·  Review terms';
  return {
    get accepted() { return accepted; },
    reset() { accepted = false; view = ''; },
    close() { view = ''; },
    get screen() {
      if (accepted) return '';
      if (view === 'menu') return 'Menu  ·  Network';
      if (view === 'network') return review;
      if (view) return 'SmartCast terms  ·  '+view;
      return 'SmartCast terms  ·  Press Menu';
    },
    key(set, code) {
      if (accepted) return;
      if (set === 4 && code === 8) view = 'menu';
      else if (set === 4 && code === 0) {
        view = view === 'menu' ? '' : view === 'network' ? 'menu' : view ? 'network' : '';
      } else if (set === 3 && code === 2) {
        if (view === 'menu') view = 'network';
        else if (view === 'network') view = 'Skip';
        else if (view) { accepted = view === 'Accept'; view = ''; }
      } else if (set === 3 && ['Accept','Skip'].includes(view)) {
        if ([1,8].includes(code)) view = 'Accept';
        if ([0,7].includes(code)) view = 'Skip';
      }
    }
  };
}
