// Lossless sources for Orpheus — Qobuz (FLAC), optional Server Source Gateway,
// YouTube Music (AAC/Opus fallback), and Deezer (ISRC metadata).
//
// The protocol has three quality words — "hi-res", "cd", "small" — and refuses anything else with
// "quality X" before this file is called at all. "flac", "lossy", and "aac320" are accepted too.
// Everything goes through log() without leaking secrets or tokens.

var BUDGET_MS = 24000;
var AUDIO_BUDGET_MS = 13500;
var activeBudgetMs = BUDGET_MS;
var startedAt = 0;
function now() { return Date.now(); }
function left() { return activeBudgetMs - (now() - startedAt); }

var QOBUZ_API = 'https://qbz-api.fly.dev';
var DEEZER_API = 'https://api.deezer.com';
var MUSIC = 'https://music.youtube.com';
var TRUSTED_GATEWAY_MEDIA_SUFFIXES = ['.qobuz.com', '.akamaized.net'];
var FORBIDDEN_MEDIA_FRAGMENTS = [
  'monochrome.st', 'monochrome.tf', 'tidal-uptime', 'props-76styles',
  'odskyler', 'tidal.com', 'samidy.com', 'squid.wtf', 'qqdl.site',
  'spotisaver.net', 'geeked.wtf', 'dyamuh.dev', 'aluratech.org',
  'studentsneed.help', 'binimum.org', 'p1nkhamster.xyz', 'song.link'
];

var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ' +
  'Chrome/131.0.0.0 Safari/537.36';

function log(line) {
  try { myspoti.log(line); } catch (e) { /* an older host has no log */ }
}

// ── What the host understands ───────────────────────────────────────────────────────────

var FEATURES = [];
try {
  if (myspoti.features) {
    for (var f0 = 0; f0 < myspoti.features.length; f0++) FEATURES.push(String(myspoti.features[f0]));
  }
} catch (e) { FEATURES = []; }
function has(name) { return FEATURES.indexOf(name) >= 0; }

function readSetting(key) {
  try {
    return (myspoti.settings && typeof myspoti.settings.get === 'function')
      ? myspoti.settings.get(key)
      : undefined;
  } catch (e) {
    return undefined;
  }
}

function strictArtistEnabled() {
  return true;
}

function normalizeBitrateBps(raw) {
  var n = Number(raw || 0);
  if (!n || n <= 0) return 0;
  return n < 10000 ? Math.round(n * 1000) : Math.round(n);
}

var oembedCache = {};
var OEMBED_MOD_RE = /\b(?:remix|remixed|edit|bootleg|mashup|slowed|sped\s+up|nightcore|reverb|cover|live|acoustic|radio\s+edit)\b/i;

function stripContentIdModifier(title) {
  return String(title == null ? '' : title)
    .replace(/\s*[\(\[][^\)\]]*(?:remix|remixed|edit|bootleg|mashup|slowed|sped\s+up|nightcore|reverb|cover|live|acoustic|radio\s+edit)[^\)\]]*[\)\]]/ig, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function fetchYoutubeOembedTitle(videoId) {
  if (!videoId || !/^[A-Za-z0-9_-]{11}$/.test(videoId)) return '';
  if (Object.prototype.hasOwnProperty.call(oembedCache, videoId)) return oembedCache[videoId];
  if (left() < 2500) return '';
  var res = get({
    what: 'youtube.oembed',
    url: 'https://www.youtube.com/oembed?url=' + encodeURIComponent('https://www.youtube.com/watch?v=' + videoId) + '&format=json',
    headers: { 'User-Agent': UA, 'Accept': 'application/json' },
    timeout: 3500
  });
  var body = jsonOf(res);
  var title = (body && typeof body.title === 'string') ? body.title.trim() : '';
  oembedCache[videoId] = title;
  return title;
}

function recoverTitleViaOembed(track, videoId) {
  var rawTitle = String((track && track.title) || '');
  if (!videoId || !/^[A-Za-z0-9_-]{11}$/.test(videoId)) return null;
  if (!OEMBED_MOD_RE.test(rawTitle)) return null;
  var stripped = stripContentIdModifier(rawTitle);
  if (!stripped || stripped === rawTitle.trim()) return null;
  var oeTitle = fetchYoutubeOembedTitle(videoId);
  if (!oeTitle) return null;
  // Real remix/edit keeps the modifier in the official YouTube title.
  if (OEMBED_MOD_RE.test(oeTitle)) return null;
  return stripped;
}

function isSkipWhenNoFlac(track) {
  if (track && (track.skipWhenNoFlac === true || track.fallbackMode === 'skip_strict')) return true;
  // Ignore dummy `() => true` test stubs that return boolean true for every unknown key.
  return readSetting('skip_when_no_flac') === true && readSetting('__orpheus_probe__') !== true;
}

// ── Per-source health & bounded recovery probe ──────────────────────────────────────────

var MAX_BACKOFF_MS = 300000;
var PROBE_LEASE_MS = 30000;

var sourceHealth = {
  qobuz: { streak: 0, downUntil: 0, rateLimitedUntil: 0, lastErrorKind: null, lastReason: null, lastStatus: 0, retryAfterMs: 0, probing: false, probingUntil: 0 },
  gateway: { streak: 0, downUntil: 0, rateLimitedUntil: 0, lastErrorKind: null, lastReason: null, lastStatus: 0, retryAfterMs: 0, probing: false, probingUntil: 0 },
  youtube: { streak: 0, downUntil: 0, rateLimitedUntil: 0, lastErrorKind: null, lastReason: null, lastStatus: 0, retryAfterMs: 0, probing: false, probingUntil: 0 },
  deezer: { streak: 0, downUntil: 0, rateLimitedUntil: 0, lastErrorKind: null, lastReason: null, lastStatus: 0, retryAfterMs: 0, probing: false, probingUntil: 0 }
};

var lastGatewayFingerprint = null;

function sourceOfWhat(what) {
  var w = String(what || '');
  if (w.indexOf('qobuz') === 0 || w === 'probe.qobuz') return 'qobuz';
  if (w.indexOf('gateway') === 0 || w === 'probe.gateway') return 'gateway';
  if (w.indexOf('youtube') === 0 || w === 'probe.youtube') return 'youtube';
  if (w.indexOf('deezer') === 0 || w === 'probe.deezer') return 'deezer';
  return null;
}

function defaultReasonFor(kind, status, src) {
  if (kind === 'rate-limited') return 'rate_limited';
  if (kind === 'auth') {
    if (src === 'gateway') return status === 403 ? 'device_revoked' : 'session_expired';
    return 'service_unavailable';
  }
  if (kind === 'network') return 'network_error';
  return 'service_unavailable';
}

function classifyTransportError(msg) {
  var m = String(msg || '').toLowerCase();
  if (m.indexOf('enetunreach') >= 0 ||
      m.indexOf('ehostunreach') >= 0 ||
      m.indexOf('network is unreachable') >= 0 ||
      m.indexOf('no route to host') >= 0 ||
      m.indexOf('no internet') >= 0 ||
      m.indexOf('offline') >= 0 ||
      m.indexOf('no address associated') >= 0 ||
      m.indexOf('unknownhost') >= 0 ||
      m.indexOf('unable to resolve host') >= 0 ||
      m.indexOf('getaddrinfo') >= 0 ||
      m.indexOf('dns') >= 0) {
    return { kind: 'network', reason: 'network_error' };
  }
  return { kind: 'server', reason: 'service_unavailable' };
}

function headerIgnoreCase(headers, name) {
  if (!headers) return '';
  var target = String(name || '').toLowerCase();
  for (var k in headers) {
    if (Object.prototype.hasOwnProperty.call(headers, k) && String(k).toLowerCase() === target) {
      return String(headers[k] == null ? '' : headers[k]);
    }
  }
  return '';
}

function parseRetryAfterMs(r, fallbackMs) {
  var raw = r ? headerIgnoreCase(r.headers, 'retry-after').trim() : '';
  if (!raw) return fallbackMs;
  var sec = Number(raw);
  if (!isNaN(sec) && sec > 0) return Math.max(5000, Math.min(MAX_BACKOFF_MS, Math.round(sec * 1000)));
  var dt = Date.parse(raw);
  if (!isNaN(dt)) {
    var diff = dt - now();
    if (diff > 0) return Math.max(5000, Math.min(MAX_BACKOFF_MS, diff));
  }
  return fallbackMs;
}

function isSourceAvailable(name) {
  var h = sourceHealth[name];
  if (!h) return true;
  var t = now();
  if (h.probing && t < h.probingUntil) return false;
  if (t < h.rateLimitedUntil || t < h.downUntil) return false;
  return true;
}

function canUseSource(name) {
  var h = sourceHealth[name];
  if (!h) return true;
  var t = now();
  if (h.probing) {
    if (t < h.probingUntil) return false;
    // Safety lease expired without completion: re-acquire single-flight probe lock.
    h.probingUntil = t + PROBE_LEASE_MS;
    return true;
  }
  if (t < h.rateLimitedUntil || t < h.downUntil) return false;
  if (h.downUntil > 0 || h.rateLimitedUntil > 0) {
    // Cooldown expired: allow exactly one shared recovery probe across concurrent callers.
    h.downUntil = 0;
    h.rateLimitedUntil = 0;
    h.probing = true;
    h.probingUntil = t + PROBE_LEASE_MS;
  }
  return true;
}

function resetSourceHealth(name) {
  var h = sourceHealth[name];
  if (!h) return;
  h.streak = 0;
  h.downUntil = 0;
  h.rateLimitedUntil = 0;
  h.lastErrorKind = null;
  h.lastReason = null;
  h.lastStatus = 0;
  h.retryAfterMs = 0;
  h.probing = false;
  h.probingUntil = 0;
}

function resetSourcesOnNetworkRecovery() {
  for (var name in sourceHealth) {
    if (Object.prototype.hasOwnProperty.call(sourceHealth, name) &&
        sourceHealth[name].lastErrorKind === 'network') {
      resetSourceHealth(name);
    }
  }
}

function recordSourceFailure(what, kind, status, retryAfterMs, reason) {
  var name = sourceOfWhat(what);
  if (!name) return;
  var h = sourceHealth[name];
  var resolvedReason = reason || defaultReasonFor(kind, status, name);
  h.streak++;
  h.lastErrorKind = kind;
  h.lastReason = resolvedReason;
  h.lastStatus = status || 0;

  if (kind === 'rate-limited') {
    var waitRl = Math.max(5000, Math.min(MAX_BACKOFF_MS, retryAfterMs || 60000));
    h.retryAfterMs = waitRl;
    h.rateLimitedUntil = now() + waitRl;
    h.probing = false;
    h.probingUntil = 0;
    log(name + ': rate_limited (429), skipped for ' + Math.round(waitRl / 1000) + ' s');
    return;
  }

  var waitMs;
  if (retryAfterMs > 0) {
    waitMs = Math.max(5000, Math.min(MAX_BACKOFF_MS, retryAfterMs));
  } else if (kind === 'network') {
    waitMs = h.streak >= 3 ? 60000 : (h.streak >= 2 ? 30000 : 15000);
    try {
      if (myspoti.work && typeof myspoti.work.whenOnline === 'function') myspoti.work.whenOnline();
    } catch (e) { /* optional host API */ }
  } else {
    waitMs = h.probing ? MAX_BACKOFF_MS : (h.streak >= 3 ? MAX_BACKOFF_MS : (h.streak >= 2 ? 180000 : 60000));
  }
  h.retryAfterMs = retryAfterMs > 0 ? waitMs : 0;
  h.downUntil = now() + waitMs;
  h.probing = false;
  h.probingUntil = 0;
  log(name + ': ' + resolvedReason + (status ? ' (http ' + status + ')' : '') + ', skipped for ' + Math.round(waitMs / 1000) + ' s');
}

function recordSourceAlive(what) {
  var name = sourceOfWhat(what);
  if (name) resetSourceHealth(name);
}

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
var callSourceIssues = {};
var callFlacReasons = {};

function noteFlacReason(src, reason) {
  if (!src || !reason) return;
  callFlacReasons[src] = reason;
}

function pickConfirmedFlacReason(enabledSources) {
  var rank = { download_forbidden: 3, version_mismatch: 2, not_found: 1 };
  var best = 'not_found';
  var bestScore = 0;
  for (var i = 0; i < enabledSources.length; i++) {
    var r = callFlacReasons[enabledSources[i]];
    if (r && (rank[r] || 0) > bestScore) {
      best = r;
      bestScore = rank[r];
    }
  }
  return best;
}

function noteCallIssue(what, kind, status, retryAfterMs, reason) {
  var src = sourceOfWhat(what);
  if (!src) return;
  callSourceIssues[src] = {
    kind: kind,
    reason: reason || defaultReasonFor(kind, status, src),
    status: status || 0,
    retryAfterMs: retryAfterMs || 0
  };
}

function acceptResponse(spec, r) {
  var what = spec.what;
  var src = sourceOfWhat(what);
  if (!r) {
    callNetErrors++;
    recordSourceFailure(what, 'server', 0, 0, 'service_unavailable');
    noteCallIssue(what, 'server', 0, 0, 'service_unavailable');
    log(what + ': no answer');
    return null;
  }
  if (typeof r.status === 'number') {
    callAnswered = true;
    lastHttpCode = r.status;
  }
  if (r.status === 429) {
    var retryMs = parseRetryAfterMs(r, 60000);
    recordSourceFailure(what, 'rate-limited', 429, retryMs, 'rate_limited');
    noteCallIssue(what, 'rate-limited', 429, retryMs, 'rate_limited');
    return null;
  }
  if (r.status === 401 || r.status === 403) {
    var authBody = jsonOf(r);
    var authErr = authBody && authBody.error ? String(authBody.error) : '';
    if (authErr === 'download_forbidden') {
      recordSourceAlive(what);
      noteFlacReason(src, 'download_forbidden');
      log(what + ': download_forbidden');
      return null;
    }
    if (src === 'gateway') {
      var gwAuthReason = authErr === 'device_revoked' ? 'device_revoked'
        : (authErr === 'session_expired' ? 'session_expired' : (r.status === 401 ? 'session_expired' : 'service_unavailable'));
      var gwKind = gwAuthReason === 'service_unavailable' ? 'server' : 'auth';
      recordSourceFailure(what, gwKind, r.status, 0, gwAuthReason);
      noteCallIssue(what, gwKind, r.status, 0, gwAuthReason);
      log(what + ': http ' + r.status + ' (' + gwAuthReason + ')');
    } else {
      recordSourceFailure(what, 'server', r.status, 0, 'service_unavailable');
      noteCallIssue(what, 'server', r.status, 0, 'service_unavailable');
      log(what + ': http ' + r.status + ' (service_unavailable)');
    }
    return null;
  }
  if (r.status >= 500) {
    var srvRetryMs = parseRetryAfterMs(r, 0);
    recordSourceFailure(what, 'server', r.status, srvRetryMs, 'service_unavailable');
    noteCallIssue(what, 'server', r.status, srvRetryMs, 'service_unavailable');
    log(what + ': http ' + r.status);
    return null;
  }
  if (r.status === 404) {
    // Track not found means the source is reachable and healthy.
    recordSourceAlive(what);
    noteFlacReason(src, 'not_found');
    log(what + ': http 404');
    return null;
  }
  if (r.status < 200 || r.status > 299) {
    log(what + ': http ' + r.status);
    return null;
  }
  if (spec.expectJson || src === 'qobuz' || src === 'deezer' || src === 'gateway') {
    var parsed = jsonOf(r);
    if (!parsed || typeof parsed !== 'object') {
      recordSourceFailure(what, 'server', r.status, 0, 'service_unavailable');
      noteCallIssue(what, 'server', r.status, 0, 'service_unavailable');
      log(what + ': invalid JSON response (http ' + r.status + ')');
      return null;
    }
  }
  recordSourceAlive(what);
  return r;
}

function get(spec) {
  if (left() < 2500) {
    log(spec.what + ': out of time');
    noteCallIssue(spec.what, 'server', 0, 0, 'service_unavailable');
    var tSrc = sourceOfWhat(spec.what);
    if (tSrc && sourceHealth[tSrc].probing) {
      sourceHealth[tSrc].probing = false;
      sourceHealth[tSrc].probingUntil = 0;
    }
    return null;
  }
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
    if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) {
      callQuotaHit = true;
      noteCallIssue(spec.what, 'rate-limited', 429, 30000, 'rate_limited');
      var qSrc = sourceOfWhat(spec.what);
      if (qSrc && sourceHealth[qSrc].probing) {
        sourceHealth[qSrc].probing = false;
        sourceHealth[qSrc].probingUntil = 0;
      }
    } else {
      callNetErrors++;
      var cls = classifyTransportError(msg);
      recordSourceFailure(spec.what, cls.kind, 0, 0, cls.reason);
      noteCallIssue(spec.what, cls.kind, 0, 0, cls.reason);
    }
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
      if (!s || left() < 2500) { slot.push(-1); continue; }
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
        if (err.indexOf('in a minute') >= 0 || err.indexOf('quota') >= 0) {
          callQuotaHit = true;
        } else {
          callNetErrors++;
          var clsA = classifyTransportError(err);
          recordSourceFailure(chunk[i].what, clsA.kind, 0, 0, clsA.reason);
          noteCallIssue(chunk[i].what, clsA.kind, 0, 0, clsA.reason);
        }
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

function stripArtistPlusSuffix(raw) {
  return String(raw == null ? '' : raw)
    .replace(/\s*\+\s*\d+\b/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

/** "A, B feat. C" → ["a", "b", "c"]: any one of them matching is enough. */
function artists(s) {
  var parts = String(s == null ? '' : s)
    .split(/\s*(?:,|;|\/|&|\bfeat\.?|\bft\.?|\bfeaturing\b|\bwith\b|\bx\b|\bvs\.?\b)\s*|\s+и\s+/i);
  var out = [];
  for (var i = 0; i < parts.length; i++) {
    var n = norm(parts[i]);
    if (n && n !== 'and' && out.indexOf(n) < 0) out.push(n);
    var cleaned = norm(stripArtistPlusSuffix(parts[i]));
    if (cleaned && cleaned !== n && cleaned !== 'and' && out.indexOf(cleaned) < 0) out.push(cleaned);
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
  return /[\u0370-\u03ff\u0400-\u04ff\u0590-\u05ff\u0600-\u06ff\u0e00-\u0e7f\u1100-\u11ff\u3040-\u30ff\u3130-\u318f\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af\uf900-\ufaff]/.test(String(s || ''));
}

var NOT_THE_SONG = [
  'instrumental', 'karaoke', 'less vocal', 'off vocal', 'backing track', 'acapella',
  'cover', 'tribute', 'slowed', 'super slowed', 'ultra slowed', 'reverb', 'nightcore',
  'sped up', '8d audio', '8d', 'bass boosted', 'remix', 'live', 'acoustic', 'demo',
  'full ver', 'short ver', 'tv size', 'piano ver', 'unplugged', 'radio edit',
  'tutorial', 'lesson', 'reaction', 'review', 'gameplay', 'walkthrough', 'trailer',
  'teaser', 'mashup'
];

var REQ_MODIFIERS = [
  'remix', 'super slowed', 'ultra slowed', 'slowed', 'nightcore', 'sped up',
  'instrumental', 'karaoke', 'acoustic', 'cover', 'live',
  'short', 'short ver', 'tv size', 'full ver', 'demo', 'acapella', 'piano ver',
  'unplugged', 'radio edit'
];

var NEUTRAL_VERSION_WORDS = {
  album: 1, single: 1, original: 1, studio: 1, standard: 1,
  explicit: 1, clean: 1, deluxe: 1, remaster: 1, remastered: 1,
  audio: 1, video: 1, official: 1, lyric: 1, music: 1
};

function versionQualifiers(s) {
  var n = norm(s);
  var out = [];
  var re = /\b([a-z0-9]+)\s+(?:version|ver)\b/g;
  var m;
  while ((m = re.exec(n)) !== null) {
    var q = m[1];
    if (q && !NEUTRAL_VERSION_WORDS[q] && out.indexOf(q) < 0) out.push(q);
  }
  return out;
}

function requiredModifierOk(found, wanted) {
  var f = ' ' + norm(found) + ' ';
  var w = ' ' + norm(wanted) + ' ';
  for (var i = 0; i < REQ_MODIFIERS.length; i++) {
    var mark = ' ' + REQ_MODIFIERS[i] + ' ';
    if (w.indexOf(mark) >= 0 && f.indexOf(mark) < 0) return false;
  }
  if (f.indexOf(' super slowed ') >= 0 && w.indexOf(' super slowed ') < 0) return false;
  if (f.indexOf(' ultra slowed ') >= 0 && w.indexOf(' ultra slowed ') < 0) return false;
  var fq = versionQualifiers(found);
  var wq = versionQualifiers(wanted);
  for (var j = 0; j < fq.length; j++) if (wq.indexOf(fq[j]) < 0) return false;
  for (var k = 0; k < wq.length; k++) if (fq.indexOf(wq[k]) < 0) return false;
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

function extractParenCredits(title) {
  var s = String(title == null ? '' : title);
  var out = [];
  var splitRe = /\s*(?:,|;|&|\band\b)\s*|\s+и\s+/i;
  var re = /[\(\[]\s*(?:feat\.?|ft\.?|featuring|with)\s+([^\)\]]+)[\)\]]/ig;
  var m;
  while ((m = re.exec(s)) !== null) {
    var parts = m[1].split(splitRe);
    for (var i = 0; i < parts.length; i++) {
      var n = norm(parts[i]);
      if (n && out.indexOf(n) < 0) out.push(n);
    }
  }
  var trail = s.match(/\s+\b(?:feat\.?|ft\.?|featuring)\s+(.+)$/i);
  if (trail) {
    var tParts = trail[1].split(splitRe);
    for (var j = 0; j < tParts.length; j++) {
      var tn = norm(tParts[j]);
      if (tn && out.indexOf(tn) < 0) out.push(tn);
    }
  }
  return out;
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
  var reqMods = [
    'remix', 'super slowed', 'ultra slowed', 'slowed', 'nightcore', 'sped up',
    'instrumental', 'karaoke', 'acoustic', 'cover', 'live',
    'short', 'short ver', 'tv size', 'full ver', 'demo', 'acapella', 'piano ver',
    'unplugged', 'radio edit'
  ];
  for (var m0 = 0; m0 < reqMods.length; m0++) {
    var rMark = ' ' + reqMods[m0] + ' ';
    if (w.indexOf(rMark) >= 0 && f.indexOf(rMark) < 0) return false;
  }
  if (f.indexOf(' super slowed ') >= 0 && w.indexOf(' super slowed ') < 0) return false;
  if (f.indexOf(' ultra slowed ') >= 0 && w.indexOf(' ultra slowed ') < 0) return false;

  var neutralVers = {
    album: 1, single: 1, original: 1, studio: 1, standard: 1,
    explicit: 1, clean: 1, deluxe: 1, remaster: 1, remastered: 1,
    audio: 1, video: 1, official: 1, lyric: 1, music: 1
  };
  function qualList(s) {
    var qOut = [];
    var re = /\b([a-z0-9]+)\s+(?:version|ver)\b/g;
    var mt;
    while ((mt = re.exec(s)) !== null) {
      if (mt[1] && !neutralVers[mt[1]] && qOut.indexOf(mt[1]) < 0) qOut.push(mt[1]);
    }
    return qOut;
  }
  var fq = qualList(fn);
  var wq = qualList(wn);
  for (var qi = 0; qi < fq.length; qi++) if (wq.indexOf(fq[qi]) < 0) return false;
  for (var qj = 0; qj < wq.length; qj++) if (fq.indexOf(wq[qj]) < 0) return false;

  function safeExtras(s) {
    return String(s == null ? '' : s)
      .replace(/\s*[\(\[]\s*from\s[^\)\]]*[\)\]]/ig, ' ')
      .replace(/\s*[\(\[]\s*original\b[^\)\]]*(?:soundtrack|score)[^\)\]]*[\)\]]/ig, ' ')
      .replace(/\s*[\(\[]\s*official\s+(?:audio|video|lyric\s+video|music\s+video)\s*[\)\]]/ig, ' ');
  }
  var artParts = String(artist == null ? '' : artist)
    .split(/\s*(?:,|;|&|\bfeat\.?|\bft\.?|\bfeaturing\b)\s*/i)
    .map(norm).filter(Boolean);

  // Reject unrequested feat./with credit in found when wanted is a solo title and artist lacks it.
  function creditList(s) {
    var cOut = [];
    var splitRe = /\s*(?:,|;|&|\band\b)\s*|\s+и\s+/i;
    var re1 = /[\(\[]\s*(?:feat\.?|ft\.?|featuring|with)\s+([^\)\]]+)[\)\]]/ig;
    var mc;
    while ((mc = re1.exec(String(s || ''))) !== null) {
      mc[1].split(splitRe).forEach(function (p) {
        var np = norm(p);
        if (np && cOut.indexOf(np) < 0) cOut.push(np);
      });
    }
    var re2 = String(s || '').match(/\s+\b(?:feat\.?|ft\.?|featuring)\s+(.+)$/i);
    if (re2) {
      re2[1].split(splitRe).forEach(function (p) {
        var np = norm(p);
        if (np && cOut.indexOf(np) < 0) cOut.push(np);
      });
    }
    return cOut;
  }
  var foundCredits = creditList(found);
  var wantedCredits = creditList(wanted);
  if (foundCredits.length && !wantedCredits.length) {
    for (var fc = 0; fc < foundCredits.length; fc++) {
      if (artParts.indexOf(foundCredits[fc]) < 0) return false;
    }
  }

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

/** Strict length window: -6 s to +12 s. */
function nearMs(ms, want) {
  if (!want || !ms) return true;
  return ms >= want - 6000 && ms <= want + 12000;
}

/** Second pass: +/-45 s. */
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

function missingRequestedFeat(trackTitle, foundTitle, foundArtist) {
  var reqCredits = extractParenCredits(trackTitle);
  if (!reqCredits.length || !foundArtist) return false;
  var fTitleNorm = ' ' + norm(foundTitle) + ' ';
  var fArtists = artists(foundArtist);
  for (var i = 0; i < reqCredits.length; i++) {
    var rc = reqCredits[i];
    if (fTitleNorm.indexOf(' ' + rc + ' ') >= 0) continue;
    if (sameArtist([rc], fArtists)) continue;
    return true;
  }
  return false;
}

function extractVersionTag(title) {
  var tags = [];
  var re = /[\(\[]\s*([^\)\]]+?)\s*[\)\]]/g;
  var m;
  while ((m = re.exec(String(title || ''))) !== null) {
    var inner = m[1].trim();
    if (!inner || /^(?:feat|ft|with|from|official|original)/i.test(inner)) continue;
    tags.push(inner);
  }
  return tags.join(', ');
}

// ── Qobuz (qbz-api.fly.dev) ────────────────────────────────────────────────────────────

function qobuzArtistNames(item) {
  var list = [];
  if (item && item.performer && item.performer.name) list.push(item.performer.name);
  if (item && item.artist && item.artist.name) list.push(item.artist.name);
  if (item && item.album && item.album.artist && item.album.artist.name) list.push(item.album.artist.name);
  if (item && typeof item.performers === 'string' && item.performers.trim()) {
    var segs = item.performers.split(/\s*-\s*/);
    for (var i = 0; i < segs.length; i++) {
      var seg = segs[i].trim();
      if (!seg) continue;
      var parts = seg.split(',');
      if (parts.length < 2) continue;
      var roleText = parts.slice(1).join(',');
      if (/\b(?:MainArtist|FeaturedArtist)\b/i.test(roleText)) {
        var pName = parts[0].trim();
        if (pName && list.indexOf(pName) < 0) list.push(pName);
      }
    }
  }
  return list.join(', ');
}

function splitTitlePrefix(title) {
  var m = String(title == null ? '' : title).match(/^(.+?)\s+[-–—]\s+(.+)$/);
  if (!m) return null;
  var left = m[1].trim();
  var right = m[2].trim();
  if (!left || !right) return null;
  return { prefix: left, rest: right };
}

function pickUniqueNonLatinMatch(items, track) {
  if (!items || !items.length || !hasNonLatin(track.title) || !track.durationMs) return null;
  var mine = artists(track.artist || '');
  if (!mine.length) return null;
  var matches = [];
  var seen = {};
  for (var i = 0; i < items.length; i++) {
    var it = items[i];
    if (!it || !it.id || it.streamable === false) continue;
    var id = String(it.id);
    if (seen[id]) continue;
    var qArt = qobuzArtistNames(it);
    var qArts = artists(qArt);
    if (!sameArtist(mine, qArts)) continue;
    if (titleForbidden(it.title, track.title) || !requiredModifierOk(it.title, track.title)) continue;
    var ms = Number(it.duration || 0) * 1000;
    if (!ms || Math.abs(ms - track.durationMs) > 4000) continue;
    seen[id] = true;
    matches.push({
      id: id,
      byIsrc: false,
      duration: Number(it.duration || 0),
      via: 'qobuz script-dur'
    });
  }
  return matches.length === 1 ? matches[0] : null;
}

function artistSetExact(mine, theirs) {
  if (!mine.length || !theirs.length) return false;
  if (mine.length !== theirs.length) return false;
  for (var i = 0; i < mine.length; i++) {
    if (theirs.indexOf(mine[i]) < 0) return false;
  }
  return true;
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

  function pushHit(list, item, byIsrc, gap, aExact) {
    var id = String(item.id);
    if (seen[id]) return;
    seen[id] = true;
    list.push({
      gap: gap,
      aExact: aExact ? 1 : 0,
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
        pushHit(exactIsrc, it, true, Math.abs(ms - (track.durationMs || 0)), artistSetExact(mine, artists(qobuzArtistNames(it))));
      }
    }
  }
  for (i = 0; i < items.length; i++) {
    it = items[i];
    if (!it || !it.id || it.streamable === false) continue;
    var qArt = qobuzArtistNames(it);
    var qArts = artists(qArt);
    if (!titleOk(it.title, track.title, track.artist) || !requiredModifierOk(it.title, track.title)) continue;
    if (strict && !sameArtist(mine, qArts)) continue;
    if (strict && missingRequestedFeat(track.title, it.title, qArt)) continue;
    ms = Number(it.duration || 0) * 1000;
    if (nearMs(ms, track.durationMs)) {
      pushHit(strictMeta, it, false, Math.abs(ms - (track.durationMs || 0)), artistSetExact(mine, qArts));
    }
  }
  for (i = 0; i < items.length; i++) {
    it = items[i];
    if (!it || !it.id || it.streamable === false) continue;
    ms = Number(it.duration || 0) * 1000;
    if (!wideMs(ms, track.durationMs)) continue;
    var qArtW = qobuzArtistNames(it);
    var qArtsW = artists(qArtW);
    var isrcOk = wantU && String(it.isrc || '').toUpperCase() === wantU;
    var metaOk = titleOk(it.title, track.title, track.artist) &&
      requiredModifierOk(it.title, track.title) &&
      (!strict || (sameArtist(mine, qArtsW) && !missingRequestedFeat(track.title, it.title, qArtW)));
    if (!isrcOk && !metaOk) continue;
    pushHit(wideHits, it, isrcOk, Math.abs(ms - (track.durationMs || 0)), artistSetExact(mine, qArtsW));
  }
  function byExactThenGap(a, b) {
    if (b.aExact !== a.aExact) return b.aExact - a.aExact;
    return a.gap - b.gap;
  }
  exactIsrc.sort(byExactThenGap);
  strictMeta.sort(byExactThenGap);
  wideHits.sort(byExactThenGap);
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
  if (left() < 4000 || !canUseSource('qobuz')) return null;
  var candidates = [];
  var seen = {};
  var hadCatalogItems = false;
  var matchedIsrcWrongDur = false;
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
    if (now() < sourceHealth.qobuz.downUntil || now() < sourceHealth.qobuz.rateLimitedUntil) return null;
    var ij = jsonOf(ir);
    var iTrack = (ij && ij.id) ? ij : (ij && ij.track && ij.track.id ? ij.track : null);
    if (iTrack && iTrack.id && iTrack.streamable !== false) {
      var ims = Number(iTrack.duration || 0) * 1000;
      if (wideMs(ims, track.durationMs)) {
        appendCand({ id: String(iTrack.id), byIsrc: true, duration: Number(iTrack.duration || 0), via: 'qobuz ISRC' });
      } else {
        matchedIsrcWrongDur = true;
      }
    }
  }

  if (!candidates.length && now() >= sourceHealth.qobuz.downUntil && now() >= sourceHealth.qobuz.rateLimitedUntil && left() >= 4000) {
    var leadArtist = track.artist ? String(track.artist).split(',')[0].trim() : '';
    var cleanArtist = stripArtistPlusSuffix(leadArtist);
    var queries = [];
    var seenQ = {};
    function pushQ(qStr, lim, matchTitle) {
      var trimmed = String(qStr || '').replace(/\s+/g, ' ').trim();
      if (!trimmed || seenQ[trimmed]) return;
      seenQ[trimmed] = true;
      queries.push({ q: trimmed, limit: lim || 10, matchTitle: matchTitle || track.title });
    }
    pushQ(coreTitle(track.title || '') + (leadArtist ? ' ' + leadArtist : ''), 10, track.title);
    var noFeat = coreNoFeat(track.title || '');
    if (noFeat) pushQ(noFeat + (cleanArtist ? ' ' + cleanArtist : ''), 10, track.title);
    var prefixed = splitTitlePrefix(track.title || '');
    if (prefixed && prefixed.rest) {
      pushQ(coreNoFeat(prefixed.rest) + (cleanArtist ? ' ' + cleanArtist : ''), 10, prefixed.rest);
    }
    var collectedItems = [];
    var seenItemIds = {};
    for (var qi = 0; qi < queries.length && !candidates.length && left() >= 3500; qi++) {
      var qSpec = queries[qi];
      var sr = get({
        what: 'qobuz.search',
        url: QOBUZ_API + '/qobuz/search/tracks?q=' + encodeURIComponent(qSpec.q) + '&limit=' + qSpec.limit,
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: 6000
      });
      if (now() < sourceHealth.qobuz.downUntil || now() < sourceHealth.qobuz.rateLimitedUntil) return null;
      var sj = jsonOf(sr);
      var items = (sj && sj.tracks && Array.isArray(sj.tracks.items)) ? sj.tracks.items : [];
      if (items.length) {
        hadCatalogItems = true;
        for (var ii = 0; ii < items.length; ii++) {
          var row = items[ii];
          if (row && row.id && !seenItemIds[String(row.id)]) {
            seenItemIds[String(row.id)] = true;
            collectedItems.push(row);
          }
        }
      }
      var matchTrack = qSpec.matchTitle !== track.title ? Object.assign({}, track, { title: qSpec.matchTitle }) : track;
      var picked = pickQobuzItems(items, matchTrack, isrc);
      for (var pi = 0; pi < picked.length; pi++) appendCand(picked[pi]);
    }
    // Strict non-Latin (JP <-> EN) fallback: only if artist matches and duration is uniquely within +-4s.
    if (!candidates.length && hasNonLatin(track.title) && cleanArtist && track.durationMs > 0 &&
        now() >= sourceHealth.qobuz.downUntil && now() >= sourceHealth.qobuz.rateLimitedUntil) {
      if (left() >= 3500 && !seenQ[cleanArtist]) {
        var srArt = get({
          what: 'qobuz.search',
          url: QOBUZ_API + '/qobuz/search/tracks?q=' + encodeURIComponent(cleanArtist) + '&limit=25',
          headers: { 'User-Agent': UA, 'Accept': 'application/json' },
          timeout: 6000
        });
        if (now() < sourceHealth.qobuz.downUntil || now() < sourceHealth.qobuz.rateLimitedUntil) return null;
        var sjArt = jsonOf(srArt);
        var artItems = (sjArt && sjArt.tracks && Array.isArray(sjArt.tracks.items)) ? sjArt.tracks.items : [];
        for (var ai = 0; ai < artItems.length; ai++) {
          var aRow = artItems[ai];
          if (aRow && aRow.id && !seenItemIds[String(aRow.id)]) {
            seenItemIds[String(aRow.id)] = true;
            collectedItems.push(aRow);
          }
        }
      }
      var uniqueNl = pickUniqueNonLatinMatch(collectedItems, track);
      if (uniqueNl) appendCand(uniqueNl);
    }
  }

  if (!candidates.length) {
    if (!callSourceIssues.qobuz && !callQuotaHit) {
      if (sourceHealth.qobuz.probing) resetSourceHealth('qobuz');
      noteFlacReason('qobuz', (hadCatalogItems || matchedIsrcWrongDur) ? 'version_mismatch' : 'not_found');
    }
    return null;
  }

  var primaryFmt = want === 'hi-res' ? '27' : '6';
  for (var ci = 0; ci < candidates.length && ci < 2 && left() >= 3500 && now() >= sourceHealth.qobuz.downUntil && now() >= sourceHealth.qobuz.rateLimitedUntil; ci++) {
    var cand = candidates[ci];
    var fr = get({
      what: 'qobuz.file',
      url: QOBUZ_API + '/qobuz/tracks/' + encodeURIComponent(cand.id) + '/file-url?format_id=' + primaryFmt,
      headers: { 'User-Agent': UA, 'Accept': 'application/json' },
      timeout: 7000
    });
    if (now() < sourceHealth.qobuz.downUntil || now() < sourceHealth.qobuz.rateLimitedUntil) return null;
    var body = jsonOf(fr);
    if ((!body || !body.url) && left() >= 3500 && now() >= sourceHealth.qobuz.downUntil && now() >= sourceHealth.qobuz.rateLimitedUntil) {
      var fallbackFmt = primaryFmt === '27' ? '6' : '27';
      fr = get({
        what: 'qobuz.file',
        url: QOBUZ_API + '/qobuz/tracks/' + encodeURIComponent(cand.id) + '/file-url?format_id=' + fallbackFmt,
        headers: { 'User-Agent': UA, 'Accept': 'application/json' },
        timeout: 7000
      });
      if (now() < sourceHealth.qobuz.downUntil || now() < sourceHealth.qobuz.rateLimitedUntil) return null;
      body = jsonOf(fr);
    }
    if (body && body.url && isSafePublicHttpsUrl(String(body.url))) {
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
  if (!callSourceIssues.qobuz && !callQuotaHit) {
    if (sourceHealth.qobuz.probing) resetSourceHealth('qobuz');
    if (!callFlacReasons.qobuz) {
      noteFlacReason('qobuz', 'not_found');
    }
  }
  return null;
}

// ── Server Source Gateway (optional, owner-controlled) ──────────────────────────────────

function isPrivateOrLocalHost(host) {
  var h = String(host || '').trim().toLowerCase().replace(/^\[|\]$/g, '');
  if (!h) return true;
  if (h === 'localhost' || h.slice(-10) === '.localhost' || h.slice(-6) === '.local' ||
      h.slice(-9) === '.internal' || h.slice(-4) === '.lan') return true;
  if (h === '::1' || h.indexOf('fe80:') === 0 || h.indexOf('fc') === 0 || h.indexOf('fd') === 0) return true;
  var m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(h);
  if (m) {
    var a = Number(m[1]), b = Number(m[2]);
    if (a === 0 || a === 10 || a === 127 || a >= 224) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
  }
  return false;
}

function hasForbiddenMediaFragment(url) {
  var low = String(url || '').toLowerCase();
  for (var i = 0; i < FORBIDDEN_MEDIA_FRAGMENTS.length; i++) {
    if (low.indexOf(FORBIDDEN_MEDIA_FRAGMENTS[i]) >= 0) return true;
  }
  return false;
}

function isSafePublicHttpsUrl(url) {
  var s = String(url || '').trim();
  if (!s || s.indexOf('@') >= 0) return false;
  var m = /^https:\/\/([a-z0-9.-]+)(?::(\d+))?(?:\/|$)/i.exec(s);
  if (!m) return false;
  if (isPrivateOrLocalHost(m[1])) return false;
  if (hasForbiddenMediaFragment(s)) return false;
  return true;
}

function normalizePort(scheme, port) {
  if (!port) return '';
  if ((scheme === 'https' && port === '443') || (scheme === 'http' && port === '80')) return '';
  return port;
}

function parseOrigin(url) {
  var s = String(url || '').trim().replace(/\/+$/, '');
  if (!s || s.indexOf('@') >= 0 || s.indexOf('?') >= 0 || s.indexOf('#') >= 0) return null;
  var m = /^(https?):\/\/([a-z0-9.-]+)(?::(\d+))?(\/[a-z0-9._~\/-]*)?$/i.exec(s);
  if (!m) return null;
  var scheme = m[1].toLowerCase();
  var host = m[2].toLowerCase();
  var port = normalizePort(scheme, m[3] || '');
  var pathPrefix = m[4] || '';
  var isLoopback = host === '127.0.0.1' || host === 'localhost';
  if (scheme === 'http' && !isLoopback) return null;
  if (scheme === 'https' && isPrivateOrLocalHost(host)) return null;
  return {
    scheme: scheme,
    host: host,
    port: port,
    pathPrefix: pathPrefix.replace(/\/+$/, ''),
    origin: scheme + '://' + host + (port ? ':' + port : ''),
    baseUrl: scheme + '://' + host + (port ? ':' + port : '') + pathPrefix.replace(/\/+$/, ''),
    isLoopback: isLoopback
  };
}

function gatewayConfig() {
  var rawUrl = readSetting('gateway_url');
  var rawTok = readSetting('gateway_token');
  if (typeof rawUrl !== 'string' || typeof rawTok !== 'string') return null;
  var parsed = parseOrigin(rawUrl);
  var tok = rawTok.trim();
  if (!parsed || !tok || tok.length < 3) return null;
  var fp = parsed.baseUrl + '|' + tok;
  if (lastGatewayFingerprint !== null && fp !== lastGatewayFingerprint) {
    resetSourceHealth('gateway');
  }
  lastGatewayFingerprint = fp;
  return { baseUrl: parsed.baseUrl, origin: parsed.origin, pathPrefix: parsed.pathPrefix, host: parsed.host, token: tok, isLoopback: parsed.isLoopback };
}

function resolveGatewayMediaUrl(rawUrl, gw) {
  var s = String(rawUrl || '').trim();
  if (!s || !gw) return null;
  if (s.indexOf('/') === 0 && s.indexOf('//') !== 0) {
    if (gw.pathPrefix && s.indexOf(gw.pathPrefix + '/') !== 0 && s !== gw.pathPrefix) {
      s = gw.baseUrl + s;
    } else {
      s = gw.origin + s;
    }
  }
  if (s.indexOf('@') >= 0 || hasForbiddenMediaFragment(s)) return null;
  var m = /^(https?):\/\/([a-z0-9.-]+)(?::(\d+))?(\/.*)?$/i.exec(s);
  if (!m) return null;
  var scheme = m[1].toLowerCase();
  var host = m[2].toLowerCase();
  var port = normalizePort(scheme, m[3] || '');
  var origin = scheme + '://' + host + (port ? ':' + port : '');
  if (origin === gw.origin) return scheme + '://' + host + (port ? ':' + port : '') + (m[4] || '');
  if (scheme !== 'https' || isPrivateOrLocalHost(host)) return null;
  for (var i = 0; i < TRUSTED_GATEWAY_MEDIA_SUFFIXES.length; i++) {
    var suf = TRUSTED_GATEWAY_MEDIA_SUFFIXES[i];
    if (host === suf.slice(1) || host.slice(-suf.length) === suf) return s;
  }
  return null;
}

function gatewayFetchFlac(track, isrc, want, gw, isAudio) {
  if (!gw || left() < 3000) return null;
  if (!canUseSource('gateway')) {
    log('gateway: skipped (cooldown/backoff)');
    return null;
  }
  var gwT0 = now();
  var timeoutMs = Math.min(isAudio ? 4500 : 6000, Math.max(1500, left() - 1000));
  noteReq(1);
  var r = null;
  var serverQuality = want === 'medium' ? 'aac320' : want;
  try {
    r = myspoti.http.post(
      gw.baseUrl + '/v1/resolve',
      {
        catalogId: String(track.id || track.uri || ''),
        isrc: isrc || '',
        title: String(track.title || ''),
        artist: String(track.artist || ''),
        version: extractVersionTag(track.title || ''),
        durationMs: Number(track.durationMs || 0),
        quality: serverQuality
      },
      {
        headers: {
          'Authorization': 'Bearer ' + gw.token,
          'Accept': 'application/json',
          'User-Agent': UA
        },
        timeout: timeoutMs
      }
    );
  } catch (e) {
    var msg = String(e || '');
    var gwErrMs = Math.round(now() - gwT0);
    if (msg.indexOf('in a minute') >= 0 || msg.indexOf('quota') >= 0) {
      callQuotaHit = true;
      sourceHealth.gateway.probing = false;
      sourceHealth.gateway.probingUntil = 0;
    } else {
      callNetErrors++;
      var gwCls = classifyTransportError(msg);
      recordSourceFailure('gateway.resolve', gwCls.kind, 0, 0, gwCls.reason);
      noteCallIssue('gateway.resolve', gwCls.kind, 0, 0, gwCls.reason);
    }
    log('gateway: transport error (' + msg + ', ' + gwErrMs + ' ms)');
    return null;
  }

  var gwMs = Math.round(now() - gwT0);
  if (!r) {
    callNetErrors++;
    recordSourceFailure('gateway.resolve', 'server', 0, 0, 'service_unavailable');
    noteCallIssue('gateway.resolve', 'server', 0, 0, 'service_unavailable');
    log('gateway: no answer (' + gwMs + ' ms)');
    return null;
  }
  if (typeof r.status === 'number') {
    callAnswered = true;
    lastHttpCode = r.status;
  }
  var body = jsonOf(r);
  var errCode = body && body.error ? String(body.error) : '';
  var corrNote = (body && body.correlation_id) ? (', corr=' + String(body.correlation_id).slice(0, 32)) : '';

  if (r.status === 401 || r.status === 403) {
    if (errCode === 'download_forbidden') {
      recordSourceAlive('gateway.resolve');
      noteFlacReason('gateway', 'download_forbidden');
      log('gateway: HTTP ' + r.status + ' download_forbidden (' + gwMs + ' ms' + corrNote + ')');
      return null;
    }
    var gwAuthReason = errCode === 'device_revoked' ? 'device_revoked'
      : (errCode === 'session_expired' ? 'session_expired' : (r.status === 401 ? 'session_expired' : 'service_unavailable'));
    var gwAuthKind = gwAuthReason === 'service_unavailable' ? 'server' : 'auth';
    recordSourceFailure('gateway.resolve', gwAuthKind, r.status, 0, gwAuthReason);
    noteCallIssue('gateway.resolve', gwAuthKind, r.status, 0, gwAuthReason);
    log('gateway: auth error HTTP ' + r.status + ' (' + gwAuthReason + ', ' + gwMs + ' ms' + corrNote + ')');
    return null;
  }
  if (r.status === 429) {
    var retryMs = body && body.retry_after ? Math.max(5000, Math.min(MAX_BACKOFF_MS, Number(body.retry_after) * 1000))
      : parseRetryAfterMs(r, 60000);
    recordSourceFailure('gateway.resolve', 'rate-limited', 429, retryMs, 'rate_limited');
    noteCallIssue('gateway.resolve', 'rate-limited', 429, retryMs, 'rate_limited');
    log('gateway: rate_limited (HTTP 429, retry ' + Math.round(retryMs / 1000) + 's, ' + gwMs + ' ms' + corrNote + ')');
    return null;
  }
  if (r.status >= 500) {
    var srvRetryMs = parseRetryAfterMs(r, 0);
    recordSourceFailure('gateway.resolve', 'server', r.status, srvRetryMs, 'service_unavailable');
    noteCallIssue('gateway.resolve', 'server', r.status, srvRetryMs, 'service_unavailable');
    log('gateway: server error (HTTP ' + r.status + (errCode ? '/' + errCode : '') + ', ' + gwMs + ' ms' + corrNote + ')');
    return null;
  }
  if (r.status === 404 || r.status === 422) {
    // Track not found / version mismatch / quality unavailable -> source itself is alive.
    recordSourceAlive('gateway.resolve');
    var gwMissReason = (errCode === 'version_mismatch' || errCode === 'isrc_mismatch' || errCode === 'duration_mismatch')
      ? 'version_mismatch'
      : (errCode === 'quality_unavailable' ? 'not_found' : (r.status === 422 ? 'version_mismatch' : 'not_found'));
    noteFlacReason('gateway', gwMissReason);
    var detailNote = (body && body.detail) ? (' - ' + String(body.detail).slice(0, 80)) : '';
    log('gateway: miss HTTP ' + r.status + ' ' + (errCode || 'miss') + detailNote + ' (' + gwMs + ' ms' + corrNote + ')');
    return null;
  }
  if (r.status < 200 || r.status > 299 || !body) {
    if (sourceHealth.gateway.probing) {
      sourceHealth.gateway.probing = false;
      sourceHealth.gateway.probingUntil = 0;
    }
    log('gateway: HTTP ' + r.status + ' (' + gwMs + ' ms)');
    return null;
  }

  recordSourceAlive('gateway.resolve');
  var fmt = String(body.format || '').toLowerCase();
  if (fmt !== 'flac' && fmt !== 'dash-flac' && fmt !== 'm4a' && fmt !== 'mp3') {
    noteFlacReason('gateway', 'version_mismatch');
    log('gateway: unsupported format ' + fmt);
    return null;
  }
  var manifestStr = (fmt === 'dash-flac' && typeof body.manifest === 'string' && body.manifest.trim()) ? body.manifest.trim() : '';
  var safeMediaUrl = '';
  if (!manifestStr) {
    var rawMediaUrl = body.url || body.grant_url || '';
    safeMediaUrl = resolveGatewayMediaUrl(rawMediaUrl, gw);
    if (!safeMediaUrl) {
      noteFlacReason('gateway', 'version_mismatch');
      log('gateway: refused untrusted media URL');
      return null;
    }
  }
  var headers = { 'User-Agent': UA };
  var isProxy = !!(safeMediaUrl && (safeMediaUrl === gw.origin || safeMediaUrl.indexOf(gw.origin + '/') === 0));
  if (isProxy) {
    headers['Authorization'] = 'Bearer ' + gw.token;
  }
  var delivery = manifestStr ? 'dash' : (isProxy ? 'server-proxy' : 'direct-cdn');
  var srcId = body.source_id ? String(body.source_id).slice(0, 32) : '';
  var qTag = body.quality ? String(body.quality).slice(0, 16) : serverQuality;
  var isLossless = fmt === 'flac' || fmt === 'dash-flac';
  var rawBitDepth = Number(body.bit_depth || body.bitDepth || 0);
  var rawSampleRate = Number(body.sample_rate || body.sampleRate || 0);
  var durMs = Number(body.duration_ms || body.durationMs || 0);
  var provider = String(body.provider || 'Server Gateway').slice(0, 40);
  var isrcOk = !!(body.isrc_matched || body.isrcMatched);
  var normBitrate = normalizeBitrateBps(body.bitrate);
  var specTag = isLossless
    ? ((rawBitDepth > 0 ? rawBitDepth : 16) + '-bit/' + (rawSampleRate > 0 ? rawSampleRate : 44100) + 'Hz')
    : (normBitrate ? Math.round(normBitrate / 1000) + 'kbps' : 'lossy');
  log('gateway: OK ' + fmt.toUpperCase() + ' ' + specTag + ' [' + qTag + ']' + (srcId ? ' via ' + srcId : '') +
    ' (' + provider + ', ' + delivery + ', isrc=' + (isrcOk ? 'yes' : 'no') + ', ' + gwMs + ' ms' + corrNote + ')');
  var entry = {
    format: fmt,
    headers: headers,
    bitrate: normBitrate > 0 ? normBitrate : undefined,
    durationMs: durMs > 0 ? durMs : undefined,
    provider: provider,
    isrcMatched: isrcOk
  };
  if (manifestStr) entry.manifest = manifestStr;
  else entry.url = safeMediaUrl;
  if (isLossless) {
    entry.bitDepth = rawBitDepth > 0 ? rawBitDepth : 16;
    entry.sampleRate = rawSampleRate > 0 ? rawSampleRate : 44100;
  } else {
    if (rawBitDepth > 0) entry.bitDepth = rawBitDepth;
    if (rawSampleRate > 0) entry.sampleRate = rawSampleRate;
    entry.codec = fmt === 'mp3' ? 'mp3' : 'aac';
    entry.mimeType = fmt === 'mp3' ? 'audio/mpeg' : 'audio/mp4';
  }
  return entry;
}

// ── YouTube Music ──────────────────────────────────────────────────────────────────────

var YT_CLIENT = {
  clientName: 'VISIONOS', clientVersion: '1.02', deviceMake: 'Apple',
  deviceModel: 'RealityDevice17,1', osName: 'visionOS', osVersion: '26.5.23O471',
  platform: 'MOBILE', hl: 'en', gl: 'US', utcOffsetMinutes: 0
};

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

function classifyYtAudioFormat(f) {
  var raw = String((f && f.mimeType) || '').toLowerCase();
  var baseMime = raw.split(';')[0].trim();
  if (raw.indexOf('opus') >= 0) {
    return { codec: 'opus', mimeType: baseMime || 'audio/webm', downloadFormat: null };
  }
  if (baseMime === 'audio/mp4') {
    return { codec: 'aac', mimeType: 'audio/mp4', downloadFormat: 'm4a' };
  }
  return null;
}

/** One player answer: { id, ms, format, codec, mimeType, downloadFormat } or null. */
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
  var bestAac = null;
  var bestOpus = null;
  for (var i = 0; i < formats.length; i++) {
    var f = formats[i];
    if (!f || !f.url) continue;
    var kind = classifyYtAudioFormat(f);
    if (!kind) continue;
    if (kind.codec === 'aac') {
      if (!bestAac || (f.bitrate || 0) > (bestAac.bitrate || 0)) bestAac = { f: f, kind: kind };
    } else if (kind.codec === 'opus') {
      if (!bestOpus || (f.bitrate || 0) > (bestOpus.bitrate || 0)) bestOpus = { f: f, kind: kind };
    }
  }
  var picked = bestAac || bestOpus;
  if (!picked) {
    log('youtube: ' + id + ' has ' + formats.length + ' format(s), no AAC/Opus audio');
    return null;
  }
  return {
    id: id,
    title: (j.videoDetails && j.videoDetails.title) || '',
    author: (j.videoDetails && j.videoDetails.author) || '',
    ms: ((j.videoDetails || {}).lengthSeconds || 0) * 1000,
    format: picked.f,
    codec: picked.kind.codec,
    mimeType: picked.kind.mimeType,
    downloadFormat: picked.kind.downloadFormat
  };
}

function stripTopic(author) {
  return String(author || '').replace(/\s*-\s*topic\s*$/i, '').trim();
}

function ytMetaMatch(played, track, isSong) {
  if (titleForbidden(played.title, track.title)) return 0;
  if (!requiredModifierOk(played.title, track.title)) return 0;

  var strict = strictArtistEnabled();
  var wantTitle = coreTitle(track.title || '');
  var tOk = !played.title || !wantTitle || titleOk(played.title, track.title, track.artist);
  var wantArtist = track.artist || '';
  var aOk = true;
  if (played.author && wantArtist) {
    var mine = artists(wantArtist);
    var theirs = artists(stripTopic(played.author));
    var artistMatch = sameArtist(mine, theirs);
    var artistInTitle = false;
    if (!artistMatch && played.title) {
      var dashMatch = String(played.title).match(/^(.+?)\s+[-–—]\s+(.+)$/);
      var prefixNorm = dashMatch ? norm(dashMatch[1]) : '';
      var creditNorms = extractParenCredits(played.title);
      for (var i = 0; i < mine.length; i++) {
        if ((prefixNorm && sameArtist([mine[i]], [prefixNorm])) ||
            (creditNorms.length && sameArtist([mine[i]], creditNorms))) {
          artistInTitle = true;
          break;
        }
      }
    }
    aOk = artistMatch || artistInTitle;
  }

  var bothDurationsKnown = !!(played.ms > 0 && track.durationMs > 0);
  var scriptDiffTitle = hasNonLatin(track.title) !== hasNonLatin(played.title);
  var scriptDiffArtist = !!(played.author && wantArtist && (hasNonLatin(wantArtist) !== hasNonLatin(played.author)));

  // Reject foreign artist BEFORE ranking when strict_artist is enabled.
  if (strict && played.author && wantArtist && !aOk) {
    if (isSong && scriptDiffArtist && tOk && bothDurationsKnown && nearMs(played.ms, track.durationMs)) {
      return 2;
    }
    return 0;
  }

  if (strict && missingRequestedFeat(track.title, played.title, stripTopic(played.author))) {
    return 0;
  }

  if (tOk && aOk) return 3;

  if (isSong && (scriptDiffTitle || scriptDiffArtist)) {
    if (!scriptDiffTitle && tOk) return 2;
    if (scriptDiffTitle && aOk && bothDurationsKnown && nearMs(played.ms, track.durationMs)) return 2;
  }

  var baseLen = norm(coreNoFeat(track.title || '')).length;
  if (!strict && tOk && baseLen >= 5) return 1;
  return 0;
}

function ytFile(found, wide, tier) {
  return {
    url: found.format.url,
    format: found.downloadFormat || 'opus',
    codec: found.codec || 'aac',
    mimeType: found.mimeType || 'audio/mp4',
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
    var near = !played.ms || !track.durationMs || nearMs(played.ms, track.durationMs);
    var gap = (played.ms && track.durationMs) ? Math.abs(played.ms - track.durationMs) : 0;
    var aExact = artistSetExact(artists(track.artist || ''), artists(stripTopic(played.author))) ? 1 : 0;
    if (tier === 3 && near && aExact && played.ms > 0 && track.durationMs > 0 && gap <= 2000) {
      log('youtube: ' + played.codec.toUpperCase() + ' ' + Math.round((played.format.bitrate || 0) / 1000) + ' kbps');
      return [ytFile(played, false, tier)];
    }
    var wide = wideMs(played.ms, track.durationMs);
    if (!wide && !near) {
      log('youtube: ' + cand.id + ' is ' + Math.round(played.ms / 1000) + ' s, not ' +
        Math.round((track.durationMs || 0) / 1000) + ' s');
      continue;
    }
    if (tier === 2 && (!played.ms || !track.durationMs || !nearMs(played.ms, track.durationMs))) continue;
    if (tier === 1 && played.ms && track.durationMs && played.ms < track.durationMs - 6000) continue;
    var rank = tier * 20 + (near ? 2 : 0) + aExact;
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
    log('youtube: ' + cands[0].found.codec.toUpperCase() + ' ' + Math.round((cands[0].found.format.bitrate || 0) / 1000) + ' kbps');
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

function score(file, want) {
  var lossless = file.format === 'flac' || file.format === 'dash-flac';
  var depth = file.bitDepth || 16;
  var kbps = normalizeBitrateBps(file.bitrate) / 1000;
  var lossyWanted = (want === 'small' || want === 'lossy' || want === 'medium' || want === 'aac320');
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

function pickOutageOutcome(enabledSources) {
  var t = now();
  for (var i = 0; i < enabledSources.length; i++) {
    var name = enabledSources[i];
    var issue = callSourceIssues[name] || null;
    var h = sourceHealth[name];
    var activeFromHealth = h && (
      t < h.rateLimitedUntil ? 'rate-limited' :
      (t < h.downUntil ? (h.lastErrorKind || 'server') :
      (h.probing && t < h.probingUntil ? (h.lastErrorKind || 'server') : null))
    );
    var kind = (issue && issue.kind) || activeFromHealth;
    if (!kind) continue;
    var status = (issue && issue.status) || (h && h.lastStatus) || 0;
    var reason = (issue && issue.reason) || (h && h.lastReason) || defaultReasonFor(kind, status, name);
    var label = name === 'qobuz' ? 'Qobuz' : 'Server Gateway';
    var suffix = status ? (' (' + status + ')') : '';
    if (kind === 'rate-limited') {
      var retryMs = (issue && issue.retryAfterMs) || (h && h.rateLimitedUntil > t ? Math.max(5000, h.rateLimitedUntil - t) : 60000);
      return { outcome: 'rate-limited', reason: 'rate_limited', retryAfterMs: retryMs, detail: label + ': rate_limited' + suffix };
    }
    if (kind === 'auth' && name === 'gateway') {
      var authReason = (reason === 'device_revoked' || reason === 'session_expired') ? reason : 'session_expired';
      return { outcome: 'sign-in', reason: authReason, detail: label + ': ' + authReason + suffix };
    }
    if (kind === 'network') {
      return { outcome: 'network', reason: 'network_error', detail: label + ': network_error' + suffix };
    }
    var waitS = (issue && issue.retryAfterMs) || (h && h.downUntil > t ? Math.max(5000, h.downUntil - t) : 60000);
    return { outcome: 'server-down', reason: 'service_unavailable', retryAfterMs: waitS, detail: label + ': service_unavailable' + suffix };
  }
  return null;
}

function isFlacFile(f) {
  return !!f && (f.format === 'flac' || f.format === 'dash-flac');
}

function lookupDeezerIsrc(normTrack, artistStr) {
  var r = get({
    what: 'deezer.find',
    url: DEEZER_API + '/search?q=' +
      encodeURIComponent(coreTitle(normTrack.title || '') + ' ' + artistStr) + '&limit=25',
    timeout: 3500
  });
  return parseDeezerIsrc(r, normTrack, artistStr);
}

function parseDeezerIsrc(answer, normTrack, artistStr) {
  if (!answer) return '';
  var dz = jsonOf(answer);
  var rows = (dz && dz.data) || [];
  var lead = artists(artistStr);
  for (var i = 0; i < rows.length; i++) {
    var row = rows[i];
    if (!row || !row.id || !row.isrc) continue;
    if (!titleOk(row.title, normTrack.title, normTrack.artist)) continue;
    if (!sameArtist(lead, artists((row.artist && row.artist.name) || ''))) continue;
    if (!nearMs(msFrom(row), normTrack.durationMs)) continue;
    return String(row.isrc);
  }
  return '';
}

function ytSearchSpec(normTrack, artistStr, isAudio) {
  return {
    what: 'youtube.search', method: 'POST',
    url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
    headers: ytHeaders(),
    body: {
      context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
      query: coreTitle(normTrack.title || '') +
        (artistStr ? ' ' + artistStr.split(',')[0] : ''),
      params: 'EgWKAQIIAWoKEAkQChAFEAMQBA=='
    },
    timeout: isAudio ? 7000 : 12000
  };
}

function ytVisitorSpec(isAudio) {
  return {
    what: 'youtube.visitor', method: 'POST',
    url: MUSIC + '/youtubei/v1/visitor_id?prettyPrint=false',
    headers: ytHeaders(),
    body: { context: { client: YT_CLIENT } },
    timeout: isAudio ? 5000 : 7000
  };
}

function files(track, opts) {
  opts = opts || {};
  var isAudio = opts.mode === 'audio';
  var skipQobuz = !!opts.skipQobuz;
  var skipGateway = !!opts.skipGateway;
  activeBudgetMs = isAudio ? AUDIO_BUDGET_MS : BUDGET_MS;
  startedAt = now();
  callQuotaHit = false;
  callNetErrors = 0;
  callAnswered = false;
  callSourceIssues = {};
  callFlacReasons = {};
  visitorRefreshedThisCall = false;
  pruneReqs();
  if (reqTimes.length >= 108) {
    var waitMs = Math.max(5000, 61000 - (now() - reqTimes[0]));
    log('pacing: ' + reqTimes.length + ' req/min, waiting ' + Math.round(waitMs / 1000) + ' s');
    return { outcome: 'rate-limited', reason: 'rate_limited', retryAfterMs: waitMs, detail: 'rate_limited: pacing HTTP quota' };
  }

  var want = String((track && track.quality) || 'cd');
  var mediumWanted = (want === 'medium' || want === 'aac320');
  var lossyWanted = (want === 'small' || want === 'lossy' || mediumWanted);
  var sourceMode = String((track && track.sourceMode) || 'auto').trim().toLowerCase();
  if (sourceMode !== 'server_only' && sourceMode !== 'phone_only') sourceMode = 'auto';
  var gw = gatewayConfig();
  var qobuzEnabled = !skipQobuz && !lossyWanted && (isAudio || sourceMode !== 'server_only');
  var gatewayEnabled = !!gw && !skipGateway && (!lossyWanted || mediumWanted) && (isAudio || sourceMode !== 'phone_only');
  var qobuzAvail = qobuzEnabled && isSourceAvailable('qobuz');
  var gatewayAvail = gatewayEnabled && isSourceAvailable('gateway');

  var isrc = String((track && track.isrc) || '').trim();
  var ytmVideoId = parseYtmVideoId(track);
  var artistStr = (track && track.artist)
    ? String(track.artist)
    : ((track && Array.isArray(track.artists) && track.artists.length) ? track.artists.join(', ') : '');
  var normTrack = Object.assign({}, track || {}, { artist: artistStr });
  var needIsrc = !isrc && isSourceAvailable('deezer') && (qobuzAvail || gatewayAvail);
  var needVisitor = !visitor || (now() - visitorAt) >= 1800000;

  var out = [];
  var ytSearchAnswer = null;
  var titleQuery = coreTitle(normTrack.title || '');

  if (isAudio) {
    // Playback preserves parallel Deezer + YTM pre-flight for lowest time-to-first-audio.
    var round = [
      needIsrc ? { what: 'deezer.find',
        url: DEEZER_API + '/search?q=' +
          encodeURIComponent(titleQuery + ' ' + artistStr) + '&limit=25',
        timeout: 3500 } : null,
      ytmVideoId
        ? (needVisitor ? ytVisitorSpec(true) : null)
        : ytSearchSpec(normTrack, artistStr, true)
    ];
    var answers = getAll(round);
    if (answers[1]) visitorFrom(textOf(answers[1]));
    ytSearchAnswer = answers[1];
    if (!isrc && answers[0]) isrc = parseDeezerIsrc(answers[0], normTrack, artistStr);

    if (qobuzAvail && left() >= 4000) {
      var qobuzStream = qobuzFetchFlac(normTrack, isrc, want);
      if (qobuzStream) out.push(qobuzStream);
    }
    if (gatewayAvail && !out.length && left() >= 3000) {
      var gwStream = gatewayFetchFlac(normTrack, isrc, want, gw, true);
      if (gwStream) out.push(gwStream);
    }
  } else if (!lossyWanted) {
    // Explicit server-only mode without a configured gateway must NOT fall back to phone/YTM.
    if (sourceMode === 'server_only' && !gw) {
      log((normTrack.title || '?') + ': server_only requested but gateway is not configured');
      return {
        outcome: 'server-down',
        reason: 'server_unconfigured',
        detail: 'Сервер Orpheus не настроен для режима «Только сервер»'
      };
    }
    // Strict FLAC download order: ZERO YouTube search before FLAC sources are checked!
    if (needIsrc) {
      isrc = lookupDeezerIsrc(normTrack, artistStr);
    }
    if (!gw && sourceMode !== 'phone_only') {
      log('gateway: skipped (not configured)');
    }
    if (gatewayEnabled && left() >= 3000) {
      var owned = gatewayFetchFlac(normTrack, isrc, want, gw, false);
      if (owned) out.push(owned);
    }
    var hasFlacAfterGw = out.some(isFlacFile);
    if (!hasFlacAfterGw && qobuzEnabled && left() >= 4000) {
      if (gatewayEnabled) log('gateway: no FLAC -> fallback to local Qobuz');
      var qobuzHit = qobuzFetchFlac(normTrack, isrc, want);
      if (qobuzHit) out.push(qobuzHit);
    }
    var hasFlacDl = out.some(isFlacFile);
    if (!hasFlacDl && ytmVideoId && left() >= 4500) {
      var cleanOembedTitle = recoverTitleViaOembed(normTrack, ytmVideoId);
      if (cleanOembedTitle) {
        log('youtube.oembed: recovering Content-ID title "' + normTrack.title + '" -> "' + cleanOembedTitle + '"');
        var retryTrack = Object.assign({}, normTrack, { title: cleanOembedTitle });
        if (gatewayEnabled && left() >= 3000) {
          var gwRetry = gatewayFetchFlac(retryTrack, isrc, want, gw, false);
          if (gwRetry) out.push(gwRetry);
        }
        if (!out.some(isFlacFile) && qobuzEnabled && left() >= 4000) {
          var qRetry = qobuzFetchFlac(retryTrack, isrc, want);
          if (qRetry) out.push(qRetry);
        }
        hasFlacDl = out.some(isFlacFile);
      }
    }
    if (hasFlacDl) {
      out.sort(function (a, b) {
        var d = score(b, want) - score(a, want);
        if (d !== 0) return d;
        return (b.isrcMatched ? 1 : 0) - (a.isrcMatched ? 1 : 0);
      });
      log((normTrack.title || '?') + ': ' + out.length + ' file(s) — ' +
        out.map(function (f) { return f.provider; }).join(', ') +
        ', isrc=' + (isrc || '-') + ' (' + Math.round(now() - startedAt) + ' ms)');
      return { files: out.slice(0, 10) };
    }

    var enabledFlac = [];
    if (gatewayEnabled) enabledFlac.push('gateway');
    if (qobuzEnabled) enabledFlac.push('qobuz');
    var outage = pickOutageOutcome(enabledFlac);
    if (outage) {
      log((normTrack.title || '?') + ': FLAC outage (' + outage.outcome + '/' + outage.reason + ': ' + outage.detail + ')');
      return outage;
    }

    if (sourceMode === 'server_only') {
      var srvReason = pickConfirmedFlacReason(['gateway']);
      log((normTrack.title || '?') + ': server_only FLAC unavailable (' + srvReason + '), no phone fallback');
      return {
        outcome: 'quality-unavailable',
        reason: srvReason,
        detail: 'Сервер Orpheus не выдал FLAC (' + srvReason + ')'
      };
    }

    if (isSkipWhenNoFlac(normTrack)) {
      var confirmedReason = pickConfirmedFlacReason(enabledFlac);
      log((normTrack.title || '?') + ': FLAC unavailable (' + confirmedReason + '), skipped by policy');
      return {
        outcome: 'quality-unavailable',
        reason: confirmedReason,
        available: ['small'],
        detail: 'FLAC unavailable (' + confirmedReason + '); skipped'
      };
    }

    // Confirmed FLAC absence in normal mode: only NOW query YouTube Music.
    if (ytmVideoId) {
      if (needVisitor) visitorFrom(textOf(get(ytVisitorSpec(false))));
    } else {
      ytSearchAnswer = get(ytSearchSpec(normTrack, artistStr, false));
      if (ytSearchAnswer) visitorFrom(textOf(ytSearchAnswer));
    }
  } else if (mediumWanted) {
    // 320 kbps (MP3/AAC): ask server gateway only (maps to 'aac320'); never silently substitute FLAC.
    if (sourceMode === 'server_only' && !gw) {
      log((normTrack.title || '?') + ': server_only requested for 320 but gateway is not configured');
      return {
        outcome: 'server-down',
        reason: 'server_unconfigured',
        detail: 'Сервер Orpheus не настроен для режима «Только сервер»'
      };
    }
    if (needIsrc) {
      isrc = lookupDeezerIsrc(normTrack, artistStr);
    }
    if (!gw && sourceMode !== 'phone_only') {
      log('gateway: skipped (not configured)');
    }
    if (gatewayEnabled && left() >= 3000) {
      var med = gatewayFetchFlac(normTrack, isrc, want, gw, false);
      if (med && !isFlacFile(med)) {
        log((normTrack.title || '?') + ': 320 file — ' + med.provider + ' (' + med.format + '), isrc=' + (isrc || '-') + ' (' + Math.round(now() - startedAt) + ' ms)');
        return { files: [med] };
      }
      if (med && isFlacFile(med)) {
        log('gateway: refused FLAC substitution for 320 request');
      }
    }
    if (sourceMode === 'server_only') {
      var medOutageOnly = pickOutageOutcome(['gateway']);
      if (medOutageOnly) return medOutageOnly;
      return {
        outcome: 'quality-unavailable',
        reason: pickConfirmedFlacReason(['gateway']),
        detail: 'Сервер Orpheus не выдал 320 кбит/с'
      };
    }
    if (gatewayEnabled) log('gateway: no 320 -> fallback to YouTube Music');
    if (ytmVideoId) {
      if (needVisitor) visitorFrom(textOf(get(ytVisitorSpec(false))));
    } else {
      ytSearchAnswer = get(ytSearchSpec(normTrack, artistStr, false));
      if (ytSearchAnswer) visitorFrom(textOf(ytSearchAnswer));
    }
  } else {
    // Compressed audio requested directly: skip FLAC sources and go straight to YouTube Music.
    if (ytmVideoId) {
      if (needVisitor) visitorFrom(textOf(get(ytVisitorSpec(false))));
    } else {
      ytSearchAnswer = get(ytSearchSpec(normTrack, artistStr, false));
      if (ytSearchAnswer) visitorFrom(textOf(ytSearchAnswer));
    }
  }

  // Fallback audio: YouTube Music
  var yts = [];
  if (ytmVideoId) {
    if (!isAudio || !out.length || lossyWanted) {
      if (!visitor) visitorAsk();
      var directYt = left() >= 3500 ? ytPlayer(ytmVideoId) : null;
      if (directYt) {
        log('youtube: direct ' + ytmVideoId + ' ' + directYt.codec.toUpperCase() + ' ' + Math.round((directYt.format.bitrate || 0) / 1000) + ' kbps');
        yts.push(ytFile(directYt, false, 3));
      }
    }
  } else if (!isAudio || !out.length || lossyWanted) {
    yts = ytFromAnswer(ytSearchAnswer, normTrack, false, out.length ? 1 : 4);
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
    // download-source only accepts flac, dash-flac, m4a, mp3: never mislabel Opus/WebM as m4a/AAC.
    if (!isAudio && yf.format !== 'm4a' && yf.format !== 'mp3') {
      log('youtube: skipping ' + (yf.codec || yf.format) + ' stream in download-source (not m4a/AAC)');
      continue;
    }
    delete yf._id;
    delete yf._tier;
    delete yf._near;
    out.push(yf);
  }

  out.sort(function (a, b) {
    var d = score(b, want) - score(a, want);
    if (d !== 0) return d;
    return (b.isrcMatched ? 1 : 0) - (a.isrcMatched ? 1 : 0);
  });

  log((normTrack.title || '?') + ': ' + out.length + ' file(s) — ' +
    (out.length ? out.map(function (f) { return f.provider; }).join(', ') : 'nothing matched') +
    ', isrc=' + (isrc || '-') + ' (' + Math.round(now() - startedAt) + ' ms)');

  if (!out.length && mediumWanted && gatewayEnabled) {
    var medOutage = pickOutageOutcome(['gateway']);
    if (medOutage) return medOutage;
  }
  if (!out.length && callQuotaHit) {
    return { outcome: 'rate-limited', reason: 'rate_limited', retryAfterMs: 30000, detail: 'rate_limited: HTTP quota reached' };
  }
  if (!out.length && callNetErrors > 0 && !callAnswered) {
    return { outcome: 'network', reason: 'network_error', detail: 'network_error: sources unreachable' };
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
  var skipGateway = recent && rec.provider !== 'Qobuz' && rec.provider !== 'YouTube Music' && rec.provider !== 'YouTube (other cut)';
  if (skipQobuz || skipGateway) delete recentAudioPick[trackKey];

  var res = files(Object.assign({}, t, { quality: t.quality || 'hi-res' }), {
    mode: 'audio',
    skipQobuz: skipQobuz,
    skipGateway: skipGateway
  });
  if (res && res.outcome) return null;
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
      source: best.provider || 'Server Gateway'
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
      source: best.provider || 'Qobuz'
    };
  }
  var kbps = normalizeBitrateBps(best.bitrate) ? Math.round(normalizeBitrateBps(best.bitrate) / 1000) : 0;
  var codec = best.codec || (best.format === 'mp3' ? 'mp3' : 'aac');
  var mimeType = best.mimeType || (best.format === 'mp3' ? 'audio/mpeg' : (codec === 'opus' ? 'audio/webm' : 'audio/mp4'));
  var providerName = best.provider || 'YouTube Music';
  var label = codec === 'opus'
    ? ('YouTube Music (Opus)' + (kbps ? ' · ' + kbps + ' kbit/s' : ''))
    : (providerName + (kbps ? ' · ' + kbps + ' kbit/s' : ''));
  return {
    url: best.url,
    headers: best.headers || {},
    mimeType: mimeType,
    durationMs: dur,
    expiresInMs: 60 * 60 * 1000,
    codec: codec,
    source: label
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

try {
  myspoti.on('online', function (e) {
    if (!e || e.online !== false) resetSourcesOnNetworkRecovery();
  });
} catch (e) { /* older host without online event */ }

myspoti.on('setting', function (e) {
  if (!e) return;
  if (e.key === 'gateway_url' || e.key === 'gateway_token') {
    resetSourceHealth('gateway');
    return;
  }
  if (e.key !== 'check') return;
  activeBudgetMs = BUDGET_MS;
  startedAt = now();
  visitorRefreshedThisCall = false;
  var lines = [];

  var gw = gatewayConfig();
  if (!gw) {
    lines.push('Сервер Orpheus: не подключён');
  } else {
    lastHttpCode = 0;
    var gr = get({ what: 'probe.gateway',
      url: gw.baseUrl + '/v1/status',
      headers: { 'Authorization': 'Bearer ' + gw.token, 'Accept': 'application/json', 'User-Agent': UA },
      timeout: 5000 });
    var gCode = lastHttpCode;
    var gj = jsonOf(gr);
    if (gj && gj.ok) {
      resetSourceHealth('gateway');
      var srcList = Array.isArray(gj.sources) ? gj.sources : [];
      var activeFlac = srcList.filter(function (s) {
        return s.state === 'connected' && Array.isArray(s.capabilities) &&
          s.capabilities.some(function (c) { return String(c).toLowerCase() === 'flac'; });
      }).length;
      var active320 = srcList.filter(function (s) {
        return s.state === 'connected' && Array.isArray(s.capabilities) &&
          s.capabilities.some(function (c) {
            var lc = String(c).toLowerCase();
            return lc === 'mp3-320' || lc === 'aac320';
          });
      }).length;
      if (activeFlac > 0) {
        lines.push('Сервер Orpheus: работает (FLAC-источников: ' + activeFlac + (active320 > 0 ? ', 320 кбит/с' : '') + ')');
      } else {
        lines.push('Сервер Orpheus: работает, но источники FLAC не подключены');
      }
    } else if (gCode === 401 || gCode === 403) {
      lines.push('Сервер Orpheus: нет доступа (нужно переподключение)');
    } else if (gCode === 429) {
      lines.push('Сервер Orpheus: временно ограничен (HTTP 429)');
    } else if (gCode >= 300) {
      lines.push('Сервер Orpheus: ошибка сервера (HTTP ' + gCode + ')');
    } else {
      lines.push('Сервер Orpheus: не отвечает');
    }
  }

  lastHttpCode = 0;
  var qr = get({ what: 'probe.qobuz',
    url: QOBUZ_API + '/qobuz/search/tracks?q=test&limit=1',
    headers: { 'User-Agent': UA, 'Accept': 'application/json' }, timeout: 8000 });
  var qCode = lastHttpCode;
  var qj = jsonOf(qr);
  if (qj && qj.tracks && Array.isArray(qj.tracks.items)) resetSourceHealth('qobuz');
  var qStatus = (qj && qj.tracks && Array.isArray(qj.tracks.items)) ? 'каталог доступен'
    : (qr ? 'отвечает, но не готов' : (qCode >= 300 ? 'ошибка (HTTP ' + qCode + ')' : 'не отвечает'));
  lines.push('Локальный Qobuz: ' + qStatus);

  var ys = get({ what: 'probe.youtube', method: 'POST',
    url: MUSIC + '/youtubei/v1/search?prettyPrint=false',
    headers: ytHeaders(),
    body: { context: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20250101.01.00', hl: 'en', gl: 'US' } },
      query: 'test', params: 'EgWKAQIIAWoKEAkQChAFEAMQBA==' },
    timeout: 10000 });
  var found = ytIds(textOf(ys));
  lines.push('YouTube Music: ' + (found.length ? 'работает' : 'не отвечает'));
  if (!visitor) visitorFrom(textOf(ys));

  log('sources: ' + lines.join(' | '));
  try { myspoti.notify(lines.join('\n')); } catch (err) { /* an older host */ }
});
