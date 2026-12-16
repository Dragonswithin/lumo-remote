// Opt-in alternate menus for the loopback SmartCast servers. Every write is held in memory.
const root = (bar, url) => {
  const match = url.match(/^\/menu_native\/(dynamic|static)\/(audio_settings|tv_settings)(?:\/(.*))?$/);
  return match && ((match[2] === 'audio_settings') === bar) ? (match[3] ?? '') : null;
};
const folder = (NAME, enabled=true) => ({TYPE:'T_MENU_V1', NAME, ENABLED:enabled});
const choice = (NAME, VALUE, ELEMENTS=['Off','On']) => ({TYPE:'T_LIST_V1',NAME,VALUE,ELEMENTS});
const range = NAME => ({TYPE:'T_VALUE_ABS_V1',NAME,VALUE:0,MINIMUM:-5,MAXIMUM:5,INCREMENT:1});
const action = NAME => ({TYPE:'T_ACTION_V1',NAME,VALUE:'start'});
const tuner = 'picture/color_calibration/color_tuner';
const network = address => ({
  'network/manual_setup':{TYPE:'T_MANUAL_IP_CONFIG_V1',NAME:'Manual setup',VALUE:{
    IP_ADDRESS:address, SUBNET_MASK:'255.255.255.0', DEFAULT_GATEWAY:'10.0.2.1',
    DHCP_MODE:'On', PREF_DNS:'10.0.2.1', ALT_DNS:'0.0.0.0', WIFI_MAC:'local only',
  }},
  'network/test_connection':folder('Test connection'),
  'network/test_connection/test_connection':action('Run connection test'),
  'network/test_connection/retest':action('Retest'),
  'network/test_connection/test_connection_results':{TYPE:'T_TEST_CONNECTION_V1',NAME:'Results',VALUE:[]},
});

export function controlFixture() {
  const tv = {
    ...network('10.0.2.41'),
    cast:folder('Cast settings'),
    'cast/google_privacy_policy':{TYPE:'T_STRING_V1',NAME:'Google User Opt-In Privacy Policy',VALUE:'FALSE'},
    'audio/tv_speakers':choice('Speakers','Off'),
    'audio/surround_sound':choice('Surround sound','Off'),
    'audio/equalizer':folder('Equalizer',false),
    'audio/equalizer/100_hz':range('100 Hz'),
    'audio/balance':range('Balance'),
    'closed_captions':folder('Closed captions',false),
    'closed_captions/closed_captions_enabled':choice('Captions','Off'),
    'system/cast_name':{TYPE:'T_TEXT_ENTRY_V1',NAME:'Display name',VALUE:'Studio'},
    'system/reset_and_admin/advertising/tvad_id_reset':action('Reset advertising ID'),
    'devices/name_input':folder('Name input'),
    'devices/name_input/hdmi1':{TYPE:'T_DEVICE_V1',NAME:'HDMI-1',ENABLED:false,VALUE:{NAME:''}},
    'devices/hdmi1/name_input':{TYPE:'T_DEVICE_V1',NAME:'Name input',VALUE:{NAME:'',METADATA:'keep'}},
    'picture/picture_mode_edit':folder('Picture mode edit'),
    'picture/picture_mode_edit/lock_unlock_picture_mode':choice('Lock Picture Mode','Off'),
    'picture/color_calibration':folder('Color calibration'),
    'picture/color_calibration/reset_color_tuner':action('Reset color tuner'),
    [tuner]:folder('Color tuner'),
    [tuner+'/11_point_balance']:{TYPE:'T_MATRIX_V1',NAME:'White balance'},
    [tuner+'/11_point_balance/5_ire']:{TYPE:'T_ROW_V1',NAME:'5%'},
    [tuner+'/11_point_balance/5_ire/red']:range('Red'),
    [tuner+'/11_point_balance/5_ire/green']:{...range('Green'),ENABLED:false},
    [tuner+'/color_tuner_table']:{TYPE:'T_MATRIX_V1',NAME:'Color tuner'},
    [tuner+'/color_tuner_table/red']:{TYPE:'T_ROW_V1',NAME:'Red'},
    [tuner+'/color_tuner_table/red/hue']:range('Hue'),
  };
  const soundbar = {
    ...network('10.0.2.42'),
    'audio/volume':{...range('Volume'),VALUE:3,READONLY:true},
    'audio/trusurround':choice('Surround mode','Movie',['Movie','Music','Night']),
    'audio/truvolume':choice('Leveling','on',['ON','OFF']),
    cast:folder('Cast settings'),
    'cast/device_name':{TYPE:'T_STRING_V1',NAME:'Device name',VALUE:'Studio bar'},
    'cast/receiver_name':{TYPE:'T_STRING_V1',NAME:'Receiver name',VALUE:'Listening room'},
    'cast/google_privacy_policy':{TYPE:'T_STRING_V1',NAME:'Google User Opt-In Privacy Policy',VALUE:'On'},
  };
  const writes = [];
  for (const inventory of [tv,soundbar]) {
    for (const [i,[path, row]] of Object.entries(inventory).entries()) {
      row.HASHVAL = 200+i;
      row.CNAME = path.split('/').at(-1);
    }
  }
  const children = (inventory,path) => Object.entries(inventory)
    .filter(([key]) => key.split('/').slice(0,-1).join('/')===path).map(([,item]) => item);
  return {
    active:false, writes, tv, soundbar,
    extend(bar,url,items) {
      const path = root(bar,url);
      if (!this.active || path === null) return items;
      const extra = children(bar ? soundbar : tv,path);
      return [...items.filter(row=>!extra.some(it=>it.CNAME===row.CNAME)),...extra];
    },
    request(bar,url,method,body) {
      if (!this.active) return;
      const path = root(bar,url);
      if (!path) return;
      const inventory = bar ? soundbar : tv;
      const item = inventory[path];
      if (!item) return;
      if (['T_MENU_V1','T_MATRIX_V1','T_ROW_V1'].includes(item.TYPE)) {
        if (method !== 'GET') throw Error('disabled');
        return {ITEMS:children(inventory,path)};
      }
      if (method === 'PUT') {
        const action = item.TYPE==='T_ACTION_V1';
        const wanted = body.VALUE;
        if (item.ENABLED===false || item.READONLY || body.HASHVAL!==item.HASHVAL ||
            body.REQUEST!==(action ? 'ACTION' : 'MODIFY') || !url.startsWith('/menu_native/dynamic/'))
          throw Error('disabled');
        if (path==='cast/google_privacy_policy' && (bar || item.VALUE!=='FALSE' || wanted!=='TRUE'))
          throw Error('invalid privacy choice');
        if (item.ELEMENTS && !item.ELEMENTS.includes(wanted)) throw Error('invalid choice');
        if (item.MINIMUM!==undefined && (!Number.isInteger(wanted)||wanted<item.MINIMUM||wanted>item.MAXIMUM))
          throw Error('invalid level');
        if (item.TYPE==='T_DEVICE_V1' && wanted.METADATA!=='keep') throw Error('metadata lost');
        if (item.TYPE==='T_MANUAL_IP_CONFIG_V1' &&
            (Object.keys(wanted).length!==6 || 'WIFI_MAC' in wanted || !['On','Off'].includes(wanted.DHCP_MODE)))
          throw Error('wrong IP fields');
        if (action && wanted!=='start') throw Error('wrong action');
        if (action && path.startsWith('network/'))
          inventory['network/test_connection/test_connection_results'].VALUE = [{DHCP:'Connected'}];
        if (!action) item.VALUE = wanted;
        writes.push([bar?'soundbar':'tv',path]);
      }
      return {ITEMS:[item]};
    },
  };
}
