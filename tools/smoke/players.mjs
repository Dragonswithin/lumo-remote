// Two loopback Jellyfin profiles with separate keys and browsers behind a shared HTTPS proxy. Only the
// TV player accepts transport commands. Seeking changes its position without changing pause state.
import https from 'node:https';
import { randomBytes } from 'node:crypto';

export async function startPlayers(servers, tls) {
  const sessionRequests = [];
  const jellyfinKey = randomBytes(16).toString('hex');
  const secondKey = randomBytes(16).toString('hex');
  const secondSessionRequests = [];
  let playing = false, paused = false, canSeek = true, apiOnline = true, staleStop = false;
  const startTicks = 500000000, durationTicks = 9000000000;
  let positionTicks = startTicks;
  const browser = (Id, agent) => ({
    Id, Client:'Jellyfin Web', RemoteEndPoint:'192.0.2.10:5555',
    DeviceId:Buffer.from('Mozilla/5.0 ' + agent + '|1000000000000').toString('base64'),
  });
  const other = {...browser('computer','Desktop'), NowPlayingItem:{Name:'Unrelated movie'}};
  const tv = browser('fixture','CrKey/1 VIZIO SmartCast(Conjure/1 FW/1 Model/Test Display)');
  const jellyfin = https.createServer(tls, (req,res) => {
    if (!apiOnline) {
      res.writeHead(503);
      res.end();
      return;
    }
    const second = req.url.startsWith('/second/');
    const base = second ? '/second' : '';
    const listing = req.method === 'GET' && req.url.startsWith(base+'/Sessions?');
    const control = second && playing && req.method === 'POST';
    const toggle = control && req.url === base+'/Sessions/fixture/Playing/PlayPause';
    const stop = control && req.url === base+'/Sessions/fixture/Playing/Stop';
    const seek = control && canSeek &&
      req.url.match(/^\/second\/Sessions\/fixture\/Playing\/Seek\?seekPositionTicks=(\d+)$/);
    const key = second ? secondKey : jellyfinKey;
    const valid = (listing || toggle || stop || (!!seek && Number(seek[1]) <= durationTicks)) &&
      req.headers.authorization === 'MediaBrowser Client="lumo-remote", Token="' + key + '"';
    (second ? secondSessionRequests : sessionRequests).push(valid);
    if (valid && toggle) paused = !paused;
    if (valid && seek) positionTicks = Number(seek[1]);
    if (valid && stop) {
      playing = paused = false;
      staleStop = true;
    }
    res.writeHead(valid ? 200 : 401, {'Content-Type':'application/json'});
    const item = {Id:'movie', Name:'Second server movie', RunTimeTicks:durationTicks};
    // Return one stale report after Stop, like a browser that is still closing the player.
    const session = {...tv, NowPlayingItem:playing || staleStop ? item : null,
      PlayState:{PositionTicks:positionTicks, IsPaused:paused, CanSeek:canSeek}};
    if (second && listing && valid) staleStop = false;
    res.end(valid ? JSON.stringify(second && listing ? [other,session] : []) : '{}');
  });
  await new Promise((resolve,reject) => jellyfin.once('error',reject).listen(0,'127.0.0.1',resolve));
  servers.push(jellyfin);
  return {
    sessionRequests, jellyfinPort:jellyfin.address().port, jellyfinKey, secondKey, secondSessionRequests,
    setApiOnline(online) { apiOnline = online; },
    setPlaying(loaded) { playing = loaded; paused = staleStop = false; positionTicks = startTicks; },
    playerPosition() { return positionTicks / 10000000; },
    setCanSeek(enabled) { canSeek = enabled; },
    isPaused() { return paused; },
    isPlaying() { return playing; },
  };
}
