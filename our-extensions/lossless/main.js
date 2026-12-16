// Lossless sources for Orpheus — rewritten on measured behaviour.
//
// Both sources were tested by hand before this file existed:
//
//   Monochrome  tracks.monochrome.st
//               GET /search/tracks?q=<title>&limit=25  → JSON { tracks: [...] }
//               GET /track/<id>                        → the whole FLAC (ffprobe: 24 bit, 44.1 kHz)
//               Range works (206 with a correct Content-Range), so the host may fetch it in chunks.
//               The search must carry the TITLE ALONE: with the artist appended the catalogue answers
//               unrelated rows ("pinKing HOYO-MiX" came back as MARTILLAZO by Dani Flow).
//               It rate-limits with 429 {"error":"oooooooooooooooooof beep boop"} when hammered and
//               recovers in about a minute, so one search per song and a cooldown after a 429.
//
//   YouTube Music
//               /youtubei/v1/search with WEB_REMIX gives the song rows.
//               /youtubei/v1/player with VISIONOS gives audio — but ONLY together with the
//               visitorData that the search answer carries. Without it: LOGIN_REQUIRED, zero audio.
//               That is what the phone saw on every song while the server worked.
//               The audio is AAC ~128 kbps: Premium-free YouTube has nothing higher, so a "320" here
//               never exists and the ladder knows it.
//
//   api.deezer.com  public, keyless: the ISRC only. No audio (its files are 30-second previews).
//
// The protocol has three quality words — "hi-res", "cd", "small" — and refuses anything else with
// "quality X" before this file is called at all. Those are the only ones read here. The user's two
// settings map onto them: FLAC → "hi-res", 96–320 → "small". "flac" and "lossy" are accepted too,
// in case a later host learns those words.
//
// Everything goes through log(): an empty answer with no reason is what made the last rounds hard.

var BUDGET_MS = 24000;
var AUDIO_BUDGET_MS = 13500;
var activeBudgetMs = BUDGET_MS;
var startedAt = 0;
function now() { return new Date().getTime(); }
function left() { return activeBudgetMs - (now() - startedAt); }

var QOBUZ_API = 'https://qbz-api.fly.dev';
var TIDAL_UPTIME = 'https://tidal-uptime.props-76styles.workers.dev/';
var ALLOWED_UPTIME_SUFFIXES = [
  '.samidy.com', '.squid.wtf', '.qqdl.site', '.spotisaver.net',
  '.geeked.wtf', '.dyamuh.dev', '.aluratech.org', '.studentsneed.help',
  '.binimum.org', '.monochrome.tf', '.p1nkhamster.xyz', '.tidal.com'
];
var MONO = 'https://tracks.monochrome.st';
var RHYTHMAX = 'https://hifi.odskyler.com';
var TIDAL_AUTH = 'https://auth.odskyler.workers.dev/token';
var TIDAL_API = 'https://api.tidal.com/v1';
var SONGLINK = 'https://song.link';
var DEEZER_API = 'https://api.deezer.com';
var MUSIC = 'https://music.youtube.com';

// A browser-looking agent: Monochrome answers a bare client with 429.
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/131.0.0.0 Safari/537.36';

function log(line) {
  try { myspoti.log(line); } catch (e) { /* an older host has no log */ }
}

// ── What the host understands ───────────────────────────────────────────────────────────

// The feature list is the host's own array: copied into a plain one, so indexOf behaves the same in
// every script engine.
var FEATURES = [];
try {
  if (myspoti.features) {
    for (var f0 = 0; f0 < myspoti.features.length; f0++) FEATURES.push(String(myspoti.features[f0]));
  }
} catch (e) { FEATURES = []; }
function has(name) { return FEATURES.indexOf(name) >= 0; }

// ── HTTP ────────────────────────────────────────────────────────────────────────────────

var reqTimes = [];
function pruneReqs() {
  var cutoff = now() - 61000;
  while (reqTimes.length && reqTimes[0] < cutoff) reqTimes.shift();
}
function noteReq(count) {
  var t = now();
  for (var i = 0; i < count; i++) reqTimes.push(t);
  pruneReqs();
}

var callQuotaHit = false;
var callNetErrors = 0;
var callAnswered = false;
var lastHttpCode = 0;

function isMonoTarget(what, url) {
  return isMonoWhat(what) || (!!url && String(url).indexOf(MONO) === 0);
}

function isMonoUnavailableStatus(status) {
  return status === 301 || status === 302 || status === 308 || status === 401 || status === 403;
}

function acceptResponse(spec, r) {
  var what = spec.what;
  var url = spec.url;
  if (!r) {
    callNetErrors++;
    sourceFailed(what, url);
    log(what + ': no answer');
    return null;
  }
  if (typeof r.status === 'number') {
    callAnswered = true;
    lastHttpCode = r.status;
  }
  if (r.status === 429) {
    throttled(what, url);
    return null;
  }
  if (isMonoTarget(what, url) && isMonoUnavailableStatus(r.status)) {
    monoUnavailable(r.status);
    return null;
  }
  if (r.status >= 500) {
    sourceFailed(what, url);
    log(what + ': http ' + r.status);
    return null;
  }
  if (r.status < 200 || r.status > 299) {
    log(what + ': http ' + r.status);
    return null;
  }
  sourceSucceeded(what, url);
  return r;
}

/**
 * One request; null when it did not answer or answered an error. A 429 or auth/redirect on a
 * Monochrome call starts that source's cooldown immediately.
 */
function get(spec) {
  if (left() < 3000) { log(spec.what + ': out of time'); return null; }
  noteReq(1);
  try {
    var r = spec.method === 'POST'
      ? myspoti.http.post(spec.url, spec.body,
          { headers: spec.headers || {}, timeout: spec.timeout || 10000 })
      : myspoti.http.get(spec.url,
          { headers: spec.headers || {}, timeout: spec.timeout || 10000 });
    return acceptResponse(spec, r);
  } catch (e) {
    var msg = String(e || '');
    if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) callQuotaHit = true;
    else { callNetErrors++; sourceFailed(spec.what, spec.url); }
    log(spec.what + ': ' + msg);
    return null;
  }
}

/** Up to four at once when the host can, one by one otherwise. Same order out, null for failures. */
function getAll(specs) {
  var out = [];
  var i;
  if (!has('http.all')) {
    for (i = 0; i < specs.length; i++) out.push(specs[i] ? get(specs[i]) : null);
    return out;
  }
  for (var at = 0; at < specs.length; at += 4) {
    var chunk = specs.slice(at, at + 4);
    var batch = [];
    var slot = [];
    for (i = 0; i < chunk.length; i++) {
      var s = chunk[i];
      if (!s || left() < 3000) { slot.push(-1); continue; }
      slot.push(batch.length);
      batch.push({ url: s.url, method: s.method || 'GET', headers: s.headers || {},
        body: s.body, timeout: s.timeout || 10000 });
    }
    var answers = null;
    if (batch.length) {
      noteReq(batch.length);
      try { answers = myspoti.http.all(batch); } catch (e) {
        var msg = String(e || '');
        if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) callQuotaHit = true;
        else callNetErrors++;
        answers = null;
        log('http.all: ' + msg);
      }
    }
    for (i = 0; i < chunk.length; i++) {
      if (slot[i] < 0) { out.push(null); continue; }
      var a = answers ? answers[slot[i]] : null;
      if (a && a.error != null) {
        var err = String(a.error);
        if (err.indexOf('in a minute') >= 0 || err.indexOf('quota') >= 0) callQuotaHit = true;
        else { callNetErrors++; sourceFailed(chunk[i].what, chunk[i].url); }
        log(chunk[i].what + ': ' + err);
        out.push(null);
        continue;
      }
      out.push(acceptResponse(chunk[i], a));
    }
  }
  return out;
}

function jsonOf(r) {
  if (!r) return null;
  try { return r.json(); } catch (e) { return null; }
}
function textOf(r) {
  if (!r) return '';
  if (typeof r.body === 'string') return r.body;
  try { return typeof r.text === 'function' ? r.text() : ''; } catch (e) { return ''; }
}

// ── Monochrome & Deezer cooldowns ──────────────────────────────────────────────────────

var monoBlockedUntil = 0;
var monoDownUntil = 0;
var monoDownStreak = 0;
var monoFailedThisCall = false;
var qobuzDownUntil = 0;
var qobuzDownStreak = 0;
var qobuzRateLimitedUntil = 0;
var deezerDownUntil = 0;
var deezerDownStreak = 0;
function isMonoWhat(what) {
  return !!what && what.indexOf('mono') === 0;
}
function isQobuzWhat(what) {
  return !!what && what.indexOf('qobuz') === 0;
}
function qobuzFailed(what) {
  qobuzDownStreak++;
  var waitMs = qobuzDownStreak >= 2 ? 180000 : 60000;
  qobuzDownUntil = now() + waitMs;
  log(what + ': unreachable/error, skipped for ' + Math.round(waitMs / 1000) + ' s');
}
function qobuzSucceeded() {
  qobuzDownStreak = 0;
  qobuzDownUntil = 0;
}
function sourceFailed(what, url) {
  if (isMonoTarget(what, url)) monoFailed(what, url);
  else if (isQobuzWhat(what)) qobuzFailed(what);
  else if (what === 'deezer.find') {
    deezerDownStreak++;
    var waitMs = deezerDownStreak >= 2 ? 300000 : 60000;
    deezerDownUntil = now() + waitMs;
    log('deezer: unreachable/timeout, skipped for ' + Math.round(waitMs / 1000) + ' s');
  }
}
function sourceSucceeded(what, url) {
  if (isMonoTarget(what, url)) monoSucceeded(what, url);
  else if (isQobuzWhat(what)) qobuzSucceeded();
  else if (what === 'deezer.find') {
    deezerDownStreak = 0;
    deezerDownUntil = 0;
  }
}
function monoUnavailable(status) {
  monoFailedThisCall = true;
  monoDownStreak = Math.max(monoDownStreak, 2);
  monoDownUntil = now() + 300000;
  log('monochrome: unavailable (http ' + status + '), skipped for 300 s');
}
function monoFailed(what, url) {
  if (!isMonoTarget(what, url)) return;
  monoFailedThisCall = true;
  monoDownStreak++;
  var waitMs = monoDownStreak >= 2 ? 180000 : 60000;
  monoDownUntil = now() + waitMs;
  log('monochrome: unreachable/timeout, skipped for ' + Math.round(waitMs / 1000) + ' s');
}
function monoSucceeded(what, url) {
  if (!isMonoTarget(what, url)) return;
  monoDownStreak = 0;
  monoDownUntil = 0;
}
function throttled(what, url) {
  if (isMonoTarget(what, url)) {
    monoBlockedUntil = now() + 90000;
    log('monochrome: rate-limited (429), skipped for 90 s');
  } else if (isQobuzWhat(what)) {
    qobuzRateLimitedUntil = now() + 60000;
    log('qobuz: rate-limited (429), skipped for 60 s');
  } else {
    log(what + ': rate-limited (429)');
  }
}

// ── Matching ────────────────────────────────────────────────────────────────────────────

function norm(s) {
  return String(s == null ? '' : s)
    .toLowerCase()
    .replace(/[\u2018\u2019\u02bc]/g, "'")
    .replace(/&/g, ' and ')
    .replace(/[.,!?;:()\[\]{}"'`~@#$%^*+=|\\/<>_\-]+/g, ' ')
    .replace(/[\u2010-\u2015\u2022\u2026\u00b7\u2605\u2606\u2661\u2665\u266a\u266b\u3000-\u3002\u3008-\u3011\u3014-\u301b\u301c\u30fb\uff01-\uff0f\uff1a-\uff20\uff3b-\uff40\uff5b-\uff65]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

/** "A, B feat. C" → ["a", "b", "c"]: any one of them matching is enough. */
function artists(s) {
  var parts = String(s == null ? '' : s)
    .split(/\s*(?:,|;|\/|&|\bfeat\.?|\bft\.?|\bfeaturing\b|\bwith\b|\bx\b|\bvs\.?\b)\s*/i);
  var out = [];
  for (var i = 0; i < parts.length; i++) {
    var n = norm(parts[i]);
    if (n && n !== 'and' && out.indexOf(n) < 0) out.push(n);
  }
  return out;
}

/**
 * Any artist in common. Substring matching only for names longer than four characters, so that a
 * one-letter act ("E") never matches "BENEE" — a real pair in the user's library.
 */
function sameArtist(mine, theirs) {
  if (!mine.length || !theirs.length) return true;
  for (var i = 0; i < mine.length; i++) {
    for (var j = 0; j < theirs.length; j++) {
      if (mine[i] === theirs[j]) return true;
      if (mine[i].length > 4 && theirs[j].indexOf(mine[i]) >= 0) return true;
      if (theirs[j].length > 4 && mine[i].indexOf(theirs[j]) >= 0) return true;
    }
  }
  return false;
}

/** The plain title: version tails and bracketed extras dropped, a featured credit kept. */
function coreTitle(title) {
  return String(title == null ? '' : title)
    .replace(/\s*[\(\[]([^\)\]]*)[\)\]]\s*/g, function (all, inner) {
      return /feat|ft\.|with /i.test(inner) ? ' ' + inner + ' ' : ' ';
    })
    .replace(/\s*-\s*(remaster(ed)?|single version|album version|radio edit|live|mono|stereo|explicit|deluxe).*$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
}

/** Core title with featured credits removed, for length/script heuristics. */
function coreNoFeat(title) {
  return String(title == null ? '' : title)
    .replace(/\s*[\(\[][^\)\]]*[\)\]]\s*/g, ' ')
    .replace(/\s+\b(?:feat|ft|featuring)\.?\b.*$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function hasNonLatin(s) {
  return /[^\u0000-\u024f\s0-9]/.test(String(s || ''));
}

var NOT_THE_SONG = [
  'instrumental', 'karaoke', 'less vocal', 'off vocal', 'backing track', 'acapella',
  'cover', 'tribute', 'slowed', 'reverb', 'nightcore', 'sped up', '8d audio',
  'remix', 'live', 'acoustic', 'demo', 'full ver', 'short ver', 'tv size', 'piano ver'
];

var REQ_MODIFIERS = [
  'remix', 'slowed', 'nightcore', 'sped up', 'instrumental', 'karaoke', 'acoustic', 'cover', 'live'
];

function requiredModifierOk(found, wanted) {
  var f = ' ' + norm(found) + ' ';
  var w = ' ' + norm(wanted) + ' ';
  for (var i = 0; i < REQ_MODIFIERS.length; i++) {
    var mark = ' ' + REQ_MODIFIERS[i] + ' ';
    if (w.indexOf(mark) >= 0 && f.indexOf(mark) < 0) return false;
  }
  return true;
}

function titleForbidden(found, wanted) {
  var f = ' ' + norm(found) + ' ';
  var w = ' ' + norm(wanted) + ' ';
  if (!w.trim() || !f.trim()) return false;
  for (var k = 0; k < NOT_THE_SONG.length; k++) {
    var mark = ' ' + NOT_THE_SONG[k] + ' ';
    if (f.indexOf(mark) >= 0 && w.indexOf(mark) < 0) return true;
  }
  return false;
}

/** The same song, not a karaoke or remix take of it. Self-contained for test-title.js. */
function titleOk(found, wanted, artist) {
  var fn = norm(found);
  var wn = norm(wanted);
  if (!wn || !fn) return true;
  var f = ' ' + fn + ' ';
  var w = ' ' + wn + ' ';
  for (var k = 0; k < NOT_THE_SONG.length; k++) {
    var mark = ' ' + NOT_THE_SONG[k] + ' ';
    if (f.indexOf(mark) >= 0 && w.indexOf(mark) < 0) return false;
  }
  function safeExtras(s) {
    return String(s == null ? '' : s)
      .replace(/\s*[\(\[]\s*from\s[^\)\]]*[\)\]]/ig, ' ')
      .replace(/\s*[\(\[]\s*original\b[^\)\]]*(?:soundtrack|score)[^\)\]]*[\)\]]/ig, ' ')
      .replace(/\s*[\(\[]\s*official\s+(?:audio|video|lyric\s+video|music\s+video)\s*[\)\]]/ig, ' ');
  }
  var artParts = String(artist == null ? '' : artist)
    .split(/\s*(?:,|;|&|\bfeat\.?|\bft\.?|\bfeaturing\b)\s*/i)
    .map(norm).filter(Boolean);
  function stripArtistPrefix(raw) {
    var s = String(raw == null ? '' : raw);
    var m = s.match(/^(.+?)\s+[-–—]\s+(.+)$/);
    if (m && artParts.indexOf(norm(m[1])) >= 0) return m[2];
    return s;
  }
  var foundRaw = stripArtistPrefix(found);
  var wantedClean = stripArtistPrefix(safeExtras(wanted));
  var wantedNoParenCredit = String(wantedClean)
    .replace(/\s*[\(\[]\s*(?:feat\.?|ft\.?|featuring|with)\b[^\)\]]*[\)\]]/ig, ' ');
  var fnBase = norm(foundRaw) || fn;
  var wnBase = norm(wantedNoParenCredit)
    .replace(/\s*\b(?:feat|ft|featuring)\b.*$/, '').trim() || norm(wantedClean) || wn;
  var fBase = ' ' + fnBase + ' ';
  var wBase = ' ' + wnBase + ' ';
  if (fnBase === wnBase || fnBase === wn || fn === wnBase) return true;
  // "星の在り処 - Hoshi No Arika": two scripts, one half exactly matches; caller still checks artist.
  var pair = String(wantedNoParenCredit).split(/\s+[-–—]\s+/);
  if (artParts.length && pair.length === 2) {
    var p0 = pair[0].trim(), p1 = pair[1].trim();
    var n0 = norm(p0), n1 = norm(p1);
    if (n0 && n1 && hasNonLatin(p0) !== hasNonLatin(p1) &&
        (fnBase === n0 || fnBase === n1 || fn === n0 || fn === n1)) return true;
  }
  if (fBase.indexOf(wBase) >= 0) return true;
  var fw = fnBase.split(' ');
  var wwBase = wnBase.split(' ');
  if (fw.length >= 2 && fw.length / (wwBase.length || 1) >= 0.6 && wBase.indexOf(fBase) >= 0) return true;
  var hit = 0;
  for (var i = 0; i < wwBase.length; i++) if (wwBase[i] && f.indexOf(' ' + wwBase[i] + ' ') >= 0) hit++;
  return hit / (wwBase.length || 1) >= 0.7;
}

/** The strict length window: −6 s to +12 s. A preview is far shorter, another cut far longer. */
function nearMs(ms, want) {
  if (!want || !ms) return true;
  return ms >= want - 6000 && ms <= want + 12000;
}

/** The second pass: ±45 s. Only the length is given room — title and artist still carry the match. */
var WIDE_MS = 45000;
function wideMs(ms, want) {
  if (!want || !ms) return true;
  return Math.abs(ms - want) <= WIDE_MS;
}

function msFrom(one) {
  if (!one) return 0;
  if (one.duration_ms) return Number(one.duration_ms);
  if (one.durationMs) return Number(one.durationMs);
  if (one.duration) return Number(one.duration);
  if (one.lengthSeconds) return Number(one.lengthSeconds) * 1000;
  return 0;
}

// ── Monochrome ──────────────────────────────────────────────────────────────────────────

/** Exact ISRC match in [nearMs] or [wideMs]; null when ISRC is absent or differs. */
function pickMonoIsrc(row, track, wantIsrc, wide) {
  if (!row || !row.id || row.playable === false || !wantIsrc) return null;
  var rowIsrc = String(row.isrc || '').toUpperCase();
  if (!rowIsrc || rowIsrc !== String(wantIsrc).toUpperCase()) return null;
  var ms = Number(row.duration || 0);
  if (wide ? !wideMs(ms, track.durationMs) : !nearMs(ms, track.durationMs)) return null;
  return { id: String(row.id), ms: ms, byIsrc: true };
}

/** Title, artist and length match; used when ISRC is missing or belongs to another edition. */
function pickMonoMeta(row, track, wide) {
  if (!row || !row.id || row.playable === false) return null;
  var theirs = Array.isArray(row.artistNames) ? row.artistNames.join(', ') : '';
  if (!titleOk(row.title, track.title, track.artist)) return null;
  if (!requiredModifierOk(row.title, track.title)) return null;
  if (!sameArtist(artists(track.artist || ''), artists(theirs))) return null;
  var ms = Number(row.duration || 0);
  if (wide ? !wideMs(ms, track.durationMs) : !nearMs(ms, track.durationMs)) return null;
  return { id: String(row.id), ms: ms, byIsrc: false };
}

function monoFile(hit, wide) {
  return {
    url: MONO + '/track/' + encodeURIComponent(hit.id),
    format: 'flac',
    headers: { 'User-Agent': UA, 'Referer': MONO + '/' },
    bitDepth: 24, sampleRate: 44100,
    provider: wide ? 'Monochrome (other cut)' : 'Monochrome',
    isrcMatched: !!hit.byIsrc
  };
}

/**
 * The FLAC of the song, from a search answer already in hand:
 * 1) exact ISRC in strict window, 2) title+artist in strict window,
 * 3) closest ISRC or title+artist in wide window (±45 s).
 */
function monoFromRows(rows, track, wantIsrc) {
  if (!rows || !rows.length) return null;
  var hit = null, i;
  for (i = 0; i < rows.length && !hit; i++) hit = pickMonoIsrc(rows[i], track, wantIsrc, false);
  for (i = 0; i < rows.length && !hit; i++) hit = pickMonoMeta(rows[i], track, false);
  var wide = false;

  if (!hit) {
    var best = null;
    for (i = 0; i < rows.length; i++) {
      var cand = pickMonoIsrc(rows[i], track, wantIsrc, true) || pickMonoMeta(rows[i], track, true);
      if (!cand) continue;
      var gap = Math.abs(cand.ms - (track.durationMs || 0));
      if (!best || gap < best.gap) best = { hit: cand, gap: gap };
    }
    if (best) {
      hit = best.hit;
      wide = true;
      log('monochrome: closest cut is ' + Math.round(hit.ms / 1000) + ' s against the song\'s ' +
        Math.round((track.durationMs || 0) / 1000) + ' s, taken');
    }
  }

  if (!hit) {
    log('monochrome: ' + rows.length + ' row(s), none is this recording');
    return null;
  }
  log('monochrome: FLAC id ' + hit.id + (hit.byIsrc ? ' by ISRC' : ' by title and length'));
  return monoFile(hit, wide);
}

// ── Tidal via Rhythmax ─────────────────────────────────────────────────────────────────

var rhyToken = null;
var rhyTokenExp = 0;
var rhyDownUntil = 0;
var rhyDownStreak = 0;
var rhyRateLimitedUntil = 0;
var rhyHealthCheckedAt = 0;
var tidalCatToken = null;
var tidalCatTokenExp = 0;
var tidalApiBlockedUntil = 0;

function rhyMarkDown(waitOverrideMs, why) {
  var waitMs = waitOverrideMs;
  if (!waitMs && /\b50[234]\b/.test(String(why || ''))) waitMs = 60000;
  if (waitMs) {
    rhyDownUntil = now() + waitMs;
    log('rhythmax: ' + why + ', skipped for ' + Math.round(waitMs / 1000) + ' s');
  } else {
    rhyDownStreak++;
    if (rhyDownStreak < 3) {
      log('rhythmax: ' + why + ' (' + rhyDownStreak + '/3), keeping active');
      return;
    }
    var ms = rhyDownStreak >= 6 ? 60000 : 30000;
    rhyDownUntil = now() + ms;
    log('rhythmax: ' + why + ', skipped for ' + Math.round(ms / 1000) + ' s');
  }
}

function rhyCheckPoolHealth() {
  if (now() < rhyDownUntil) return false;
  if (rhyHealthCheckedAt && (now() - rhyHealthCheckedAt) < 180000) return true;
  if (left() < 3500) return true;
  noteReq(1);
  try {
    var hr = myspoti.http.get(RHYTHMAX + '/health', {
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 4500
    });
    rhyHealthCheckedAt = now();
    if (!hr) return true;
    var hj = jsonOf(hr);
    if (hj && typeof hj.active === 'number' && hj.active <= 0) {
      var total = typeof hj.accounts === 'number' ? hj.accounts : 0;
      rhyDownUntil = now() + 180000;
      log('rhythmax: no active accounts (0/' + total + '), skipped for 180 s');
      return false;
    }
    return true;
  } catch (e) {
    return true;
  }
}

function rhyGetToken(forceRefresh) {
  if (!forceRefresh && rhyToken && now() < rhyTokenExp) return rhyToken;
  if (left() < 3000) { log('rhythmax.token: out of time'); return null; }
  noteReq(1);
  try {
    var r = myspoti.http.get(RHYTHMAX + '/token', {
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 6000
    });
    if (!r) { callNetErrors++; rhyMarkDown(0, 'token unreachable'); return null; }
    if (typeof r.status === 'number') callAnswered = true;
    if (r.status === 429) { rhyMarkDown(30000, 'token rate-limited (429)'); return null; }
    if (r.status >= 500 || r.status < 200 || r.status > 299) {
      rhyMarkDown(0, 'token http ' + r.status);
      return null;
    }
    var j = jsonOf(r);
    if (!j || !j.access_token) { rhyMarkDown(0, 'token missing'); return null; }
    rhyToken = String(j.access_token);
    var sec = Math.max(30, (Number(j.expires_in) || 600) - 30);
    rhyTokenExp = now() + sec * 1000;
    return rhyToken;
  } catch (e) {
    var msg = String(e || '');
    if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) callQuotaHit = true;
    else { callNetErrors++; rhyMarkDown(0, 'token unreachable'); }
    log('rhythmax.token: ' + msg);
    return null;
  }
}

function tidalIdFromSongLink(resp) {
  if (!resp) return null;
  if ((resp.status === 301 || resp.status === 302) && resp.headers && resp.headers.location) {
    var loc = String(resp.headers.location);
    if (loc.indexOf('/') === 0) loc = SONGLINK + loc;
    if (loc.indexOf(SONGLINK + '/') === 0) {
      resp = get({
        what: 'songlink.redirect',
        url: loc,
        headers: { 'User-Agent': UA, 'Accept': 'text/html' },
        timeout: 6000
      });
    } else {
      return null;
    }
  }
  var txt = textOf(resp);
  if (!txt) return null;
  var m = txt.match(/tidal\.com\/(?:browse\/)?track\/(\d+)/i) || txt.match(/tidal\|song\|(\d+)/i);
  return m ? { id: m[1], byIsrc: false, via: 'song.link' } : null;
}

function tidalCatGetToken() {
  if (tidalCatToken && now() < tidalCatTokenExp) return tidalCatToken;
  var r = get({
    what: 'tidal.token',
    url: TIDAL_AUTH,
    headers: { 'User-Agent': UA, 'Accept': 'application/json' },
    timeout: 6000
  });
  var j = jsonOf(r);
  if (!j || !j.access_token) return null;
  tidalCatToken = String(j.access_token);
  var sec = Math.max(60, (Number(j.expires_in) || 3600) - 60);
  tidalCatTokenExp = now() + sec * 1000;
  return tidalCatToken;
}

function tidalRawGet(what, url, tok, timeoutMs) {
  if (left() < 3000) { log(what + ': out of time'); return null; }
  noteReq(1);
  try {
    var r = myspoti.http.get(url, {
      headers: { 'User-Agent': UA, 'Accept': 'application/json', 'Authorization': 'Bearer ' + tok },
      timeout: timeoutMs || 6000
    });
    if (!r) { callNetErrors++; log(what + ': no answer'); return null; }
    if (typeof r.status === 'number') callAnswered = true;
    if (r.status === 403) {
      tidalApiBlockedUntil = now() + 300000;
      log('tidal.api: blocked (403), skipped for 300 s');
      return null;
    }
    if (r.status === 401) {
      tidalCatToken = null;
      tidalCatTokenExp = 0;
      return null;
    }
    if (r.status === 429) {
      tidalApiBlockedUntil = now() + 60000;
      log('tidal.api: rate-limited (429)');
      return null;
    }
    if (r.status < 200 || r.status > 299) {
      log(what + ': http ' + r.status);
      return null;
    }
    return r;
  } catch (e) {
    var msg = String(e || '');
    if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) callQuotaHit = true;
    else callNetErrors++;
    log(what + ': ' + msg);
    return null;
  }
}

function tidalArtistNames(item) {
  var list = [];
  if (item && item.artist && item.artist.name) list.push(item.artist.name);
  if (item && Array.isArray(item.artists)) {
    for (var i = 0; i < item.artists.length; i++) {
      if (item.artists[i] && item.artists[i].name) list.push(item.artists[i].name);
    }
  }
  return list.join(', ');
}

function pickTidalItems(items, track, wantIsrc) {
  if (!items || !items.length) return [];
  var i, it, ms;
  var wantU = wantIsrc ? String(wantIsrc).toUpperCase() : '';
  var mine = artists(track.artist || '');
  var exactIsrc = [];
  var strictMeta = [];
  var wideHits = [];
  var seen = {};

  function pushHit(list, item, byIsrc, gap) {
    var id = String(item.id);
    if (seen[id]) return;
    seen[id] = true;
    list.push({
      gap: gap,
      hit: { id: id, byIsrc: !!byIsrc, via: byIsrc ? 'tidal ISRC' : 'tidal search' }
    });
  }

  if (wantU) {
    for (i = 0; i < items.length; i++) {
      it = items[i];
      if (!it || !it.id || it.streamReady === false) continue;
      ms = Number(it.duration || 0) * 1000;
      if (String(it.isrc || '').toUpperCase() === wantU && nearMs(ms, track.durationMs)) {
        pushHit(exactIsrc, it, true, Math.abs(ms - (track.durationMs || 0)));
      }
    }
  }
  for (i = 0; i < items.length; i++) {
    it = items[i];
    if (!it || !it.id || it.streamReady === false) continue;
    if (!titleOk(it.title, track.title, track.artist) || !requiredModifierOk(it.title, track.title)) continue;
    if (!sameArtist(mine, artists(tidalArtistNames(it)))) continue;
    ms = Number(it.duration || 0) * 1000;
    if (nearMs(ms, track.durationMs)) {
      pushHit(strictMeta, it, false, Math.abs(ms - (track.durationMs || 0)));
    }
  }
  for (i = 0; i < items.length; i++) {
    it = items[i];
    if (!it || !it.id || it.streamReady === false) continue;
    ms = Number(it.duration || 0) * 1000;
    if (!wideMs(ms, track.durationMs)) continue;
    var isrcOk = wantU && String(it.isrc || '').toUpperCase() === wantU;
    var metaOk = titleOk(it.title, track.title, track.artist) &&
      requiredModifierOk(it.title, track.title) &&
      sameArtist(mine, artists(tidalArtistNames(it)));
    if (!isrcOk && !metaOk) continue;
    pushHit(wideHits, it, isrcOk, Math.abs(ms - (track.durationMs || 0)));
  }
  wideHits.sort(function (a, b) { return a.gap - b.gap; });
  var out = [];
  var all = exactIsrc.concat(strictMeta, wideHits);
  for (i = 0; i < all.length && out.length < 3; i++) out.push(all[i].hit);
  return out;
}

function tidalFindViaApi(track, isrc) {
  if (now() < tidalApiBlockedUntil || left() < 6000) return [];
  var tok = tidalCatGetToken();
  if (!tok) return [];
  var r, j, hits = [], seen = {}, k;
  function appendHits(list) {
    for (k = 0; k < list.length && hits.length < 3; k++) {
      if (!seen[list[k].id]) { seen[list[k].id] = true; hits.push(list[k]); }
    }
  }
  if (isrc) {
    r = tidalRawGet('tidal.isrc',
      TIDAL_API + '/tracks?isrc=' + encodeURIComponent(isrc) + '&limit=5&offset=0&countryCode=US',
      tok, 6000);
    j = jsonOf(r);
    appendHits(pickTidalItems((j && j.items) || [], track, isrc));
    if (hits.length >= 3) return hits;
  }
  if (now() >= tidalApiBlockedUntil && left() >= 6000) {
    var q = coreTitle(track.title || '') +
      (track.artist ? ' ' + String(track.artist).split(',')[0].trim() : '');
    r = tidalRawGet('tidal.search',
      TIDAL_API + '/search/tracks?query=' + encodeURIComponent(q) + '&limit=10&offset=0&countryCode=US',
      tok, 6000);
    j = jsonOf(r);
    appendHits(pickTidalItems((j && j.items) || [], track, isrc));
  }
  return hits;
}

function rhythmaxFetchFlac(tidalHit, track) {
  if (!tidalHit || !tidalHit.id || now() < rhyDownUntil || left() < 5000) return null;
  var tok = rhyGetToken(false);
  if (!tok) return null;
  var url = RHYTHMAX + '/manifests?id=' + encodeURIComponent(tidalHit.id) + '&quality=LOSSLESS';

  function askUrl(targetUrl, authTok) {
    noteReq(1);
    return myspoti.http.get(targetUrl, {
      headers: { 'User-Agent': UA, 'Accept': 'application/json', 'Authorization': 'Bearer ' + authTok },
      timeout: 8000
    });
  }

  function runAsk() {
    var resp = askUrl(url, tok);
    if (resp && resp.status === 401) {
      tok = rhyGetToken(true);
      if (!tok) return null;
      resp = askUrl(url, tok);
    }
    var polls = 0;
    while (resp && resp.status === 202 && polls < 3 && left() >= 4500) {
      polls++;
      var qBody = jsonOf(resp);
      var statusUrl = (qBody && qBody.statusUrl) || (resp.headers && resp.headers.location) || '';
      statusUrl = String(statusUrl || '').trim();
      if (statusUrl.indexOf('/') === 0) statusUrl = RHYTHMAX + statusUrl;
      if (!statusUrl || statusUrl.indexOf('https://') !== 0) break;
      var retrySec = qBody && qBody.retryAfter ? Number(qBody.retryAfter) : 1;
      var waitMs = Math.max(1000, Math.min(2000, Math.round(retrySec * 1000)));
      if (myspoti.util && typeof myspoti.util.sleep === 'function') myspoti.util.sleep(waitMs);
      noteReq(1);
      resp = myspoti.http.get(statusUrl, {
        headers: { 'User-Agent': UA, 'Accept': 'application/json', 'Authorization': 'Bearer ' + tok },
        timeout: 6000
      });
    }
    return resp;
  }

  var r;
  try {
    r = runAsk();
    if (r && r.status >= 500 && r.status !== 502 && r.status !== 503 && r.status !== 504 && left() >= 5000) {
      if (myspoti.util && typeof myspoti.util.sleep === 'function') myspoti.util.sleep(500);
      r = runAsk();
    }
  } catch (e) {
    var msg = String(e || '');
    if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) callQuotaHit = true;
    else { callNetErrors++; rhyMarkDown(0, 'timeout/error'); }
    log('rhythmax: ' + msg);
    return null;
  }

  if (!r) { callNetErrors++; rhyMarkDown(0, 'no answer'); return null; }
  if (typeof r.status === 'number') callAnswered = true;
  var rText = textOf(r);
  if (r.status === 429 || (r.status >= 400 && rText.indexOf('429') >= 0)) {
    rhyRateLimitedUntil = now() + 30000;
    rhyMarkDown(30000, 'rate-limited (429)');
    return { _rateLimited: true };
  }
  if (r.status >= 500) {
    rhyMarkDown(0, 'http ' + r.status);
    return null;
  }
  if (r.status < 200 || r.status > 299) {
    log('rhythmax: http ' + r.status);
    return null;
  }

  rhyDownStreak = 0;
  rhyDownUntil = 0;
  rhyRateLimitedUntil = 0;

  var j = jsonOf(r);
  var data = j && j.data;
  if (data && data.data) data = data.data;
  var attr = data && data.attributes;
  if (!attr || !attr.uri) {
    log('rhythmax: missing manifest uri');
    return null;
  }
  if (attr.trackPresentation && String(attr.trackPresentation).toUpperCase() !== 'FULL') {
    log('rhythmax: preview only (' + attr.trackPresentation + '), skipped');
    return null;
  }
  var fmts = Array.isArray(attr.formats) ? attr.formats : [];
  var hasFlac = false;
  for (var fi = 0; fi < fmts.length; fi++) {
    if (String(fmts[fi] || '').toUpperCase().indexOf('FLAC') >= 0) { hasFlac = true; break; }
  }
  if (!hasFlac) {
    log('rhythmax: non-FLAC format (' + fmts.join(',') + '), skipped');
    return null;
  }
  var mpdUrl = String(attr.uri);
  if (mpdUrl.indexOf('https://') !== 0) {
    log('rhythmax: invalid manifest url scheme');
    return null;
  }

  var mpdResp = get({
    what: 'rhythmax.mpd',
    url: mpdUrl,
    headers: { 'User-Agent': UA },
    timeout: 7000
  });
  var mpdXml = textOf(mpdResp);
  if (!mpdXml || mpdXml.indexOf('<MPD') < 0 || !/codecs="flac"/i.test(mpdXml) ||
      mpdXml.indexOf('SegmentTimeline') < 0 || mpdXml.indexOf('initialization="') < 0 ||
      mpdXml.indexOf('media="') < 0) {
    log('rhythmax: MPD does not carry DASH FLAC segments, skipped');
    return null;
  }

  var srMatch = mpdXml.match(/audioSamplingRate="(\d+)"/);
  var bdMatch = mpdXml.match(/Representation[^>]+id="FLAC,\d+,(\d+)"/i);
  var sampleRate = srMatch ? Number(srMatch[1]) : 44100;
  var bitDepth = bdMatch ? Number(bdMatch[1]) : 16;
  if (!(myspoti.util && typeof myspoti.util.base64Encode === 'function')) {
    log('rhythmax: util.base64Encode unavailable on this host');
    return null;
  }
  var manifest = myspoti.util.base64Encode(mpdXml);
  log('rhythmax: Tidal FLAC ' + bitDepth + '-bit/' + sampleRate + ' Hz (id ' + tidalHit.id + ', ' + tidalHit.via + ')');
  return {
    format: 'dash-flac',
    manifest: manifest,
    headers: { 'User-Agent': UA },
    bitDepth: bitDepth,
    sampleRate: sampleRate,
    provider: 'Tidal (Rhythmax)',
    isrcMatched: !!tidalHit.byIsrc
  };
}

// ── Qobuz (qbz-api.fly.dev) ────────────────────────────────────────────────────────────

function qobuzArtistNames(item) {
  var list = [];
  if (item && item.performer && item.performer.name) list.push(item.performer.name);
  if (item && item.artist && item.artist.name) list.push(item.artist.name);
  if (item && item.album && item.album.artist && item.album.artist.name) list.push(item.album.artist.name);
  return list.join(', ');
}

function strictArtistEnabled() {
  try {
    return !(myspoti.settings && typeof myspoti.settings.get === 'function' && myspoti.settings.get('strict_artist') === false);
  } catch (e) {
    return true;
  }
}

function pickQobuzItems(items, track, wantIsrc) {
  if (!items || !items.length) return [];
  var wantU = wantIsrc ? String(wantIsrc).toUpperCase() : '';
  var mine = artists(track.artist || '');
  var strict = strictArtistEnabled();
  var exactIsrc = [];
  var strictMeta = [];
  var wideHits = [];
  var seen = {};

  function pushHit(list, item, byIsrc, gap) {
    var id = String(item.id);
    if (seen[id]) return;
    seen[id] = true;
    list.push({
      gap: gap,
      hit: {
        id: id,
        byIsrc: !!byIsrc,
        duration: Number(item.duration || 0),
        via: byIsrc ? 'qobuz ISRC' : 'qobuz search'
      }
    });
  }

  var i, it, ms;
  if (wantU) {
    for (i = 0; i < items.length; i++) {
      it = items[i];
      if (!it || !it.id || it.streamable === false) continue;
      ms = Number(it.duration || 0) * 1000;
      if (String(it.isrc || '').toUpperCase() === wantU && nearMs(ms, track.durationMs)) {
        pushHit(exactIsrc, it, true, Math.abs(ms - (track.durationMs || 0)));
      }
    }
  }
  for (i = 0; i < items.length; i++) {
    it = items[i];
    if (!it || !it.id || it.streamable === false) continue;
    if (!titleOk(it.title, track.title, track.artist) || !requiredModifierOk(it.title, track.title)) continue;
    if (strict && !sameArtist(mine, artists(qobuzArtistNames(it)))) continue;
    ms = Number(it.duration || 0) * 1000;
    if (nearMs(ms, track.durationMs)) {
      pushHit(strictMeta, it, false, Math.abs(ms - (track.durationMs || 0)));
    }
  }
  for (i = 0; i < items.length; i++) {
    it = items[i];
    if (!it || !it.id || it.streamable === false) continue;
    ms = Number(it.duration || 0) * 1000;
    if (!wideMs(ms, track.durationMs)) continue;
    var isrcOk = wantU && String(it.isrc || '').toUpperCase() === wantU;
    var metaOk = titleOk(it.title, track.title, track.artist) &&
      requiredModifierOk(it.title, track.title) &&
      (!strict || sameArtist(mine, artists(qobuzArtistNames(it))));
    if (!isrcOk && !metaOk) continue;
    pushHit(wideHits, it, isrcOk, Math.abs(ms - (track.durationMs || 0)));
  }
  wideHits.sort(function (a, b) { return a.gap - b.gap; });
  var out = [];
  var all = exactIsrc.concat(strictMeta, wideHits);
  for (i = 0; i < all.length && out.length < 3; i++) out.push(all[i].hit);
  return out;
}

function qobuzParseSampleRate(body) {
  var rawSr = Number((body && (body.sampling_rate || body.sample_rate)) || 0);
  if (rawSr > 0) return rawSr < 1000 ? Math.round(rawSr * 1000) : Math.round(rawSr);
  return 44100;
}

function qobuzFetchFlac(track, isrc, want) {
  if (now() < qobuzDownUntil || now() < qobuzRateLimitedUntil || left() < 4500) return null;
  var candidates = [];
  var seen = {};
  function appendCand(c) {
    if (!c || !c.id || seen[String(c.id)]) return;
    seen[String(c.id)] = true;
    candidates.push(c);
  }

  if (isrc) {
    var ir = get({
      what: 'qobuz.isrc',
      url: QOBUZ_API + '/qobuz/tracks/find-by-isrc/' + encodeURIComponent(isrc),
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 5000
    });
    var ij = jsonOf(ir);
    var iTrack = (ij && ij.id) ? ij : (ij && ij.track && ij.track.id ? ij.track : null);
    if (iTrack && iTrack.id && iTrack.streamable !== false) {
      var ims = Number(iTrack.duration || 0) * 1000;
      if (wideMs(ims, track.durationMs)) {
        appendCand({ id: String(iTrack.id), byIsrc: true, duration: Number(iTrack.duration || 0), via: 'qobuz ISRC' });
      }
    }
  }

  if (!candidates.length && now() >= qobuzDownUntil && now() >= qobuzRateLimitedUntil && left() >= 4500) {
    var leadArtist = track.artist ? String(track.artist).split(',')[0].trim() : '';
    var q = coreTitle(track.title || '') + (leadArtist ? ' ' + leadArtist : '');
    var sr = get({
      what: 'qobuz.search',
      url: QOBUZ_API + '/qobuz/search/tracks?q=' + encodeURIComponent(q) + '&limit=10',
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 6000
    });
    var sj = jsonOf(sr);
    var items = (sj && sj.tracks && Array.isArray(sj.tracks.items)) ? sj.tracks.items : [];
    var picked = pickQobuzItems(items, track, isrc);
    for (var pi = 0; pi < picked.length; pi++) appendCand(picked[pi]);
  }

  if (!candidates.length) return null;

  var primaryFmt = want === 'hi-res' ? '27' : '6';
  for (var ci = 0; ci < candidates.length && ci < 2 && left() >= 4000 && now() >= qobuzDownUntil && now() >= qobuzRateLimitedUntil; ci++) {
    var cand = candidates[ci];
    var fr = get({
      what: 'qobuz.file',
      url: QOBUZ_API + '/qobuz/tracks/' + encodeURIComponent(cand.id) + '/file-url?format_id=' + primaryFmt,
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 7000
    });
    var body = jsonOf(fr);
    if ((!body || !body.url) && primaryFmt === '27' && left() >= 4000 && now() >= qobuzDownUntil && now() >= qobuzRateLimitedUntil) {
      fr = get({
        what: 'qobuz.file',
        url: QOBUZ_API + '/qobuz/tracks/' + encodeURIComponent(cand.id) + '/file-url?format_id=6',
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: 7000
      });
      body = jsonOf(fr);
    }
    if (body && body.url && /^https:\/\/[a-z0-9.-]+(?:\/|$)/i.test(String(body.url))) {
      var bitDepth = Number(body.bit_depth || 16);
      var sampleRate = qobuzParseSampleRate(body);
      var durMs = Math.round(Number(body.duration || cand.duration || 0) * 1000);
      log('qobuz: FLAC ' + bitDepth + '-bit/' + sampleRate + ' Hz (id ' + cand.id + ', ' + cand.via + ')');
      return {
        url: String(body.url),
        format: 'flac',
        headers: { 'User-Agent': UA },
        bitDepth: bitDepth,
        sampleRate: sampleRate,
        durationMs: durMs > 0 ? durMs : undefined,
        provider: 'Qobuz',
        isrcMatched: !!cand.byIsrc
      };
    }
  }
  return null;
}

// ── Auto-updating Tidal HiFi Mirrors (tidal-uptime) ───────────────────────────────────

var uptimeCheckedAt = 0;
var uptimeStreaming = [];
var uptimeMirrorDown = {};

function isAllowedUptimeHost(url) {
  var m = /^https:\/\/([a-z0-9.-]+)(?:\/|$)/i.exec(String(url || '').trim());
  if (!m) return false;
  var host = m[1].toLowerCase();
  for (var i = 0; i < ALLOWED_UPTIME_SUFFIXES.length; i++) {
    var suf = ALLOWED_UPTIME_SUFFIXES[i];
    if (host === suf.slice(1) || host.slice(-suf.length) === suf) return true;
  }
  return false;
}

function tidalUptimeList() {
  if (uptimeCheckedAt && (now() - uptimeCheckedAt) < 900000) return uptimeStreaming;
  if (left() < 4000) return uptimeStreaming;
  var r = get({
    what: 'tidal_uptime.list',
    url: TIDAL_UPTIME,
    headers: { 'User-Agent': UA, 'Accept': 'application/json' },
    timeout: 4000
  });
  var j = jsonOf(r);
  if (j) {
    uptimeCheckedAt = now();
    var raw = Array.isArray(j.streaming) ? j.streaming : [];
    var filtered = [];
    for (var i = 0; i < raw.length; i++) {
      var u = typeof raw[i] === 'string' ? raw[i] : (raw[i] && raw[i].url ? String(raw[i].url) : '');
      u = u.replace(/\/+$/, '');
      if (isAllowedUptimeHost(u) && filtered.indexOf(u) < 0) filtered.push(u);
    }
    uptimeStreaming = filtered;
    log('tidal-uptime: ' + uptimeStreaming.length + ' live mirror(s)');
  }
  return uptimeStreaming;
}

function tidalUptimeFetchFlac(track, isrc, want) {
  if (left() < 5000) return null;
  var list = tidalUptimeList();
  var tNow = now();
  var activeMirror = null;
  for (var mi = 0; mi < list.length; mi++) {
    var candidateMirror = list[mi];
    if (tNow >= (uptimeMirrorDown[candidateMirror] || 0)) {
      activeMirror = candidateMirror;
      break;
    }
  }
  if (!activeMirror || left() < 5000) return null;

  var leadArtist = track.artist ? String(track.artist).split(',')[0].trim() : '';
  var q = coreTitle(track.title || '') + (leadArtist ? ' ' + leadArtist : '');
  var sr = get({
    what: 'hifi.search',
    url: activeMirror + '/search/?s=' + encodeURIComponent(q),
    headers: { 'User-Agent': UA, 'Accept': 'application/json' },
    timeout: 5000
  });
  var sj = jsonOf(sr);
  if (!sj) {
    uptimeMirrorDown[activeMirror] = now() + 60000;
    return null;
  }
  var items = (sj.data && Array.isArray(sj.data.items)) ? sj.data.items : (Array.isArray(sj.items) ? sj.items : []);
  var hits = pickTidalItems(items, track, isrc);
  if (!hits.length) return null;

  var qPref = want === 'hi-res' ? 'HI_RES_LOSSLESS' : 'LOSSLESS';
  for (var hi = 0; hi < hits.length && hi < 2 && left() >= 4000; hi++) {
    var hit = hits[hi];
    var tr = get({
      what: 'hifi.track',
      url: activeMirror + '/track/?id=' + encodeURIComponent(hit.id) + '&quality=' + qPref,
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 5000
    });
    var tj = jsonOf(tr);
    var d = (tj && tj.data) ? tj.data : tj;
    if ((!d || !d.manifest) && qPref === 'HI_RES_LOSSLESS' && left() >= 4000) {
      tr = get({
        what: 'hifi.track',
        url: activeMirror + '/track/?id=' + encodeURIComponent(hit.id) + '&quality=LOSSLESS',
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: 5000
      });
      tj = jsonOf(tr);
      d = (tj && tj.data) ? tj.data : tj;
    }
    if (!d || !d.manifest) {
      if (!tr) { uptimeMirrorDown[activeMirror] = now() + 60000; break; }
      continue;
    }
    var rawManifest = String(d.manifest || '');
    var decoded = '';
    if (myspoti.util && typeof myspoti.util.base64Decode === 'function') {
      try { decoded = myspoti.util.base64Decode(rawManifest); } catch (e) { decoded = ''; }
    }
    var bitDepth = Number(d.bitDepth || 16);
    var sampleRate = Number(d.sampleRate || 44100);
    if (d.manifestMimeType === 'application/vnd.tidal.bts' || (decoded && decoded.charAt(0) === '{')) {
      try {
        var bts = JSON.parse(decoded);
        if (bts && Array.isArray(bts.urls) && bts.urls[0] && /^https:\/\//i.test(String(bts.urls[0]))) {
          log('tidal-hifi: FLAC ' + bitDepth + '-bit/' + sampleRate + ' Hz (' + activeMirror + ')');
          return {
            url: String(bts.urls[0]),
            format: 'flac',
            headers: { 'User-Agent': UA },
            bitDepth: bitDepth,
            sampleRate: sampleRate,
            provider: 'Tidal (HiFi)',
            isrcMatched: !!hit.byIsrc
          };
        }
      } catch (e2) { /* ignore malformed bts json */ }
    } else if (d.manifestMimeType === 'application/dash+xml' || decoded.indexOf('<MPD') >= 0) {
      if (decoded.indexOf('<MPD') >= 0 && /codecs="flac"/i.test(decoded)) {
        log('tidal-hifi: DASH-FLAC ' + bitDepth + '-bit/' + sampleRate + ' Hz (' + activeMirror + ')');
        return {
          format: 'dash-flac',
          manifest: rawManifest,
          headers: { 'User-Agent': UA },
          bitDepth: bitDepth,
          sampleRate: sampleRate,
          provider: 'Tidal (HiFi)',
          isrcMatched: !!hit.byIsrc
        };
      }
    }
  }
  return null;
}

// ── YouTube Music ──────────────────────────────────────────────────────────────────────

var YT_CLIENT = {
  clientName: 'VISIONOS', clientVersion: '1.02', deviceMake: 'Apple',
  deviceModel: 'RealityDevice17,1', osName: 'visionOS', osVersion: '26.5.23O471',
  platform: 'MOBILE', hl: 'en', gl: 'US', utcOffsetMinutes: 0
};

/**
 * The visitor id. Measured: without it the player answers LOGIN_REQUIRED and hands out no audio;
 * with it, a full set of formats. Any youtubei answer carries one in `responseContext`, so it is
 * read from the search this call already makes — no extra request.
 */
var visitor = null;
var visitorAt = 0;
var visitorRefreshedThisCall = false;
function visitorFrom(text, force) {
  if (visitor && !force && (now() - visitorAt) < 1800000) return visitor;
  var s = String(text || '');
  var marker = '"visitorData":"';
  var at = s.indexOf(marker);
  if (at < 0) return visitor;
  var start = at + marker.length;
  var end = s.indexOf('"', start);
  if (end > start) {
    visitor = s.substring(start, end);
    visitorAt = now();
  }
  return visitor;
}

function visitorAsk(force) {
  if (visitor && !force) return visitor;
  if (force) {
    visitor = null;
    visitorAt = 0;
  }
  var r = get({
    what: 'youtube.visitor', method: 'POST',
    url: MUSIC + '/youtubei/v1/visitor_id?prettyPrint=false',
    headers: ytHeaders(),
    body: { context: { client: YT_CLIENT } },
    timeout: 9000
  });
  visitorFrom(textOf(r), true);
  if (!visitor) log('youtube: no visitor id, the player will refuse');
  return visitor;
}

function ytHeaders() {
  return {
    'User-Agent': UA,
    'Accept-Language': 'en-US,en;q=0.9',
    'Origin': MUSIC,
    'X-Goog-Api-Format-Version': '2'
  };
}

function ytClient() {
  var c = {};
  for (var k in YT_CLIENT) c[k] = YT_CLIENT[k];
  if (visitor) c.visitorData = visitor;
  return c;
}

/**
 * The official song rows of a search answer, in order.
 *
 * Plain scanning on purpose: the previous version used one regular expression with a bounded lazy
 * repetition, which Node answers and the phone's engine does not. Every song came back empty there
 * while the same query worked on the server.
 */
function ytIds(text, keepOrder) {
  var items = [];
  if (!text) return items;

  var songs = [], others = [], seen = {};
  var marker = '"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"';
  var at = 0;
  while (songs.length + others.length < 40) {
    var v = text.indexOf('"videoId":"', at);
    if (v < 0) break;
    var start = v + 11;
    var end = text.indexOf('"', start);
    if (end < 0) break;
    var id = text.substring(start, end);
    at = end;
    if (id.length !== 11 || seen[id]) continue;
    seen[id] = true;
    var next = text.indexOf('"videoId":"', end);
    var atv = text.indexOf(marker, end);
    var isSong = atv >= 0 && (next < 0 || atv < next);
    if (keepOrder) {
      items.push({ id: id, isSong: isSong });
      if (items.length >= 8) break;
    } else {
      var list = isSong ? songs : others;
      list.push({ id: id, isSong: isSong });
      if (songs.length >= 6) break;
    }
  }

  if (keepOrder) return items;
  for (var i = 0; i < songs.length; i++) items.push(songs[i]);
  for (var j = 0; j < others.length && items.length < 8; j++) items.push(others[j]);
  return items;
}

/** One player answer: { id, ms, format } or null. */
function ytPlayer(id, canRefreshVisitor) {
  var r = get({
    what: 'youtube.player', method: 'POST',
    url: MUSIC + '/youtubei/v1/player?prettyPrint=false&id=' + id,
    headers: ytHeaders(),
    body: { context: { client: ytClient() }, videoId: id, contentCheckOk: true, racyCheckOk: true },
    timeout: 12000
  });
  var j = jsonOf(r);
  if (!j) return null;
  if (!j.streamingData) {
    var why = (j.playabilityStatus && j.playabilityStatus.status) || 'no streaming data';
    log('youtube: ' + id + ' ' + why);
    if (canRefreshVisitor !== false && !visitorRefreshedThisCall &&
        (why === 'LOGIN_REQUIRED' || why === 'ERROR') && left() >= 4500) {
      visitorRefreshedThisCall = true;
      log('youtube: refreshing visitorData and retrying ' + id);
      if (visitorAsk(true)) return ytPlayer(id, false);
    }
    return null;
  }
  var formats = j.streamingData.adaptiveFormats || [];
  var best = null;
  for (var i = 0; i < formats.length; i++) {
    var f = formats[i];
    if (!f || !f.url) continue;
    // Audio-only MP4 (AAC). An Opus/WebM stream is skipped: the app's checks read a FLAC or an MP4
    // track, and offering something it cannot open costs a step for nothing.
    if (String(f.mimeType || '').indexOf('audio/mp4') !== 0) continue;
    if (!best || (f.bitrate || 0) > (best.bitrate || 0)) best = f;
  }
  if (!best) {
    log('youtube: ' + id + ' has ' + formats.length + ' format(s), no AAC audio');
    return null;
  }
  return {
    id: id,
    title: (j.videoDetails && j.videoDetails.title) || '',
    author: (j.videoDetails && j.videoDetails.author) || '',
    ms: ((j.videoDetails || {}).lengthSeconds || 0) * 1000,
    format: best
  };
}

function stripTopic(author) {
  return String(author || '').replace(/\s*-\s*topic\s*$/i, '').trim();
}

function ytMetaMatch(played, track, isSong) {
  if (titleForbidden(played.title, track.title)) return 0;
  if (!requiredModifierOk(played.title, track.title)) return 0;
  var wantTitle = coreTitle(track.title || '');
  var tOk = !played.title || !wantTitle || titleOk(played.title, track.title, track.artist);
  var wantArtist = track.artist || '';
  var aOk = true;
  if (played.author && wantArtist) {
    var mine = artists(wantArtist);
    var theirs = artists(stripTopic(played.author));
    var titleLow = norm(played.title || '');
    var artistInTitle = false;
    for (var i = 0; i < mine.length; i++) {
      if (mine[i].length > 2 && titleLow.indexOf(mine[i]) >= 0) { artistInTitle = true; break; }
    }
    aOk = artistInTitle || sameArtist(mine, theirs);
  }
  if (tOk && aOk) return 3;

  var scriptDiffTitle = hasNonLatin(track.title) !== hasNonLatin(played.title);
  var scriptDiffArtist = hasNonLatin(track.artist) !== hasNonLatin(played.author);
  if (isSong && (scriptDiffTitle || scriptDiffArtist)) {
    if (!scriptDiffTitle && tOk) return 2;
    if (scriptDiffTitle && played.ms && nearMs(played.ms, track.durationMs)) return 2;
  }

  var baseLen = norm(coreNoFeat(track.title || '')).length;
  if (tOk && baseLen >= 5) return 1;
  return 0;
}

function ytFile(found, wide, tier) {
  return {
    url: found.format.url,
    format: 'm4a',
    headers: { 'User-Agent': UA },
    bitDepth: 16, sampleRate: 48000,
    bitrate: found.format.bitrate ? Number(found.format.bitrate) : null,
    durationMs: found.ms ? Number(found.ms) : null,
    sizeHint: found.format.contentLength ? Number(found.format.contentLength) : null,
    provider: wide ? 'YouTube (other cut)' : 'YouTube Music',
    isrcMatched: false,
    _id: found.id,
    _tier: tier,
    _near: !wide
  };
}

/** The song's audio candidate(s) from the search answer already in hand. */
function ytFromAnswer(answer, track, keepOrder, maxTry) {
  if (!answer) { log('youtube: no search answer'); return []; }
  var text = textOf(answer);
  visitorFrom(text);
  var ids = ytIds(text, keepOrder);
  if (!ids.length) {
    log('youtube: no song row in the answer (' + text.length + ' bytes, ' +
      (text.length ? 'starts "' + text.substring(0, 40).replace(/\s+/g, ' ') + '"' : 'empty') + ')');
    return [];
  }
  if (!visitor) visitorAsk();

  var cands = [], i;
  var limit = maxTry || 4;
  for (i = 0; i < ids.length && i < limit; i++) {
    var cand = ids[i];
    var played = ytPlayer(cand.id);
    if (!played) continue;
    var tier = ytMetaMatch(played, track, cand.isSong);
    if (!tier) {
      log('youtube: ' + cand.id + ' "' + played.title + '" by "' + played.author + '" is another song, skipped');
      continue;
    }
    var near = !played.ms || nearMs(played.ms, track.durationMs);
    if (tier === 3 && near) {
      log('youtube: AAC ' + Math.round((played.format.bitrate || 0) / 1000) + ' kbps');
      return [ytFile(played, false, tier)];
    }
    var wide = wideMs(played.ms, track.durationMs);
    if (!wide && !near) {
      log('youtube: ' + cand.id + ' is ' + Math.round(played.ms / 1000) + ' s, not ' +
        Math.round((track.durationMs || 0) / 1000) + ' s');
      continue;
    }
    if (tier === 2 && (!played.ms || !near)) continue;
    if (tier === 1 && played.ms && track.durationMs && played.ms < track.durationMs - 6000) continue;
    var gap = Math.abs((played.ms || 0) - (track.durationMs || 0));
    var rank = tier * 10 + (near ? 1 : 0);
    cands.push({ found: played, rank: rank, gap: gap, near: near, tier: tier });
  }
  if (cands.length) {
    cands.sort(function (a, b) {
      if (b.rank !== a.rank) return b.rank - a.rank;
      return a.gap - b.gap;
    });
    if (!cands[0].near) {
      log('youtube: closest cut is ' + Math.round(cands[0].found.ms / 1000) + ' s against the song\'s ' +
        Math.round((track.durationMs || 0) / 1000) + ' s, taken');
    }
    log('youtube: AAC ' + Math.round((cands[0].found.format.bitrate || 0) / 1000) + ' kbps');
    var out = [];
    for (var j = 0; j < cands.length && j < 2; j++) {
      out.push(ytFile(cands[j].found, !cands[j].near, cands[j].tier));
    }
    return out;
  }
  log('youtube: no cut of this song');
  return [];
}

// ── Ranking: two settings, two ladders ─────────────────────────────────────────────────

/**
 * FLAC ("hi-res", "cd", "flac") wants the best master: 24 bit before 16 bit, then any lossy copy,
 * whose rate still decides which one, so a 320 beats a 256 instead of tying with it.
 *
 * 96–320 ("small", "lossy", "aac320") wants the best rate inside the range, continuous so that
 * 320 > 256 > 192 > 128 > 96 with no ties. A FLAC is last here: this setting did not ask for 30 MB
 * a song, and it only wins when no lossy copy of the song exists at all.
 */
function score(file, want) {
  var lossless = file.format === 'flac' || file.format === 'dash-flac';
  var depth = file.bitDepth || 16;
  var kbps = Number(file.bitrate || 0) / 1000;
  var lossyWanted = (want === 'small' || want === 'lossy' || want === 'aac320');
  var base;

  if (lossyWanted) {
    if (lossless) base = 50;
    else if (kbps) {
      var r = Math.max(96, Math.min(320, kbps));
      base = 60 + (r - 96) * (40 / 224);
    } else base = 70;
  } else {
    base = lossless ? (depth >= 24 ? 100 : 92)
                    : 45 + Math.max(0, Math.min(320, kbps || 0)) * (17 / 320);
  }
  if (file.isrcMatched) base += 2;
  return base;
}

// ── The answer ─────────────────────────────────────────────────────────────────────────

function parseYtmVideoId(track) {
  var id = String((track && track.id) || '').trim();
  if (id.indexOf('ytm:') === 0) return id.slice(4).split('|')[0].trim();
  if (id.indexOf('ytm_') === 0) return id.slice(4).split('|')[0].trim();
  if (id.indexOf('ytmusic:track:') === 0) return id.slice(14).split('|')[0].trim();
  var uri = String((track && track.uri) || '').trim();
  if (uri.indexOf('ytmusic:track:') === 0) return uri.slice(14).split('|')[0].trim();
  return '';
}

function files(track, opts) {
  opts = opts || {};
  var isAudio = opts.mode === 'audio';
  var skipMono = !!opts.skipMono;
  var skipQobuz = !!opts.skipQobuz;
  activeBudgetMs = isAudio ? AUDIO_BUDGET_MS : BUDGET_MS;
  startedAt = now();
  callQuotaHit = false;
  callNetErrors = 0;
  callAnswered = false;
  monoFailedThisCall = false;
  visitorRefreshedThisCall = false;
  pruneReqs();
  if (reqTimes.length >= 108) {
    var waitMs = Math.max(5000, 61000 - (now() - reqTimes[0]));
    log('pacing: ' + reqTimes.length + ' req/min, waiting ' + Math.round(waitMs / 1000) + ' s');
    return { outcome: 'rate-limited', retryAfterMs: waitMs, detail: 'pacing HTTP quota' };
  }

  var want = String((track && track.quality) || 'cd');
  var lossyWanted = (want === 'small' || want === 'lossy' || want === 'aac320');
  var qobuzAvail = !skipQobuz && !lossyWanted && now() >= qobuzDownUntil && now() >= qobuzRateLimitedUntil;
  var qobuzCool = now() < qobuzDownUntil || now() < qobuzRateLimitedUntil;
  var monoAvail = !skipMono && now() >= monoBlockedUntil && now() >= monoDownUntil;
  var monoCool = now() < monoBlockedUntil || now() < monoDownUntil;
  if (!isAudio && !lossyWanted && !qobuzAvail && now() < rhyRateLimitedUntil && monoCool) {
    var rhyWait = Math.max(5000, rhyRateLimitedUntil - now());
    log('tidal (rhythmax): cooling down, waiting ' + Math.round(rhyWait / 1000) + ' s before FLAC');
    return { outcome: 'rate-limited', retryAfterMs: rhyWait, detail: 'Tidal (Rhythmax) rate-limited (429)' };
  }
  if (!isAudio && !lossyWanted && !qobuzAvail && now() < monoBlockedUntil && now() < rhyDownUntil) {
    var monoWait = Math.max(5000, Math.min(monoBlockedUntil - now(), rhyDownUntil - now()));
    log('monochrome: cooling down, waiting ' + Math.round(monoWait / 1000) + ' s before FLAC');
    return { outcome: 'rate-limited', retryAfterMs: monoWait, detail: 'Monochrome rate-limited (429)' };
  }
  if (!isAudio && !lossyWanted && now() < qobuzRateLimitedUntil && monoCool && now() < rhyDownUntil && !tidalUptimeList().length) {
    var qWait = Math.max(5000, qobuzRateLimitedUntil - now());
    log('qobuz: cooling down, waiting ' + Math.round(qWait / 1000) + ' s before FLAC');
    return { outcome: 'rate-limited', retryAfterMs: qWait, detail: 'Qobuz rate-limited (429)' };
  }
  var isrc = String((track && track.isrc) || '').trim();
  var ytmVideoId = parseYtmVideoId(track);
  var artistStr = (track && track.artist)
    ? String(track.artist)
    : ((track && Array.isArray(track.artists) && track.artists.length) ? track.artists.join(', ') : '');
  var normTrack = Object.assign({}, track || {}, { artist: artistStr });
  var needIsrc = !isrc && now() >= deezerDownUntil && (qobuzAvail || monoAvail || (!lossyWanted && now() >= rhyDownUntil));
  var needVisitor = !visitor || (now() - visitorAt) >= 1800000;

  // One round: Deezer ISRC (only when Spotify lacked one and a FLAC source can use it),
  // YouTube search (or visitor_id for direct ytm:<videoId>), and Monochrome search.
  // Dead song.link HTML scraping removed: song.link no longer serves Tidal links in static HTML.
  var round = [
    needIsrc ? { what: 'deezer.find',
      url: DEEZER_API + '/search?q=' +
        encodeURIComponent(coreTitle(normTrack.title || '') + ' ' + artistStr) + '&limit=25',
      timeout: 3500 } : null,
    ytmVideoId
      ? (needVisitor ? { what: 'youtube.visitor', method: 'POST',
          url: MUSIC + '/youtubei/v1/visitor_id?prettyPrint=false',
          headers: ytHeaders(),
          body: { context: { client: YT_CLIENT } },
          timeout: isAudio ? 5000 : 7000 } : null)
      : { what: 'youtube.search', method: 'POST',
          url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
          headers: ytHeaders(),
          body: {
            context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
            query: coreTitle(normTrack.title || '') +
              (artistStr ? ' ' + artistStr.split(',')[0] : ''),
            // Plain base64: this travels inside a JSON body, where a percent-encoded value is a
            // different string. That is what the phone choked on while the server accepted it.
            params: 'EgWKAQIIAWoKEAkQChAFEAMQBA=='
          },
          timeout: isAudio ? 7000 : 12000 },
    (monoAvail && (!isAudio || !qobuzAvail)) ? {
      what: 'mono.find',
      url: MONO + '/search/tracks?q=' + encodeURIComponent(coreTitle(normTrack.title || '')) + '&limit=25',
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: isAudio ? 5000 : 7000 } : null,
    null
  ];
  var answers = getAll(round);

  // The visitor id travels in the search or visitor_id answer; the player is useless without it.
  if (answers[1]) visitorFrom(textOf(answers[1]));

  // The ISRC: the page's own, else Deezer's. It is what proves a recording.
  if (!isrc && answers[0]) {
    var dz = jsonOf(answers[0]);
    var rows = (dz && dz.data) || [];
    var lead = artists(artistStr);
    for (var i = 0; i < rows.length && !isrc; i++) {
      var row = rows[i];
      if (!row || !row.id || !row.isrc) continue;
      if (!titleOk(row.title, normTrack.title, normTrack.artist)) continue;
      if (!sameArtist(lead, artists((row.artist && row.artist.name) || ''))) continue;
      if (!nearMs(msFrom(row), normTrack.durationMs)) continue;
      isrc = String(row.isrc);
    }
  }

  var out = [];
  var titleQuery = coreTitle(normTrack.title || '');
  var leadArtist = artistStr ? artistStr.split(',')[0].trim() : '';

  // Priority 1 FLAC: Qobuz (24-bit/16-bit FLAC via ISRC or title search)
  if (qobuzAvail && left() >= 4500) {
    var qobuzHit = qobuzFetchFlac(normTrack, isrc, want);
    if (qobuzHit) out.push(qobuzHit);
  }

  // Priority 2 FLAC: Monochrome (skipped in audio-source mode if Qobuz already answered)
  var mono = null;
  if (monoAvail && (!isAudio || !out.length)) {
    var monoBody = jsonOf(answers[2]);
    if (!monoBody && answers[2] == null && now() >= monoBlockedUntil && now() >= monoDownUntil && !monoFailedThisCall && left() >= 5000) {
      var directMono = get({
        what: 'mono.find',
        url: MONO + '/search/tracks?q=' + encodeURIComponent(titleQuery) + '&limit=25',
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: isAudio ? 5000 : 7000
      });
      monoBody = jsonOf(directMono);
    }
    mono = monoFromRows((monoBody && monoBody.tracks) || [], normTrack, isrc);
    if (!mono && now() >= monoBlockedUntil && now() >= monoDownUntil && !monoFailedThisCall && left() >= 4500 && leadArtist) {
      var fb1 = get({
        what: 'mono.find.artist_title',
        url: MONO + '/search/tracks?q=' + encodeURIComponent(leadArtist + ' ' + titleQuery) + '&limit=25',
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: isAudio ? 4500 : 6000
      });
      var fb1Body = jsonOf(fb1);
      mono = monoFromRows((fb1Body && fb1Body.tracks) || [], normTrack, isrc);
    }
    if (!mono && titleQuery.length <= 4 && now() >= monoBlockedUntil && now() >= monoDownUntil && !monoFailedThisCall && left() >= 4500 && leadArtist) {
      var fb2 = get({
        what: 'mono.find.artist',
        url: MONO + '/search/tracks?q=' + encodeURIComponent(leadArtist) + '&limit=25',
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: isAudio ? 4500 : 6000
      });
      var fb2Body = jsonOf(fb2);
      mono = monoFromRows((fb2Body && fb2Body.tracks) || [], normTrack, isrc);
    }
    if (mono) out.push(mono);
  }

  // Priority 3 FLAC: Auto-updating Tidal HiFi mirrors via tidal-uptime (zero mirror calls when streaming=[])
  if (!lossyWanted && left() >= (isAudio ? 4500 : 5000) && (!isAudio || !out.length)) {
    var hifiHit = tidalUptimeFetchFlac(normTrack, isrc, want);
    if (hifiHit) out.push(hifiHit);
  }

  // Priority 4 FLAC: Tidal via Rhythmax (DASH-FLAC)
  var shouldTryTidal = !lossyWanted && now() >= rhyDownUntil && left() >= (isAudio ? 4000 : 5000) && (!isAudio || !out.length);
  if (shouldTryTidal && rhyCheckPoolHealth()) {
    var tidalHits = ((rhyToken && now() < rhyTokenExp) || rhyGetToken(false))
      ? tidalFindViaApi(normTrack, isrc)
      : [];
    for (var ti = 0; ti < tidalHits.length && left() >= 4500 && now() >= rhyDownUntil; ti++) {
      var rhy = rhythmaxFetchFlac(tidalHits[ti], normTrack);
      if (rhy && rhy._rateLimited) break;
      if (rhy) { out.push(rhy); break; }
    }
  }

  if (!isAudio && !lossyWanted && !out.length && now() < qobuzRateLimitedUntil) {
    var qWait2 = Math.max(5000, qobuzRateLimitedUntil - now());
    return { outcome: 'rate-limited', retryAfterMs: qWait2, detail: 'Qobuz rate-limited (429)' };
  }
  if (!isAudio && !lossyWanted && !out.length && now() < rhyRateLimitedUntil) {
    var rhyWait2 = Math.max(5000, rhyRateLimitedUntil - now());
    return { outcome: 'rate-limited', retryAfterMs: rhyWait2, detail: 'Tidal (Rhythmax) rate-limited (429)' };
  }
  if (!isAudio && !lossyWanted && monoBlockedUntil >= startedAt && !out.length) {
    var monoWait2 = Math.max(5000, monoBlockedUntil - now());
    return { outcome: 'rate-limited', retryAfterMs: monoWait2, detail: 'Monochrome rate-limited (429)' };
  }

  var yts = [];
  if (ytmVideoId) {
    // Fast-path for ytm:<videoId> / ytm_<videoId>: probe the exact videoId directly via ytPlayer
    // unless audio-source already has a FLAC candidate ready to stream immediately.
    if (!isAudio || !out.length || lossyWanted) {
      if (!visitor) visitorAsk();
      var directYt = left() >= 3500 ? ytPlayer(ytmVideoId) : null;
      if (directYt) {
        log('youtube: direct ' + ytmVideoId + ' AAC ' + Math.round((directYt.format.bitrate || 0) / 1000) + ' kbps');
        yts.push(ytFile(directYt, false, 3));
      }
    }
  } else if (!isAudio || !out.length || lossyWanted) {
    yts = ytFromAnswer(answers[1], normTrack, false, out.length ? 1 : 4);
  }

  var bestYtTier = yts.length ? yts[0]._tier : 0;
  if ((!yts.length || bestYtTier < 2) && (!out.length || lossyWanted) && left() >= 5000) {
    var ytAll = get({
      what: 'youtube.search.all', method: 'POST',
      url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
      headers: ytHeaders(),
      body: {
        context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
        query: titleQuery + (artistStr ? ' ' + artistStr.replace(/,\s*/g, ' ') : '')
      },
      timeout: isAudio ? 6000 : 10000
    });
    if (ytAll) {
      var ytsAll = ytFromAnswer(ytAll, normTrack, true);
      if (ytsAll.length) {
        yts = ytsAll.concat(yts);
      }
    }
  }
  var seenYt = {};
  for (var yi = 0; yi < yts.length; yi++) {
    var yf = yts[yi];
    if (seenYt[yf._id]) continue;
    seenYt[yf._id] = true;
    delete yf._id;
    delete yf._tier;
    delete yf._near;
    out.push(yf);
  }

  // Best first; among equals, the recording proven by ISRC.
  out.sort(function (a, b) {
    var d = score(b, want) - score(a, want);
    if (d !== 0) return d;
    return (b.isrcMatched ? 1 : 0) - (a.isrcMatched ? 1 : 0);
  });

  log((normTrack.title || '?') + ': ' + out.length + ' file(s) — ' +
    (out.length ? out.map(function (f) { return f.provider; }).join(', ') : 'nothing matched') +
    ', isrc=' + (isrc || '-') + ' (' + Math.round(now() - startedAt) + ' ms)');

  if (!out.length && callQuotaHit) {
    return { outcome: 'rate-limited', retryAfterMs: 30000, detail: 'HTTP quota reached' };
  }
  if (!out.length && callNetErrors > 0 && !callAnswered) {
    return { outcome: 'network', detail: 'sources unreachable' };
  }
  return { files: out.slice(0, 10) };
}

var recentAudioPick = {};
function audioStreamFor(track) {
  var t = track || {};
  var trackKey = String(t.id || ((t.title || '') + '|' + (t.artist || '')));
  var rec = trackKey ? recentAudioPick[trackKey] : null;
  var recent = !!(rec && !t.ahead && (now() - rec.at) < 30000);
  var skipQobuz = recent && rec.provider === 'Qobuz';
  var skipMono = recent && rec.provider === 'Monochrome';
  if (skipQobuz || skipMono) delete recentAudioPick[trackKey];

  var res = files(Object.assign({}, t, { quality: t.quality || 'hi-res' }), {
    mode: 'audio',
    skipQobuz: skipQobuz,
    skipMono: skipMono
  });
  if (res && res.outcome) return res;
  var list = (res && res.files) || [];
  var best = list[0];
  if (!best) return null;

  if (trackKey) {
    var keys = Object.keys(recentAudioPick);
    if (keys.length >= 32) delete recentAudioPick[keys[0]];
    recentAudioPick[trackKey] = { at: now(), provider: best.provider };
  }

  var dur = t.durationMs > 0 ? Number(t.durationMs) : (best.durationMs > 0 ? Number(best.durationMs) : undefined);
  if (best.format === 'dash-flac') {
    return {
      manifest: best.manifest,
      headers: best.headers || {},
      mimeType: 'application/dash+xml',
      durationMs: dur,
      expiresInMs: 5 * 60 * 1000,
      bitDepth: best.bitDepth || 16,
      sampleRate: best.sampleRate || 44100,
      codec: 'flac',
      source: best.provider || 'Tidal (Rhythmax)'
    };
  }
  if (best.format === 'flac') {
    return {
      url: best.url,
      headers: best.headers || {},
      mimeType: 'audio/flac',
      durationMs: dur,
      expiresInMs: 10 * 60 * 1000,
      bitDepth: best.bitDepth || 24,
      sampleRate: best.sampleRate || 44100,
      codec: 'flac',
      source: best.provider || 'Monochrome'
    };
  }
  var kbps = best.bitrate ? Math.round(best.bitrate / 1000) : 0;
  return {
    url: best.url,
    headers: best.headers || {},
    mimeType: 'audio/mp4',
    durationMs: dur,
    expiresInMs: 60 * 60 * 1000,
    codec: 'aac',
    source: 'YouTube Music' + (kbps ? ' · ' + kbps + ' kbit/s' : '')
  };
}

myspoti.provide('audio-source', function (track) {
  try {
    return audioStreamFor(track);
  } catch (e) {
    log('audio-source failed: ' + e);
    return null;
  }
});

myspoti.provide('download-source', function (track) {
  try {
    return files(track, { mode: 'download' });
  } catch (e) {
    log('failed: ' + e);
    return { files: [] };
  }
});

// ── "Check the sources now" ────────────────────────────────────────────────────────────

myspoti.on('setting', function (e) {
  if (!e || e.key !== 'check') return;
  activeBudgetMs = BUDGET_MS;
  startedAt = now();
  visitorRefreshedThisCall = false;
  var lines = [];

  lastHttpCode = 0;
  var qr = get({ what: 'probe.qobuz',
    url: QOBUZ_API + '/qobuz/search/tracks?q=test&limit=1',
    headers: { 'User-Agent': UA, 'Accept': 'application/json' }, timeout: 8000 });
  var qCode = lastHttpCode;
  var qj = jsonOf(qr);
  if (qj && qj.tracks && Array.isArray(qj.tracks.items)) { qobuzDownUntil = 0; qobuzDownStreak = 0; qobuzRateLimitedUntil = 0; }
  var qStatus = (qj && qj.tracks && Array.isArray(qj.tracks.items)) ? 'ok'
    : (qr ? 'answers, not ready' : (qCode >= 300 ? 'http ' + qCode : 'no answer'));
  lines.push('Qobuz: ' + qStatus);

  lastHttpCode = 0;
  uptimeCheckedAt = 0;
  var uList = tidalUptimeList();
  lines.push('Tidal HiFi: ' + (uList.length ? uList.length + ' mirror(s)' : '0 live'));

  lastHttpCode = 0;
  var mr = get({ what: 'probe.mono',
    url: MONO + '/search/tracks?q=test&limit=1',
    headers: { 'User-Agent': UA, 'Accept': 'application/json' }, timeout: 9000 });
  var mCode = lastHttpCode;
  var mj = jsonOf(mr);
  if (mj && mj.tracks) { monoDownUntil = 0; monoDownStreak = 0; monoBlockedUntil = 0; }
  var mStatus = (mj && mj.tracks) ? 'ok'
    : (mr ? 'answers, not ready'
      : (isMonoUnavailableStatus(mCode) ? 'auth/redirect (http ' + mCode + ')'
        : (mCode >= 300 ? 'http ' + mCode : 'no answer')));
  lines.push('Monochrome: ' + mStatus);

  lastHttpCode = 0;
  var hr = get({ what: 'probe.rhythmax',
    url: RHYTHMAX + '/health',
    headers: { 'User-Agent': UA, 'Accept': 'application/json' }, timeout: 6000 });
  var hCode = lastHttpCode;
  var hj = jsonOf(hr);
  if (hj && hj.active > 0) { rhyDownUntil = 0; rhyDownStreak = 0; rhyHealthCheckedAt = now(); }
  else if (hj && typeof hj.active === 'number' && hj.active <= 0) {
    rhyHealthCheckedAt = now();
    rhyMarkDown(180000, 'no active accounts (0/' + (hj.accounts || 0) + ')');
  } else if (hCode === 429 || hCode === 502 || hCode === 503 || hCode === 504) {
    rhyMarkDown(hCode === 429 ? 30000 : 60000, 'health http ' + hCode);
  }
  var hStatus = (hj && hj.active > 0) ? 'ok (' + hj.active + ' active)'
    : (hj && typeof hj.active === 'number' ? '0/' + (hj.accounts || 0) + ' active (pool down)'
      : (hr ? 'answers, not ready'
        : (hCode >= 300 ? 'http ' + hCode : 'no answer')));
  lines.push('Tidal: ' + hStatus);

  var ys = get({ what: 'probe.youtube', method: 'POST',
    url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
    headers: ytHeaders(),
    body: { context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
      query: 'test', params: 'EgWKAQIIAWoKEAkQChAFEAMQBA==' },
    timeout: 10000 });
  var found = ytIds(textOf(ys));
  lines.push('YouTube: ' + (found.length ? 'ok (' + found.length + ' rows)' : 'no song rows'));
  if (!visitor) visitorFrom(textOf(ys));

  var dr = get({ what: 'probe.deezer', url: DEEZER_API + '/track/isrc:USUM71703861', timeout: 9000 });
  var dj = jsonOf(dr);
  lines.push('Deezer: ' + (dj && dj.id ? 'ok' : (dr ? 'answers, not ready' : 'no answer')));

  log('sources: ' + lines.join(' | '));
  try { myspoti.notify(lines.join(' · ')); } catch (err) { /* an older host */ }
});
