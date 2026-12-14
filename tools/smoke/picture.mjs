// In-memory TV picture settings. Optional signal and latency controls exercise the paired picture test.
// Static menus supply choices. Dynamic menus supply live values and disabled flags. Reject stale writes.
export const picturePresets = ['Standard', 'Movie', 'Game'];

export function createPicture() {
  return {brightness:50, mode:'Standard', lockedUhd:null, colorSpace:null, colorDisabled:false,
    resolution:null, latency:null};
}

export function signalInfo(picture, source) {
  const hdmi = source.startsWith('HDMI-');
  const sourceType = hdmi ? 'HDMI' : source === 'SmartCast' ? 'CAST' : 'TUNER';
  const values = hdmi ? {resolution:picture.resolution, vertical_frequency:'120', hdr:'No'} : {};
  return Object.entries({source_type:sourceType, ...values}).map(([CNAME, VALUE]) => ({CNAME, VALUE}));
}

export function pictureItems(picture, path, method, body) {
  const brightness = {CNAME:'brightness', NAME:'Brightness', TYPE:'T_VALUE_V1', VALUE:picture.brightness,
    MINIMUM:0, MAXIMUM:100, INCREMENT:1, HASHVAL:43};
  const mode = {CNAME:'picture_mode', NAME:'Picture mode', TYPE:'T_LIST_V1', VALUE:picture.mode,
    ELEMENTS:picturePresets, HASHVAL:44};
  const advanced = [
    ['color_space', 'Color Space', 'colorSpace', 45, ['Auto','YCbCr','RGB'], picture.colorDisabled],
    ['game_low_latency', 'Game Low Latency', 'latency', 46, ['Off','On'], false]
  ].filter(([, , key]) => picture[key] !== null);
  const leaf = path.split('/').at(-1);
  const dynamic = path.startsWith('/menu_native/dynamic/');
  const writing = method === 'PUT';
  if (writing && !dynamic) throw Error('INVALID_PARAMETER');
  if (leaf === 'picture' && !writing) {
    const more = {CNAME:'more_picture', NAME:'More Picture', TYPE:'T_MENU_V1'};
    return advanced.length ? [mode, brightness, more] : [mode, brightness];
  }
  if (leaf === 'picture_mode') {
    if (writing) {
      if (body.HASHVAL !== mode.HASHVAL || !picturePresets.includes(body.VALUE)) throw Error('INVALID_PARAMETER');
      picture.mode = body.VALUE;
    }
    return [{...mode, VALUE:picture.mode}];
  }
  if (leaf === 'brightness') {
    if (writing) {
      if (body.HASHVAL !== brightness.HASHVAL || !Number.isInteger(body.VALUE) ||
          body.VALUE < brightness.MINIMUM || body.VALUE > brightness.MAXIMUM) throw Error('INVALID_PARAMETER');
      picture.brightness = body.VALUE;
    }
    return [{...brightness, VALUE:picture.brightness}];
  }
  const items = [];
  if (path.includes('/more_picture')) {
    for (const [CNAME, NAME, key, HASHVAL, ELEMENTS, disabled] of advanced) {
      if (leaf !== CNAME && leaf !== 'more_picture') continue;
      const item = {CNAME, NAME, TYPE:'T_LIST_V1'};
      if (writing) {
        if (disabled || leaf !== CNAME || body.HASHVAL !== HASHVAL || !ELEMENTS.includes(body.VALUE)) {
          throw Error('INVALID_PARAMETER');
        }
        picture[key] = body.VALUE;
      }
      items.push(dynamic ? {...item, VALUE:picture[key], HASHVAL, ...(disabled ? {ENABLED:'FALSE'} : {})}
        : {...item, ELEMENTS});
    }
    if (picture.latency !== null && ['more_picture','reduce_judder'].includes(leaf)) {
      const hidden = dynamic && picture.latency === 'On';
      items.push({CNAME:'reduce_judder', NAME:'Reduce Judder', TYPE:'T_VALUE_V1', MINIMUM:0, MAXIMUM:10,
        INCREMENT:1, VALUE:0, HASHVAL:48, ...(hidden ? {ENABLED:'FALSE', HIDDEN:'TRUE'} : {})});
    }
  }
  if (writing && !advanced.some(([key]) => key === leaf)) throw Error('INVALID_PARAMETER');
  return items;
}
