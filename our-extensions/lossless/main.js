// Lossless sources for Orpheus — the sources that actually answer, measured 2026-11-21.
//
//   Monochrome  FLAC 16/24, the whole file (12 MB and 33 MB measured, `fLaC` at byte 0)
//   YouTube Music  an official master in AAC ~128 (345.3 s measured, matching Spotify)
//   api.deezer.com  public, keyless: the ISRC and a candidate list, no audio at all
//
// What was removed and why: qobuz/tidal/deezer.anandserver.cfd answer 403 to every request now
// ("This key has been retired. Please sign in from the Antra app"). Their lanes cost four requests
// and several seconds per song and returned nothing, so they are gone rather than left as ballast.
//
// The ladder: every file is scored against the quality the user asked for — the exact answer first,
// then anything better, then worse. A 320 request takes the 320 when one exists, the FLAC when it
// does not, and a 128 only as the last rung; a FLAC request never lands on a 128 while a lossless
// copy is reachable. The host tries the files in this order and keeps the first that passes its own
// header and length checks, so one unusable file costs a step, not the song.

var BUDGET_MS = 26000;
var startedAt = 0;
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/131.0.0.0 Safari/537.36';

var MONO = 'https://tracks.monochrome.st';
/** Monochrome serves its files to a browser-looking client only (a bare curl UA gets 429). */
var MONO_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/131.0.0.0 Safari/537.36';
var DEEZER_API = 'https://api.deezer.com';
var MUSIC = 'https://music.youtube.com';

/** Monochrome answers 429 for about two minutes after it has served one file. */
var monoBlockedUntil = 0;

/** Sources already known to be down this call: not asked twice. */
var down = {};

function now() { return new Date().getTime(); }
function timeLeft() { return BUDGET_MS - (now() - startedAt); }
function has(name) { return FEATURES.indexOf(name) >= 0; }

// The host's feature list arrives as its own kind of array; copied into a plain one, so `indexOf`
// answers the same way in every Rhino build.
var FEATURES = [];
try {
  if (myspoti.features) for (var fi0 = 0; fi0 < myspoti.features.length; fi0++) FEATURES.push(String(myspoti.features[fi0]));
} catch (e) { FEATURES = []; }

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
    if (r.status === 429) monoBlockedUntil = now() + 120000;
    if (!r.ok) {
      // 404 is an answer ("no such song"), a timeout is not. Only the silent kind marks a source
      // down; a 4xx says the request was wrong, not that the source is gone.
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
 * Up to four requests at once when the host understands `http.all`, one by one otherwise. Answers
 * come back in the same order as the specs, null where a request failed or was not made — a null
 * never goes into the batch itself, because one invalid entry fails the whole call.
 */
function askAll(specs) {
  var out = [];
  var i;
  if (has('http.all')) {
    for (var at = 0; at < specs.length; at += 4) {
      var chunk = specs.slice(at, at + 4);
      var batch = [];
      var slot = [];
      for (i = 0; i < chunk.length; i++) {
        var s = chunk[i];
        if (!s || down[s.what] || timeLeft() < 4000) { slot.push(-1); continue; }
        slot.push(batch.length);
        batch.push({ url: s.url, method: s.method || 'GET', headers: s.headers || {},
          body: s.body, timeout: s.timeout || 9000 });
      }
      var answers = null;
      if (batch.length) {
        try { answers = myspoti.http.all(batch); } catch (e) { answers = null; }
      }
      for (i = 0; i < chunk.length; i++) {
        if (slot[i] < 0) { out.push(null); continue; }
        var a = answers ? answers[slot[i]] : null;
        if (a && a.status === 429) monoBlockedUntil = now() + 120000;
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
  if (!r) return null;
  try { return r.json(); } catch (e) { return null; }
}

function textOf(r) {
  if (!r) return '';
  try { return r.text(); } catch (e) { return ''; }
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

/**
 * The same recording, not another trim of it. Measured: one master is 290 s on Spotify and 284 s on
 * YouTube, because the trims differ — a live or extended take is 30 s or more away, which this still
 * rejects. The host repeats the check with its own narrower window.
 */
function closeEnough(ms, wanted) {
  if (!wanted || !ms) return true;
  return (ms >= wanted - 6000 && ms <= wanted + 12000);
}

/**
 * The second pass: a wider window, used only when the strict one found nothing at all. The title
 * and the artist still have to be the song's — only the length is given room, because one recording
 * is cut differently on different releases (a 348 s master is 365 s on one compilation). A candidate
 * is taken only when it is the closest one there is, and how far it is gets said in the journal.
 */
var WIDE_MS = 45000;

function wideEnough(ms, wanted) {
  if (!wanted || !ms) return true;
  return Math.abs(ms - wanted) <= WIDE_MS;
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
  if (one.duration) return Number(one.duration);
  if (one.lengthSeconds) return Number(one.lengthSeconds) * 1000;
  return 0;
}

// ── Links remembered between calls ───────────────────────────────────────────────────────
// Both a Monochrome id and a YouTube media address stay good for hours; asking again costs the
// rate limit that the next song needs.

function kept(key) {
  try {
    var all = myspoti.storage.get('links') || {};
    var one = all[key];
    if (one && one.at && now() - one.at < 3 * 3600 * 1000) return one;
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

// ── Deezer's public API: the ISRC, and a candidate list, no audio ────────────────────────

/** The song's ISRC, from the public keyless API (the page does not always carry one). */
function deezerIsrc(track) {
  var title = coreTitle(track.title || '');
  var body = jsonOf(ask('deezer.find', {
    what: 'deezer.find',
    url: DEEZER_API + '/search?q=' + encodeURIComponent(title + ' ' + (track.artist || '')) + '&limit=25',
    timeout: 9000
  }));
  if (!body) return '';
  var rows = (body && body.data) || [];
  var lead = artistList(track.artist || '');
  for (var i = 0; i < rows.length; i++) {
    var row = rows[i];
    if (!row || !row.id) continue;
    if (!titleOk(row.title, track.title)) continue;
    if (!sameArtist(lead, artistList((row.artist && row.artist.name) || ''))) continue;
    if (!closeEnough(msFrom(row), track.durationMs)) continue;
    if (row.isrc) return String(row.isrc);
  }
  return '';
}

// ── Monochrome: a whole FLAC file ────────────────────────────────────────────────────────

function monoTrack(row, track, isrc, wide) {
  if (!row || !row.id) return null;
  var theirs = Array.isArray(row.artistNames) ? row.artistNames : [];
  var rowIsrc = String(row.isrc || '').toUpperCase();
  // The ISRC is proof when it is there; without it the title and the artist carry the match, and the
  // length only narrows it. That is the same rule in both passes — the second pass only gives the
  // length more room.
  if (isrc && rowIsrc) {
    if (rowIsrc !== String(isrc).toUpperCase()) return null;
  } else {
    if (!titleOk(row.title, track.title)) return null;
    if (!sameArtist(artistList(track.artist || ''), artistList(theirs.join(', ')))) return null;
  }
  var ms = Number(row.duration || 0);
  if (wide ? !wideEnough(ms, track.durationMs) : !closeEnough(ms, track.durationMs)) return null;
  if (row.playable === false) return null;
  return { id: String(row.id), isrc: rowIsrc || String(isrc || ''), isrcMatched: !!(isrc && rowIsrc === String(isrc).toUpperCase()), ms: ms };
}

function monochromeFile(track, isrc) {
  if (now() < monoBlockedUntil) {
    log('monochrome: skipped, it rate-limited a minute ago');
    return null;
  }
  var title = coreTitle(track.title || '');
  var lead = String(track.artist || '').split(',')[0];
  var q = isrc ? (title + ' ' + lead) : (title + (lead ? ' ' + lead : ''));
  var body = jsonOf(ask('mono.find', {
    what: 'mono.find',
    url: MONO + '/search/tracks?q=' + encodeURIComponent(q) + '&limit=10',
    headers: { 'User-Agent': MONO_UA, 'Accept': 'application/json' },
    timeout: 10000
  }));
  if (!body) return null;
  var rows = body.tracks || [];
  var hit = null;
  for (var i = 0; i < rows.length && !hit; i++) hit = monoTrack(rows[i], track, isrc);
  if (!hit) {
    log('monochrome: ' + rows.length + ' row(s), none is this recording');
    return null;
  }
  var cached = kept('mono:' + hit.id);
  if (cached) return cached.file;
  // The search answer carries no bit depth, so it was assumed to be 16 — and a real file measured
  // with ffprobe came back 24 bit / 44.1 kHz. Labelling it 16 made a hi-res master look like a CD
  // copy, which put it below a 16-bit file in the FLAC ladder.
  var file = {
    url: MONO + '/track/' + encodeURIComponent(hit.id),
    format: 'flac',
    headers: { 'User-Agent': MONO_UA, 'Referer': MONO + '/' },
    bitDepth: 24, sampleRate: 44100,
    provider: 'Monochrome', isrcMatched: !!hit.isrcMatched
  };
  keep('mono:' + hit.id, { file: file });
  log('monochrome: FLAC id ' + hit.id + (hit.isrcMatched ? ' by ISRC' : ' by title and length'));
  return file;
}

// ── YouTube Music: an official master in AAC ────────────────────────────────────────────

var YT_CLIENT = {
  clientName: 'VISIONOS', clientVersion: '1.02', deviceMake: 'Apple',
  deviceModel: 'RealityDevice17,1', osName: 'visionOS', osVersion: '26.5.23O471',
  platform: 'MOBILE', hl: 'en', gl: 'US', utcOffsetMinutes: 0
};
var ytVisitor = null;

/**
 * YouTube wants a visitor id before it hands out a player answer; without one the player replies
 * without `streamingData` (measured). It is asked once and kept for the call.
 */
function ytVisitorId() {
  if (ytVisitor) return ytVisitor;
  var r = ask('youtube.visitor', {
    what: 'youtube.visitor', method: 'POST',
    url: MUSIC + '/youtubei/v1/visitor_id?prettyPrint=false',
    headers: ytHeaders(), body: { context: { client: YT_CLIENT } }, timeout: 9000
  });
  var j = jsonOf(r);
  if (j && j.responseContext && j.responseContext.visitorData) ytVisitor = j.responseContext.visitorData;
  return ytVisitor;
}

function ytClient() {
  var c = {};
  for (var k in YT_CLIENT) c[k] = YT_CLIENT[k];
  var v = ytVisitorId();
  if (v) c.visitorData = v;
  return c;
}

function ytHeaders() {
  return { 'User-Agent': UA, 'Accept-Language': 'en-US,en;q=0.9', 'Origin': MUSIC,
    'X-Goog-Api-Format-Version': '2' };
}

/** The official song rows of a search: "ATV" is their masters, a UGC upload is not the record. */
function ytIdsFrom(text) {
  var re = /"videoId":"([A-Za-z0-9_-]{11})"[\s\S]{0,3000}?"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"/g;
  var ids = [], m;
  while ((m = re.exec(text)) !== null && ids.length < 8) if (ids.indexOf(m[1]) < 0) ids.push(m[1]);
  return ids;
}

function youTubeFile(track) {
  var title = coreTitle(track.title || '');
  var lead = String(track.artist || '').split(',')[0];
  var s = ask('youtube.search', {
    what: 'youtube.search', method: 'POST',
    url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
    headers: ytHeaders(),
    body: { context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
      query: title + (lead ? ' ' + lead : ''), params: 'EgWKAQIIAWoKEAkQChAFEAMQBA%3D%3D' },
    timeout: 12000
  });
  var ids = s ? ytIdsFrom(textOf(s)) : [];
  if (!ids.length) {
    log('youtube: no official song row for "' + title + '"');
    return null;
  }
  // The first ranked hit is not always the studio take: a live or remastered one sits next to it,
  // so up to three are tried until one has the song's length.
  var pj = null;
  for (var i = 0; i < ids.length && i < 3; i++) {
    pj = jsonOf(ask('youtube.player', {
      what: 'youtube.player', method: 'POST',
      url: MUSIC + '/youtubei/v1/player?prettyPrint=false&id=' + ids[i],
      headers: ytHeaders(),
      body: { context: { client: ytClient() }, videoId: ids[i], contentCheckOk: true, racyCheckOk: true },
      timeout: 12000
    }));
    var d = pj && pj.videoDetails ? pj.videoDetails : {};
    var ms = d.lengthSeconds ? Number(d.lengthSeconds) * 1000 : 0;
    if (pj && pj.streamingData && (!ms || closeEnough(ms, track.durationMs))) break;
    if (ms) log('youtube: ' + ids[i] + ' is ' + Math.round(ms / 1000) + 's, not ' +
      Math.round((track.durationMs || 0) / 1000) + 's');
    pj = null;
  }
  if (!pj || !pj.streamingData) {
    log('youtube: no playable answer (' +
      ((pj && pj.playabilityStatus && pj.playabilityStatus.status) || 'no streamingData') + ')');
    return null;
  }
  var formats = pj.streamingData.adaptiveFormats || [];
  var best = null;
  for (var fi = 0; fi < formats.length; fi++) {
    var f = formats[fi];
    if (!f || !f.url) continue;
    // Audio-only MP4 (AAC). An Opus/WebM stream is skipped: the app's own checks read a FLAC or an
    // MP4 track, and offering something it cannot open costs a step for nothing.
    if (String(f.mimeType || '').indexOf('audio/mp4') !== 0) continue;
    if (!best || (f.bitrate || 0) > (best.bitrate || 0)) best = f;
  }
  if (!best) {
    log('youtube: ' + formats.length + ' format(s), no AAC audio among them');
    return null;
  }
  var file = {
    url: best.url, format: 'm4a', headers: { 'User-Agent': UA },
    bitDepth: 16, sampleRate: 48000,
    sizeHint: best.contentLength ? Number(best.contentLength) : null,
    bitrate: best.bitrate ? Number(best.bitrate) : null,
    provider: 'YouTube Music', isrcMatched: false
  };
  keep('yt:' + ids[0], { file: file });
  log('youtube: AAC ' + Math.round((best.bitrate || 0) / 1000) + ' kbps, ' +
    (best.contentLength ? Math.round(Number(best.contentLength) / 1048576) + ' MB' : 'size unknown'));
  return file;
}

// ── The answer ──────────────────────────────────────────────────────────────────────────

/**
 * How well a file answers the quality asked for: the exact answer first, then anything better,
 * then worse. Highest score is handed over first; the host keeps the first file it can use.
 */
/**
 * Two settings, two ladders.
 *
 * FLAC (want `cd` / `hi-res` / `flac`): a lossless master first — 16-bit before 24-bit for CD, the
 * other way round for hi-res — then the best lossy copy there is, down to the worst.
 *
 * Lossy (`aac320` / `lossy`, the "96 to 320 kbit/s" setting): the *best* rate inside that range —
 * a 320 first, then 256, then 192, then 128, and 96 is the floor. That is what "pick the best of the
 * range" means, so streaming 128 is preferred over nothing at all but never over a real 320.
 *
 * A lossless file is not part of the lossy range: someone who chose 96–320 did not ask for 30 MB a
 * song. Only when no lossy copy of the song exists at all does a FLAC get used there, and it still
 * loses to any in-range copy and beats a sub-96 one.
 *
 * The rate is read from the file itself. Matching on the provider's name was wrong: YouTube's rows
 * are called "YouTube Music", so no name ever contained 320, and a 128 kbps stream scored the same
 * as a real 320 one.
 */
function score(file, want) {
  var lossless = file.format === 'flac';
  var depth = file.bitDepth || 16;
  var kbps = Number(file.bitrate || 0) / 1000;
  var lossyWanted = (want === 'aac320' || want === 'lossy' || want === 'small');
  var base;

  if (lossyWanted) {
    if (want === 'small') {
      // The smallest setting wants the smallest copy, not the best one: 96 first, then smaller,
      // and a big file only when there is nothing else.
      if (lossless) base = 10;
      else if (!kbps) base = 50;
      else if (kbps <= 96) base = 100 - Math.max(0, 96 - kbps) * 0.2;
      else base = 60 - Math.min(40, (kbps - 96) * 0.15);
    } else if (lossless) {
      // Not what this setting asked for, but better than a sub-96 copy and worse than any in-range one.
      base = 50;
    } else if (kbps) {
      // Continuous inside the range: 96 is the floor, 320 the top, so 320 always beats 256 and 256
      // always beats 192 — no ties that would let an arbitrary order decide.
      var r = Math.max(96, Math.min(320, kbps));
      base = 60 + (r - 96) * (40 / 224);
    } else {
      // Unknown rate: below a known 320, above a known sub-96 copy.
      base = 70;
    }
  } else if (want === 'hi-res' || want === 'flac') {
    // A lossy copy is the fallback here, so its rate still decides which one is picked: a 320 copy
    // must beat a 256, not tie with it.
    base = lossless ? (depth >= 24 ? 100 : 88) : 45 + Math.max(0, Math.min(320, kbps || 0)) * (21 / 320);
  } else {
    // FLAC means "the best master": a 24-bit one first, a 16-bit one after it, then any lossy copy.
    base = lossless ? (depth >= 24 ? 100 : 92) : 45 + Math.max(0, Math.min(320, kbps || 0)) * (17 / 320);
  }

  if (file.isrcMatched) base += 2;
  return base;
}

function files(track) {
  startedAt = now();
  down = {};
  var want = String(track.quality || 'cd');
  var isrc = String(track.isrc || '').trim();
  var out = [];

  // Round one, four at once: the ISRC from Deezer's public API, the YouTube search, and (when the
  // page already carried an ISRC) the Monochrome search — that one is the expensive request, so it
  // goes with the others instead of after them.
  var first = [
    { what: 'deezer.find', url: DEEZER_API + '/search?q=' +
      encodeURIComponent(coreTitle(track.title || '') + ' ' + (track.artist || '')) + '&limit=25', timeout: 9000 },
    { what: 'youtube.search', method: 'POST', url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
      headers: ytHeaders(),
      body: { context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
        query: coreTitle(track.title || '') + (track.artist ? ' ' + String(track.artist).split(',')[0] : ''),
        params: 'EgWKAQIIAWoKEAkQChAFEAMQBA%3D%3D' }, timeout: 12000 },
    now() >= monoBlockedUntil ? { what: 'mono.find', url: MONO + '/search/tracks?q=' +
      encodeURIComponent(coreTitle(track.title || '') + ' ' + String(track.artist || '').split(',')[0]) + '&limit=10',
      headers: { 'User-Agent': MONO_UA, 'Accept': 'application/json' }, timeout: 10000 } : null
  ];
  var answers = askAll(first);

  // The ISRC: from the page, else from Deezer's own answer.
  var dzBody = jsonOf(answers[0]);
  if (!isrc && dzBody) {
    var rows = dzBody.data || [];
    var lead = artistList(track.artist || '');
    for (var i = 0; i < rows.length && !isrc; i++) {
      var row = rows[i];
      if (!row || !row.id || !row.isrc) continue;
      if (!titleOk(row.title, track.title)) continue;
      if (!sameArtist(lead, artistList((row.artist && row.artist.name) || ''))) continue;
      if (!closeEnough(msFrom(row), track.durationMs)) continue;
      isrc = String(row.isrc);
    }
  }

  // Monochrome: the whole FLAC. A hit found while the ISRC was still unknown is re-checked by the
  // ISRC once it is known — a title match alone is what the extra check is for.
  var monoBody = jsonOf(answers[2]);
  var monoRows = (monoBody && monoBody.tracks) || [];
  var mono = null, monoWide = false;
  for (var mi = 0; mi < monoRows.length && !mono; mi++) mono = monoTrack(monoRows[mi], track, isrc, false);
  if (!mono) {
    // Second pass: the closest of the same song, when the strict length window found nothing.
    var bestGap = WIDE_MS + 1;
    for (var mw = 0; mw < monoRows.length; mw++) {
      var cand = monoTrack(monoRows[mw], track, isrc, true);
      if (!cand) continue;
      var gap = Math.abs(cand.ms - (track.durationMs || 0));
      if (gap < bestGap) { bestGap = gap; mono = cand; monoWide = true; }
    }
    if (mono) log('monochrome: closest cut is ' + Math.round(mono.ms / 1000) +
      's against the song \'' + Math.round((track.durationMs || 0) / 1000) + 's, taken');
  }
  if (mono) {
    var cached = kept('mono:' + mono.id);
    var monoFile = cached ? cached.file : {
      url: MONO + '/track/' + encodeURIComponent(mono.id),
      format: 'flac',
      headers: { 'User-Agent': MONO_UA, 'Referer': MONO + '/' },
      // Measured on a real file: 24 bit / 44.1 kHz, not the 16 the search answer implies.
      bitDepth: 24, sampleRate: 44100,
      provider: monoWide ? 'Monochrome (другой отрезок)' : 'Monochrome',
      isrcMatched: !!mono.isrcMatched
    };
    if (!cached) keep('mono:' + mono.id, { file: monoFile });
    out.push(monoFile);
    log('monochrome: FLAC id ' + mono.id + (mono.isrcMatched ? ' by ISRC' : ' by title and length'));
  } else if (monoRows.length) {
    log('monochrome: ' + monoRows.length + ' row(s), none is this recording');
  }

  // YouTube Music: an official master in AAC, the last rung of the ladder.
  var ytIds = answers[1] ? ytIdsFrom(textOf(answers[1])) : [];
  if (ytIds.length) {
    var pj = null;
    var ytWide = false;
    for (var yi = 0; yi < ytIds.length && yi < 3; yi++) {
      pj = jsonOf(ask('youtube.player', {
        what: 'youtube.player', method: 'POST',
        url: MUSIC + '/youtubei/v1/player?prettyPrint=false&id=' + ytIds[yi],
        headers: ytHeaders(),
        body: { context: { client: ytClient() }, videoId: ytIds[yi], contentCheckOk: true, racyCheckOk: true },
        timeout: 12000
      }));
      var d = pj && pj.videoDetails ? pj.videoDetails : {};
      var ms = d.lengthSeconds ? Number(d.lengthSeconds) * 1000 : 0;
      if (pj && pj.streamingData && (!ms || closeEnough(ms, track.durationMs))) break;
      if (ms) log('youtube: ' + ytIds[yi] + ' is ' + Math.round(ms / 1000) + 's, not ' +
        Math.round((track.durationMs || 0) / 1000) + 's');
      // The strict window is over: remember the closest cut of the song, and use it if nothing
      // better turns up. The title and the artist already matched — only the length is off.
      if (pj && pj.streamingData && ms && wideEnough(ms, track.durationMs)) {
        if (!ytWide || Math.abs(ms - (track.durationMs || 0)) < Math.abs(ytWide.diff)) {
          ytWide = { pj: pj, id: ytIds[yi], diff: ms - (track.durationMs || 0) };
        }
      }
      pj = null;
    }
    if (!pj && ytWide) {
      pj = ytWide.pj;
      log('youtube: closest cut is ' +
        Math.round(Number((ytWide.pj.videoDetails || {}).lengthSeconds) || 0) +
        's against the song \'' + Math.round((track.durationMs || 0) / 1000) + 's, taken');
    }
    if (pj && pj.streamingData) {
      var formats = pj.streamingData.adaptiveFormats || [];
      var best = null;
      for (var fi = 0; fi < formats.length; fi++) {
        var f = formats[fi];
        if (!f || !f.url) continue;
        if (String(f.mimeType || '').indexOf('audio/mp4') !== 0) continue;
        if (!best || (f.bitrate || 0) > (best.bitrate || 0)) best = f;
      }
      if (best) {
        var ytFile = {
          url: best.url, format: 'm4a', headers: { 'User-Agent': UA },
          bitDepth: 16, sampleRate: 48000,
          sizeHint: best.contentLength ? Number(best.contentLength) : null,
          bitrate: best.bitrate ? Number(best.bitrate) : null,
          provider: ytWide ? 'YouTube (другой отрезок)' : 'YouTube Music', isrcMatched: false
        };
        keep('yt:' + (ytWide ? ytWide.id : ytIds[0]), { file: ytFile });
        out.push(ytFile);
        log('youtube: AAC ' + Math.round((best.bitrate || 0) / 1000) + ' kbps');
      } else {
        log('youtube: ' + formats.length + ' format(s), no AAC audio among them');
      }
    } else {
      log('youtube: no playable answer');
    }
  } else {
    log('youtube: no official song row');
  }

  out.sort(function (a, b) { return score(b, want) - score(a, want); });
  log(track.title + ': ' + out.length + ' file(s)' +
    (out.length ? ' — ' + out.map(function (f) { return f.provider; }).join(', ') : ' — nothing matched') +
    ', isrc=' + (isrc || '-') + ' (' + Math.round(now() - startedAt) + ' ms)');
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

// The "Check the sources now" button: each source is asked whether it answers, and the answer is
// shown as it is. A button that says nothing looks broken.
myspoti.on('setting', function (e) {
  if (!e || e.key !== 'check') return;
  startedAt = now();
  down = {};
  var probes = [
    { name: 'Monochrome', url: MONO + '/search/tracks?q=test&limit=1', timeout: 8000,
      ok: function (j) { return !!(j && j.tracks); }, headers: { 'User-Agent': MONO_UA, 'Accept': 'application/json' } },
    { name: 'YouTube', url: MUSIC + '/', timeout: 6000, ok: function (r) { return !!r; } },
    { name: 'Deezer API', url: DEEZER_API + '/track/isrc:USUM71703861', timeout: 8000,
      ok: function (j) { return !!(j && j.id); } }
  ];
  var lines = [];
  for (var i = 0; i < probes.length; i++) {
    var p = probes[i];
    var r = ask('probe', { what: 'probe', url: p.url, headers: p.headers, timeout: p.timeout });
    var j = jsonOf(r);
    lines.push(p.name + ': ' + (j && p.ok(j) ? 'ok' : (r ? 'answers, not ready' : 'no answer')));
  }
  log('sources: ' + lines.join(' | '));
  try { myspoti.notify(lines.join(' · ')); } catch (err) { /* older hosts */ }
});
