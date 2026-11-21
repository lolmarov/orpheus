// Lossless sources for Myspoti — one resolver per service, and the whole ladder in one answer.
//
// What it does, in the order the user's choice deserves:
//   Qobuz   FLAC 24/16, a direct CDN link (measured 17 MB/s, no proxy, no key of our own)
//   Deezer  FLAC 16, the provider's CDN link, decrypted by the app (transform, feature-gated)
//   Tidal   AAC 320, a real 320 from their masters (8 MB for a 3-minute song)
//   YouTube Music  AAC ~130, official "ATV" masters — the catalogue nothing else has
//
// Every service is asked, and every file it has goes into one list, best first. The host then
// takes the first file that passes its own checks (header, length), so a song does not fail
// because the first service lied: the next quality down is tried at once. That is the ladder the
// user asked for: FLAC, then 320, then whatever plays — and a FLAC also answers a 320 request,
// because a better file is never a worse answer.
//
// Two rounds of requests, four at a time: find the ids, then get the links. A 30 s hook is not
// enough for one-at-a-time crawling (each provider timed out after the next one started).

var BUDGET_MS = 26000;
var startedAt = 0;
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/131.0.0.0 Safari/537.36';

var QOBUZ = 'https://qobuz.anandserver.cfd';
var TIDAL = 'https://tidal.anandserver.cfd';
var DEEZER = 'https://deezer.anandserver.cfd';
var DEEZER_API = 'https://api.deezer.com';
var MUSIC = 'https://music.youtube.com';
var KEY = 'ak_8e3f1a7c2b5d9e4f0a6c3b8d1e5f2a9c7b4d0e6f';

// Monochrome: a public catalogue that also serves the file itself (measured: 12 MB FLAC 24/44 and
// 33 MB FLAC 16/44 for two songs, both whole, `fLaC` at byte 0). It asks for a browser User-Agent
// and its own page as the referer; the stream is rate-limited hard (a second file within ~2 minutes
// answers 429), so it is asked last and only once per song.
var MONO = 'https://tracks.monochrome.st';
var MONO_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/131.0.0.0 Safari/537.36';
var monoBlockedUntil = 0;

var DEEZER_SECRET = 'g4el58wc0zvf9na1';
var DEEZER_IV = '0001020304050607';

/** Services already known to be down this call: not asked twice, so one dead route costs one try. */
var down = {};

function now() { return new Date().getTime(); }
function timeLeft() { return BUDGET_MS - (now() - startedAt); }
// The host's feature list arrives as its own kind of array; copied into a plain one, so `indexOf`
// answers the same way in every Rhino build.
var FEATURES = [];
try {
  if (myspoti.features) for (var fi0 = 0; fi0 < myspoti.features.length; fi0++) FEATURES.push(String(myspoti.features[fi0]));
} catch (e) { FEATURES = []; }

function has(name) { return FEATURES.indexOf(name) >= 0; }

function log(line) {
  try { myspoti.log(line); } catch (e) { /* older hosts */ }
}

// ── HTTP ─────────────────────────────────────────────────────────────────────────────────

/** One request; never throws. `what` names it in the journal. */
function ask(what, spec) {
  if (down[what]) return null;
  if (timeLeft() < 4000) return null;
  try {
    var r = spec.method === 'POST'
      ? myspoti.http.post(spec.url, spec.body, { headers: spec.headers, timeout: spec.timeout || 9000 })
      : myspoti.http.get(spec.url, { headers: spec.headers, timeout: spec.timeout || 9000 });
    if (!r) { down[what] = true; return null; }
    if (!r.ok) {
      // 404 is an answer ("no such song"), a timeout is not. Only the silent kind marks a service
      // down; a 5xx from a provider proxy means its own route is sick, which the journal keeps.
      if (!r.status) down[what] = true;
      log(what + ': http ' + (r.status || 'no answer'));
      return null;
    }
    return r;
  } catch (e) {
    down[what] = true;
    return null;
  }
}

/**
 * Up to four requests at once when the host understands `http.all` (2.4.1+), one by one otherwise.
 * Answers come back in the same order, null where a request failed.
 */
function askAll(specs) {
  var out = [];
  var i;
  if (has('http.all')) {
    for (var at = 0; at < specs.length; at += 4) {
      var chunk = specs.slice(at, at + 4);
      // Only the requests that exist go out: a null in the batch would be handed to the host as
      // an invalid request, and one invalid entry fails the whole call (the old code did exactly
      // that whenever a song had no ISRC, and every lane came back empty).
      var batch = [];
      var slot = [];
      for (i = 0; i < chunk.length; i++) {
        var s = chunk[i];
        if (!s || down[s.what] || timeLeft() < 4000) { slot.push(-1); continue; }
        slot.push(batch.length);
        batch.push({
          url: s.url, method: s.method || 'GET', headers: s.headers || {},
          body: s.body, timeout: s.timeout || 9000
        });
      }
      var answers = null;
      if (batch.length) {
        try { answers = myspoti.http.all(batch); } catch (e) { answers = null; }
      }
      for (i = 0; i < chunk.length; i++) {
        if (slot[i] < 0) { out.push(null); continue; }
        var a = answers ? answers[slot[i]] : null;
        if (a && a.ok) out.push(a);
        else {
          if (chunk[i] && a && !a.status) down[chunk[i].what] = true;
          out.push(null);
        }
      }
    }
    return out;
  }
  for (i = 0; i < specs.length; i++) out.push(specs[i] ? ask(specs[i].what, specs[i]) : null);
  return out;
}

function jsonOf(r) {
  if (r && r.status === 429) monoBlockedUntil = now() + 120000;
  if (!r) return null;
  try { return r.json(); } catch (e) { return null; }
}

// ── Matching ─────────────────────────────────────────────────────────────────────────────

function norm(s) {
  return String(s == null ? '' : s)
    .toLowerCase()
    .replace(/[\u2018\u2019\u02bc]/g, "'")
    .replace(/&/g, ' and ')
    .replace(/[.,!?;:()\[\]{}"'`~@#$%^*+=|\\/<>_\-]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

/** "A, B feat. C" is three artists, and any of them matching is enough. */
function artistList(s) {
  var parts = String(s == null ? '' : s)
    .split(/\s*(?:,|;|\/|&|\bfeat\.?|\bft\.?|\bfeaturing\b|\bwith\b|\bx\b|\bvs\.?\b)\s*/i);
  var out = [];
  for (var i = 0; i < parts.length; i++) {
    var n = norm(parts[i]);
    if (n && n !== 'and' && out.indexOf(n) < 0) out.push(n);
  }
  return out;
}

function sameArtist(mine, theirs) {
  if (!mine.length || !theirs.length) return true;
  for (var i = 0; i < mine.length; i++) {
    for (var j = 0; j < theirs.length; j++) {
      if (mine[i] === theirs[j]) return true;
      if (mine[i].length > 3 && theirs[j].indexOf(mine[i]) >= 0) return true;
      if (theirs[j].length > 3 && mine[i].indexOf(theirs[j]) >= 0) return true;
    }
  }
  return false;
}

function closeEnough(ms, wanted) {
  if (!wanted || !ms) return true;
  // Measured: Spotify's 290 s against YouTube's 284 s for the same master — the trims differ, the
  // recording does not. A live or extended take is 30 s off, which this still rejects.
  return (ms >= wanted - 6000 && ms <= wanted + 12000);
}

/** The plain title of a song, without brackets and version tails. */
function coreTitle(title) {
  return String(title == null ? '' : title)
    .replace(/\s*[\(\[]([^\)\]]*)[\)\]]\s*/g, function (all, inner) {
      // "(Live)" and "(Remix)" belong to the version, "(feat. X)" does not — the artist is checked
      // separately, and dropping a featured credit loses the song.
      return /feat|ft\.|with /i.test(inner) ? ' ' + inner + ' ' : ' ';
    })
    .replace(/\s*-\s*(remaster(ed)?|single version|album version|radio edit|live|mono|stereo|explicit|deluxe).*$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
}

var NOT_THE_SONG = [
  'instrumental', 'karaoke', 'less vocal', 'off vocal', 'backing track', 'acapella',
  'cover', 'tribute', 'slowed', 'reverb', 'nightcore', 'sped up', '8d audio',
  'remix', 'live', 'acoustic', 'demo', 'full ver', 'short ver', 'tv size', 'piano ver'
];

/** Same song, not a karaoke/remix take of it: the title says so or it does not pass. */
function titleOk(found, wanted) {
  var f = ' ' + norm(found) + ' ';
  var w = ' ' + norm(wanted) + ' ';
  if (!w.trim() || !f.trim()) return true;
  if (f === w) return true;
  if (f.indexOf(w) >= 0 || w.indexOf(f) >= 0) return true;
  var fw = f.split(' '), ww = w.split(' ');
  var hit = 0;
  for (var i = 0; i < ww.length; i++) if (ww[i] && f.indexOf(' ' + ww[i] + ' ') >= 0) hit++;
  if (hit / (ww.length || 1) < 0.7) return false;
  for (var k = 0; k < NOT_THE_SONG.length; k++) {
    var mark = NOT_THE_SONG[k];
    if (f.indexOf(mark) >= 0 && w.indexOf(mark) < 0) return false;
  }
  return true;
}

function msFrom(one) {
  if (!one) return 0;
  if (one.duration_ms) return Number(one.duration_ms);
  if (one.durationMs) return Number(one.durationMs);
  if (one.duration) return Number(one.duration) * 1000;
  if (one.lengthSeconds) return Number(one.lengthSeconds) * 1000;
  return 0;
}

// ── MD5 (Deezer's key is md5(track id), and Rhino has no digest) ─────────────────────────

var MD5_S = [7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
  5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
  4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
  6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21];
var MD5_K = [];
for (var mi = 0; mi < 64; mi++) MD5_K[mi] = Math.floor(Math.abs(Math.sin(mi + 1)) * 4294967296);

function md5hex(text) {
  var s = '';
  for (var c = 0; c < text.length; c++) s += String.fromCharCode(text.charCodeAt(c) & 0xff);
  var ml = s.length * 8;
  s += String.fromCharCode(0x80);
  while (s.length % 64 !== 56) s += '\u0000';
  for (var b = 0; b < 8; b++) s += String.fromCharCode((ml >>> (8 * b)) & 0xff);
  var h0 = 1732584193, h1 = -271733879, h2 = -1732584194, h3 = 271733878;
  for (var off = 0; off < s.length; off += 64) {
    var m = [];
    for (var i = 0; i < 16; i++) {
      var o = off + i * 4;
      m[i] = ((s.charCodeAt(o) & 0xff)) | ((s.charCodeAt(o + 1) & 0xff) << 8) |
        ((s.charCodeAt(o + 2) & 0xff) << 16) | ((s.charCodeAt(o + 3) & 0xff) << 24);
    }
    var a = h0, bb = h1, cc = h2, dd = h3;
    for (var k = 0; k < 64; k++) {
      var f, g;
      if (k < 16) { f = (bb & cc) | (~bb & dd); g = k; }
      else if (k < 32) { f = (dd & bb) | (~dd & cc); g = (5 * k + 1) % 16; }
      else if (k < 48) { f = bb ^ cc ^ dd; g = (3 * k + 5) % 16; }
      else { f = cc ^ (bb | ~dd); g = (7 * k) % 16; }
      f = (f + a + MD5_K[k] + m[g]) | 0;
      a = dd; dd = cc; cc = bb;
      bb = (bb + ((f << MD5_S[k]) | (f >>> (32 - MD5_S[k])))) | 0;
    }
    h0 = (h0 + a) | 0; h1 = (h1 + bb) | 0; h2 = (h2 + cc) | 0; h3 = (h3 + dd) | 0;
  }
  return hex32(h0) + hex32(h1) + hex32(h2) + hex32(h3);
}

function hex32(n) {
  var s = '';
  for (var i = 0; i < 4; i++) {
    var byte = (n >>> (i * 8)) & 0xff;
    s += (byte < 16 ? '0' : '') + byte.toString(16);
  }
  return s;
}

/** Deezer's Blowfish key for a track: md5(id) half-XORed with the public secret. */
function deezerKey(id) {
  var h = md5hex(String(id));
  var key = '';
  for (var i = 0; i < 16; i++) {
    var a = parseInt(h.substr(i * 2, 2), 16);
    var b = parseInt(h.substr(16 + i * 2, 2), 16);
    var k = (a ^ b ^ DEEZER_SECRET.charCodeAt(i)) & 0xff;
    key += (k < 16 ? '0' : '') + k.toString(16);
  }
  return key;
}

// ── Links remembered between calls ───────────────────────────────────────────────────────
// A provider link lives for hours; the provider's own route to it fails every other request, so
// a second attempt on the same song must not pay for the search again.

function kept(key) {
  try {
    var all = myspoti.storage.get('links') || {};
    var one = all[key];
    if (one && one.at && now() - one.at < 5 * 3600 * 1000) return one;
  } catch (e) { /* no storage: nothing kept */ }
  return null;
}

function keep(key, value) {
  try {
    var all = myspoti.storage.get('links') || {};
    value.at = now();
    all[key] = value;
    var keys = [];
    for (var k in all) keys.push(k);
    if (keys.length > 80) {
      keys.sort(function (x, y) { return (all[x].at || 0) - (all[y].at || 0); });
      for (var i = 0; i < keys.length - 80; i++) delete all[keys[i]];
    }
    myspoti.storage.set('links', all);
  } catch (e) { /* a full store must not stop a download */ }
}

// ── Qobuz: FLAC, direct from their CDN ───────────────────────────────────────────────────

function qobuzFindFrom(one, isrc, track) {
  if (!one || !(one.track_id || one.id)) return null;
  if (!isrc) {
    if (!titleOk(one.title, track.title)) return null;
    if (!sameArtist(artistList(track.artist || ''), artistList(one.artist || ''))) return null;
    if (!closeEnough(msFrom(one), track.durationMs)) return null;
  }
  return { id: String(one.track_id || one.id), isrcMatched: !!isrc, bitDepth: one.bitDepth || 16 };
}

// ── Deezer: FLAC, the provider's link, decrypted by the app ─────────────────────────────

function deezerPick(body, isrc, track) {
  if (!body) return null;
  var rows = body.data || (body.id ? [body] : []);
  var best = null, bestGap = 1e9;
  for (var i = 0; i < rows.length; i++) {
    var row = rows[i];
    if (!row || !row.id) continue;
    if (!isrc) {
      if (!titleOk(row.title, track.title)) continue;
      if (!sameArtist(artistList(track.artist || ''),
        artistList((row.artist && row.artist.name) || row.artist || ''))) continue;
    }
    var ms = msFrom(row);
    if (!closeEnough(ms, track.durationMs)) continue;
    var gap = Math.abs(ms - (track.durationMs || 0));
    if (gap < bestGap) { bestGap = gap; best = row; }
  }
  if (!best) return null;
  return { id: String(best.id), isrc: String(best.isrc || isrc || ''), isrcMatched: !!isrc };
}

// ── Monochrome: the file itself, FLAC 16 or 24 ───────────────────────────────────────────

function monoTrack(row, track, isrc) {
  if (!row || !row.id) return null;
  var theirs = Array.isArray(row.artistNames) ? row.artistNames : [];
  var rowIsrc = String(row.isrc || '').toUpperCase();
  if (isrc) {
    // A search by name cannot prove the recording: the row's own ISRC has to be the one asked for.
    if (rowIsrc !== String(isrc).toUpperCase()) return null;
  } else {
    if (!titleOk(row.title, track.title)) return null;
    if (!sameArtist(artistList(track.artist || ''), artistList(theirs.join(', ')))) return null;
  }
  if (!closeEnough(Number(row.duration || 0), track.durationMs)) return null;
  if (row.playable === false) return null;
  return { id: String(row.id), isrc: rowIsrc || String(isrc || ''), isrcMatched: !!isrc };
}

// ── The answer ──────────────────────────────────────────────────────────────────────────

/**
 * YouTube wants a visitor id before it hands out a player answer; without one the player replies
 * LOGIN_REQUIRED (measured). It is asked once and kept for the session.
 */
var ytVisitor = null;
function ytVisitorId() {
  if (ytVisitor) return ytVisitor;
  var r = ask('youtube.visitor', {
    what: 'youtube.visitor', method: 'POST',
    url: MUSIC + '/youtubei/v1/visitor_id?prettyPrint=false',
    headers: ytHeaders(), body: { context: { client: {
      clientName: 'VISIONOS', clientVersion: '1.02', deviceMake: 'Apple',
      deviceModel: 'RealityDevice17,1', osName: 'visionOS', osVersion: '26.5.23O471',
      platform: 'MOBILE', hl: 'en', gl: 'US', utcOffsetMinutes: 0 } } }, timeout: 9000
  });
  var j = jsonOf(r);
  if (j && j.responseContext && j.responseContext.visitorData) ytVisitor = j.responseContext.visitorData;
  return ytVisitor;
}

/**
 * How well a file answers the requested quality: the exact answer first, then BETTER than asked,
 * then worse. So a 320 request takes a 320 when there is one, a FLAC when there is no 320 (better
 * is never a wrong answer), and only then a 128 from YouTube. Highest score is tried first.
 */
function score(file, want) {
  var lossless = file.format === 'flac';
  var depth = file.bitDepth || 16;
  var aac320 = !lossless && String(file.provider || '').indexOf('320') >= 0;
  var base;
  if (want === 'hi-res') {
    base = lossless ? (depth >= 24 ? 100 : 88) : (aac320 ? 60 : 45);
  } else if (want === 'cd') {
    base = lossless ? (depth >= 24 ? 96 : 100) : (aac320 ? 60 : 45);
  } else {
    // aac320 or small: the 320 asked for, then anything lossless, then the low-bitrate masters.
    base = aac320 ? 100 : (lossless ? 90 : 70);
  }
  // A whole FLAC file beats a stream proxy that may be dead, and beats AAC in every case.
  if (lossless && String(file.provider || '') === 'Monochrome') base = Math.max(base, 92);
  if (file.isrcMatched) base += 2;
  return base;
}

function ytIdsFrom(text) {
  var re = /"videoId":"([A-Za-z0-9_-]{11})"[\s\S]{0,3000}?"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"/g;
  var ids = [], m;
  while ((m = re.exec(text)) !== null && ids.length < 8) if (ids.indexOf(m[1]) < 0) ids.push(m[1]);
  return ids;
}

/** The player's client block: VISIONOS (no attestation asked of it), plus the visitor id. */
function ytClient() {
  var c = {
    clientName: 'VISIONOS', clientVersion: '1.02', deviceMake: 'Apple',
    deviceModel: 'RealityDevice17,1', osName: 'visionOS', osVersion: '26.5.23O471',
    platform: 'MOBILE', hl: 'en', gl: 'US', utcOffsetMinutes: 0
  };
  var v = ytVisitorId();
  if (v) c.visitorData = v;
  return c;
}

function ytHeaders() {
  return { 'User-Agent': UA, 'Accept-Language': 'en-US,en;q=0.9', 'Origin': MUSIC,
    'X-Goog-Api-Format-Version': '2' };
}

function files(track) {
  startedAt = now();
  down = {};
  var want = String(track.quality || 'cd');
  var isrc = String(track.isrc || '').trim();
  var out = [];
  var title = coreTitle(track.title || '');
  var lead = String(track.artist || '').split(',')[0];

  // Round one: ids. Deezer's own public API answers without a key and gives the ISRC the page may
  // not have carried — and that ISRC is what makes the other two exact instead of a guess.
  var first = [
    { what: 'deezer.find', url: isrc
      ? DEEZER_API + '/track/isrc:' + encodeURIComponent(isrc)
      : DEEZER_API + '/search?q=' + encodeURIComponent(title + ' ' + (track.artist || '')) + '&limit=25',
      timeout: 9000 },
    isrc ? { what: 'qobuz.search', url: QOBUZ + '/api/search/isrc/' + encodeURIComponent(isrc),
      headers: { 'X-API-Key': KEY }, timeout: 10000 } : null,
    isrc ? { what: 'tidal.search', url: TIDAL + '/api/search/isrc/' + encodeURIComponent(isrc),
      headers: { 'X-API-Key': KEY }, timeout: 12000 } : null,
    { what: 'youtube.search', method: 'POST', url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
      headers: ytHeaders(), body: { context: { client: { clientName: 'WEB_REMIX',
        clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
        query: title + (lead ? ' ' + lead : ''), params: 'EgWKAQIIAWoKEAkQChAFEAMQBA%3D%3D' },
      timeout: 12000 }
  ];
  var answers = askAll(first);

  var deezer = deezerPick(jsonOf(answers[0]), isrc, track);
  if (!isrc && deezer && deezer.isrc) {
    isrc = deezer.isrc;
    var late = askAll([
      { what: 'qobuz.search', url: QOBUZ + '/api/search/isrc/' + encodeURIComponent(isrc),
        headers: { 'X-API-Key': KEY }, timeout: 10000 },
      { what: 'tidal.search', url: TIDAL + '/api/search/isrc/' + encodeURIComponent(isrc),
        headers: { 'X-API-Key': KEY }, timeout: 12000 }
    ]);
    answers[1] = late[0];
    answers[2] = late[1];
  }

  var qobuz = qobuzFindFrom(jsonOf(answers[1]), isrc, track);
  if (!qobuz && timeLeft() > 12000) {
    // Their ISRC index misses re-releases; a plain search still finds the song.
    var qs = jsonOf(ask('qobuz.find', { what: 'qobuz.find',
      url: QOBUZ + '/api/search?title=' + encodeURIComponent(title) +
        (lead ? '&artist=' + encodeURIComponent(lead) : '') + '&limit=10',
      headers: { 'X-API-Key': KEY }, timeout: 9000 }));
    var qrows = (qs && (qs.results || qs.data)) || [];
    for (var qi = 0; qi < qrows.length && !qobuz; qi++) {
      qobuz = qobuzFindFrom(qrows[qi], '', track);
    }
  }
  var qBody = jsonOf(answers[2]);
  var tidal = qBody && qBody.track_id ? { id: String(qBody.track_id) } : null;

  var ytIds = [];
  try { ytIds = answers[3] ? ytIdsFrom(answers[3].text()) : []; } catch (e) { ytIds = []; }

  // Round two: the links, four at once.
  var second = [
    qobuz ? { what: 'qobuz.track', url: QOBUZ + '/api/track/' + qobuz.id + '?strict_24=1',
      headers: { 'X-API-Key': KEY }, timeout: 10000 } : null,
    deezer && has('download.transform') ? { what: 'deezer.link', url: DEEZER + '/api/track/' + deezer.id,
      headers: { 'X-API-Key': KEY }, timeout: 6000 } : null,
    tidal ? { what: 'tidal.stream', url: TIDAL + '/api/stream/' + tidal.id + '?prefer_aac=true',
      headers: { 'X-API-Key': KEY }, timeout: 12000 } : null,
    ytIds.length ? { what: 'youtube.player', method: 'POST',
      url: MUSIC + '/youtubei/v1/player?prettyPrint=false&id=' + ytIds[0],
      headers: ytHeaders(), body: { context: { client: ytClient() },
        videoId: ytIds[0], contentCheckOk: true, racyCheckOk: true }, timeout: 12000 } : null
  ];
  var links = askAll(second);

  // The provider's own route to Deezer fails about every other call (measured: a 15 s connect
  // timeout). Its link is the whole point of the Deezer lane, so it is asked for again while the
  // budget lasts — inside the hook, not on the user's next try.
  function dzLink(r) { var j = jsonOf(r); return j && (j.streamUrl || j.fallbackUrl) ? j : null; }
  log('links: qobuz=' + (jsonOf(links[0]) ? 'yes' : 'no') + ' deezer=' + (dzLink(links[1]) ? 'yes' : 'no') +
    ' tidal=' + (links[2] ? 'yes' : 'no') + ' youtube=' + (jsonOf(links[3]) ? 'yes' : 'no') +
    ' (' + Math.round(now() - startedAt) + ' ms, ' + Math.round(timeLeft()) + ' left)');
  if (deezer && has('download.transform') && !dzLink(links[1])) {
    // Two tries, and only while there is budget left for the other lanes: a dead Deezer route must
    // never eat the answer that Tidal and YouTube could give.
    for (var dzTry = 0; dzTry < 2 && !dzLink(links[1]); dzTry++) {
      if (timeLeft() < 9000) break;
      links[1] = ask('deezer.link', { what: 'deezer.link', url: DEEZER + '/api/track/' + deezer.id,
        headers: { 'X-API-Key': KEY }, timeout: 5000 });
    }
    if (!dzLink(links[1])) log('deezer: the provider cannot reach Deezer for id ' + deezer.id);
  }

  // Monochrome: a whole FLAC file, 16 or 24 bit. Asked last and only while nothing has answered:
  // its stream answers 429 for about two minutes after one file, so it must never be spent on a
  // song another source already has.
  var mono = null;
  if (!out.length && now() > monoBlockedUntil && timeLeft() > 12000) {
    var monoBody = jsonOf(ask('mono.find', {
      what: 'mono.find',
      url: MONO + '/search/tracks?q=' + encodeURIComponent(title + (lead ? ' ' + lead : '')) + '&limit=10',
      headers: { 'User-Agent': MONO_UA, 'Accept': 'application/json' },
      timeout: 10000
    }));
    var monoRows = (monoBody && monoBody.tracks) || [];
    for (var mi = 0; mi < monoRows.length && !mono; mi++) mono = monoTrack(monoRows[mi], track, isrc);
    if (mono) {
      // The bit depth is not in the search answer: it is read from the file's own STREAMINFO by
      // the host, so the label says only what is certain.
      var monoFile = {
        url: MONO + '/track/' + encodeURIComponent(mono.id),
        format: 'flac',
        headers: { 'User-Agent': MONO_UA, 'Referer': MONO + '/' },
        bitDepth: 16, sampleRate: 44100,
        provider: 'Monochrome', isrcMatched: !!mono.isrcMatched
      };
      keep('mono:' + mono.id, { file: monoFile });
      out.push(monoFile);
      log('monochrome: FLAC for id ' + mono.id + (mono.isrcMatched ? ' by ISRC' : ' by title'));
    }
  }

  // Qobuz: a CDN link straight to FLAC.
  var qInfo = jsonOf(links[0]);
  if (qInfo && qInfo.streamUrl) {
    var qFile = {
      url: qInfo.streamUrl, format: 'flac', headers: { 'User-Agent': UA },
      bitDepth: qInfo.bitDepth || (qobuz && qobuz.bitDepth) || 16,
      sampleRate: qInfo.sampleRate || 44100,
      provider: 'Qobuz', isrcMatched: !!(qobuz && qobuz.isrcMatched)
    };
    keep('qobuz:' + qobuz.id, { file: qFile });
    out.push(qFile);
  }
  // Deezer: their CDN, decrypted by the app with the key we derive.
  var dInfo = dzLink(links[1]);
  if (dInfo && (dInfo.streamUrl || dInfo.fallbackUrl) && deezer) {
    var dFile = {
      url: String(dInfo.streamUrl || dInfo.fallbackUrl), format: 'flac', headers: {},
      bitDepth: dInfo.bitDepth || 16, sampleRate: dInfo.sampleRate || 44100,
      provider: 'Deezer', isrcMatched: !!deezer.isrcMatched,
      transform: { algorithm: 'blowfish-cbc-pattern', keyHex: deezerKey(deezer.id),
        ivHex: DEEZER_IV, segmentBytes: 2048, every: 3, offset: 0 }
    };
    keep('deezer:' + deezer.id, { file: dFile });
    out.push(dFile);
  }
  // Tidal: MP4 with AAC 320 — a real 320 from their masters, no re-encode on the phone.
  if (links[2] && tidal) {
    var tFile = {
      url: TIDAL + '/api/stream/' + tidal.id + '?prefer_aac=true',
      format: 'm4a', headers: { 'X-API-Key': KEY }, bitDepth: 16, sampleRate: 44100,
      provider: 'Tidal 320', isrcMatched: true
    };
    keep('tidal-aac:' + tidal.id, { file: tFile });
    out.push(tFile);
  }
  // YouTube Music: an official master in AAC, the last rung.
  var pj = jsonOf(links[3]);
  // The first ranked hit is not always the studio take: a live or remastered one sits next to it,
  // so up to three are tried until one has the song's length.
  for (var ytTry = 0; ytTry < ytIds.length && ytTry < 3; ytTry++) {
    if (ytTry > 0) {
      pj = jsonOf(ask('youtube.player', { what: 'youtube.player', method: 'POST',
        url: MUSIC + '/youtubei/v1/player?prettyPrint=false&id=' + ytIds[ytTry],
        headers: ytHeaders(), body: { context: { client: ytClient() },
          videoId: ytIds[ytTry], contentCheckOk: true, racyCheckOk: true }, timeout: 10000 }));
    }
    var d2 = pj && pj.videoDetails ? pj.videoDetails : {};
    var m2 = d2.lengthSeconds ? Number(d2.lengthSeconds) * 1000 : 0;
    if (pj && pj.streamingData && (!m2 || closeEnough(m2, track.durationMs))) break;
    if (m2) log('youtube: ' + ytIds[ytTry] + ' is ' + Math.round(m2 / 1000) + 's, not ' +
      Math.round((track.durationMs || 0) / 1000) + 's');
    pj = null;
  }
  if (pj && !pj.streamingData) {
    log('youtube: player says ' + ((pj.playabilityStatus && pj.playabilityStatus.status) || 'no streamingData'));
  }
  if (pj && pj.streamingData) {
    var details = pj.videoDetails || {};
    var yms = details.lengthSeconds ? Number(details.lengthSeconds) * 1000 : 0;
    if (!yms || closeEnough(yms, track.durationMs)) {
      var formats = pj.streamingData.adaptiveFormats || [];
      var bestF = null;
      for (var fi = 0; fi < formats.length; fi++) {
        var f = formats[fi];
        if (!f || !f.url) continue;
        if (String(f.mimeType || '').indexOf('audio/mp4') !== 0) continue;
        if (!bestF || (f.bitrate || 0) > (bestF.bitrate || 0)) bestF = f;
      }
      if (!bestF) {
        log('youtube: ' + formats.length + ' format(s), none with a plain mp4 audio url (' +
          (formats.length ? String(formats[0].mimeType || '?') + (formats[0].url ? ' +url' : ' no-url') : '-') + ')');
      }
      if (bestF) {
        var yFile = {
          url: bestF.url, format: 'm4a', headers: { 'User-Agent': UA },
          bitDepth: 16, sampleRate: 48000,
          sizeHint: bestF.contentLength ? Number(bestF.contentLength) : null,
          provider: 'YouTube Music', isrcMatched: false
        };
        keep('yt:' + ytIds[0], { file: yFile });
        out.push(yFile);
      }
    } else {
      log('youtube: ' + Math.round(yms / 1000) + 's vs the song ' +
        Math.round((track.durationMs || 0) / 1000) + 's, skipped');
    }
  }

  log('ladder: qobuz=' + (qobuz ? 'yes' : 'no') + ' deezer=' + (deezer ? 'yes' : 'no') +
    ' tidal=' + (tidal ? 'yes' : 'no') + ' youtube=' + (ytIds.length ? 'yes' : 'no') +
    ' isrc=' + (isrc || '-'));
  out.sort(function (a, b) { return score(b, want) - score(a, want); });
  log(track.title + ': ' + out.length + ' file(s)' +
    (out.length ? ' — ' + out.map(function (f) { return f.provider; }).join(', ') : ' — nothing matched') +
    ' (' + Math.round(now() - startedAt) + ' ms)');
  return out.slice(0, 10);
}

myspoti.provide('download-source', function (track) {
  try {
    return { files: files(track) };
  } catch (e) {
    log('failed: ' + e);
    return { files: [] };
  }
});

// The "Check the sources now" button: each service is asked whether it answers, and the answer is
// shown as it is. A button that says nothing looks broken.
myspoti.on('setting', function (e) {
  if (!e || e.key !== 'check') return;
  startedAt = now();
  down = {};
  var probes = [
    { name: 'Qobuz', url: QOBUZ + '/status', ok: function (j) { return !!(j && (j.healthy_accounts > 0 || j.accounts)); } },
    { name: 'Tidal', url: TIDAL + '/status', ok: function (j) { return !!(j && j.service === 'tidal'); } },
    { name: 'Deezer', url: DEEZER + '/status', ok: function (j) { return !!(j && j.service === 'deezer'); } },
    { name: 'Deezer API', url: DEEZER_API + '/track/isrc:USUM71703861', ok: function (j) { return !!(j && j.id); } }
  ];
  var lines = [];
  for (var i = 0; i < probes.length; i++) {
    var p = probes[i];
    var r = ask('probe', { what: 'probe', url: p.url, headers: { 'X-API-Key': KEY }, timeout: 7000 });
    var j = jsonOf(r);
    lines.push(p.name + ': ' + (j && p.ok(j) ? 'ok' : (r ? 'answers, not ready' : 'no answer')));
  }
  log('sources: ' + lines.join(' | '));
  try { myspoti.notify(lines.join(' · ')); } catch (err) { /* older hosts */ }
});
