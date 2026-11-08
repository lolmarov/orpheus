// Lossless sources for Myspoti: Qobuz, then Tidal, with a fall-down in quality.
//
// Two rules this file is built around.
//
// 1. Hand back the song the user asked for, never a different recording of it. Every
//    candidate is checked twice — same artist, same length — so a cover by someone else is
//    dropped even when it is the only thing a service has.
// 2. Try the quality the user asked for first, then step down: FLAC 24 → FLAC 16 → AAC 320.
//    A song in a worse quality beats no song. The app takes the list in order and keeps the
//    first file that passes its own checks, so the cascade is just the order of this list.

var KEY = 'ak_8e3f1a7c2b5d9e4f0a6c3b8d1e5f2a9c7b4d0e6f';
var QOBUZ = 'https://qobuz.anandserver.cfd';
var TIDAL = 'https://tidal.anandserver.cfd';
var DEEZER = 'https://deezer.anandserver.cfd';

// Spotify's length is what the app checks the saved file against; a service copy that runs
// further than this from it is another version (a live take, an extended mix).
var LENGTH_SLACK_MS = 12000;

// The app kills a download hook after 30 s and treats a cut-off call as a network failure, which
// sets the whole extension aside for minutes — every later download then fails at once, with no
// request at all. So the extension keeps its own budget well under that, and stops asking services
// that are slow instead of losing the whole call.
var BUDGET_MS = 27000;
var startedAt = 0;

function timeLeft() {
  return BUDGET_MS - (new Date().getTime() - startedAt);
}

function canAsk() {
  return timeLeft() > 1200;
}

// A service that timed out is not asked again for a few minutes: on a thousand-song list that
// would cost a timeout per song for nothing. It is tried again once the time is up.
var DEAD_MS = 90000;
// One timeout is not proof: a tunnel at that moment can swallow one request and answer the next.
var DEAD_STRIKES = 3;

function deadUntil(name) {
  try {
    return Number(myspoti.storage.get('dead:' + name) || 0) || 0;
  } catch (e) {
    return 0;
  }
}

function strikes(name) {
  try {
    return Number(myspoti.storage.get('strikes:' + name) || 0) || 0;
  } catch (e) {
    return 0;
  }
}

function markDead(name) {
  var n = strikes(name) + 1;
  try {
    if (n < DEAD_STRIKES) {
      myspoti.storage.set('strikes:' + name, String(n));
      return;
    }
    myspoti.storage.set('strikes:' + name, '0');
    myspoti.storage.set('dead:' + name, String(new Date().getTime() + DEAD_MS));
  } catch (e) {
    // No storage permission: asking again is only slower, not wrong.
  }
}

function markAlive(name) {
  try {
    if (strikes(name)) myspoti.storage.set('strikes:' + name, '0');
    if (deadUntil(name)) myspoti.storage.remove('dead:' + name);
  } catch (e) {
    // same
  }
}

/**
 * One request: its timeout is what is left of the budget, so a slow network gets the whole time
 * instead of a fixed 5 s that a phone behind a tunnel cannot meet (seen in a report: three
 * services, `Read timed out`, every song; the same call took 5.5 s just for `/status`).
 */
function httpGet(name, url) {
  var left = timeLeft() - 800;
  if (left < 1500) throw new Error('budget spent');
  var timeout = Math.min(20000, left);
  var r = myspoti.http.get(url, { headers: { 'X-API-Key': KEY }, timeout: timeout });
  if (!r.ok) {
    if (!r.status) {
      markDead(name);
      throw new Error('no answer');
    }
  } else {
    markAlive(name);
  }
  return r;
}

function norm(s) {
  return String(s == null ? '' : s)
    .toLowerCase()
    .replace(/[\u2018\u2019\u02bc]/g, "'")
    .replace(/&/g, ' and ')
    // Punctuation only: a Japanese or Korean title used to be stripped to nothing by a
    // latin-cyrillic whitelist, and an empty title then matched any song.
    .replace(/[.,!?;:()\[\]{}"'`~@#$%^*+=|\\\/<>_\-]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

// "A, B feat. C" is three artists, and any of them matching is enough: the song is by the
// same people even when the services list the order or the guests differently.
function artistList(s) {
  var raw = String(s == null ? '' : s);
  var parts = raw.split(/\s*(?:,|;|\/|&|\bfeat\.?|\bft\.?|\bfeaturing\b|\bwith\b|\bx\b|\bvs\.?\b)\s*/i);
  var out = [];
  for (var i = 0; i < parts.length; i++) {
    var n = norm(parts[i]);
    if (n && n !== 'and' && out.indexOf(n) < 0) out.push(n);
  }
  return out;
}

function sameArtist(trackNames, candidateNames) {
  for (var i = 0; i < trackNames.length; i++) {
    for (var j = 0; j < candidateNames.length; j++) {
      if (trackNames[i] === candidateNames[j]) return true;
      // "Falcom Sound Team jdk" against "Falcom Sound Team jdk (2)": one starts the other.
      if (trackNames[i].length > 3 && candidateNames[j].indexOf(trackNames[i]) === 0) return true;
      if (candidateNames[j].length > 3 && trackNames[i].indexOf(candidateNames[j]) === 0) return true;
    }
  }
  return false;
}

function closeEnough(ms, wanted) {
  if (!wanted || wanted <= 0) return true;
  if (!ms || ms <= 0) return true; // a service that does not say: left to the app's own check
  return Math.abs(ms - wanted) <= LENGTH_SLACK_MS;
}

// The title without the parts that do not identify the recording: "(Remastered 2011)",
// "[Live]", "- Single Version". Keeping the parenthesised words makes the search miss
// the very track it is looking for.
function coreTitle(title) {
  return String(title == null ? '' : title)
    .replace(/\s*[\(\[][^\)\]]*[\)\]]\s*/g, ' ')
    .replace(/\s*-\s*(remaster(ed)?|single version|album version|radio edit|live|mono|stereo|explicit|deluxe).*$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
}

// The same title, allowing one side to carry a suffix the other does not: "Beautiful, Dirty, Rich -
// Remix" against "Beautiful, Dirty, Rich". Only a fallback — the length has to agree within 2.5 s.
function baseTitle(t) {
  return norm(String(t == null ? '' : t)
    .replace(/\s*[\(\[][^\)\]]*[\)\]]\s*/g, ' ')
    .replace(/\s+-\s+.*$/, ' ')
    .replace(/\s+(feat\.?|ft\.?|featuring)\s+.*$/i, ' ')
    .replace(/\s+/g, ' ')
    .trim());
}

function looseTitle(found, wanted) {
  var a = baseTitle(found);
  var b = baseTitle(wanted);
  if (!a || !b) return false;
  return a === b;
}

// A recording that is not the song, when the song asked for is the plain one: a karaoke track,
// a "less vocal" take, a remix, a slowed re-upload. They share the title and often the length,
// so neither the artist nor the duration check catches them — only the title can.
var NOT_THE_SONG = [
  'instrumental', 'karaoke', 'less vocal', 'off vocal', 'backing track', 'acapella',
  'cover', 'tribute', 'slowed', 'reverb', 'nightcore', 'sped up', '8d audio',
  'remix', 'live', 'acoustic', 'demo', 'full ver', 'short ver', 'tv size', 'piano ver'
];

function titleOk(found, wanted) {
  var f = ' ' + norm(found) + ' ';
  var w = ' ' + norm(wanted) + ' ';
  if (!w.trim() || !f.trim()) return true;
  // The title itself must be the same song. Without this the only filter was the search engine's
  // own ranking: a search by artist returned the whole album, and "Pandora, the Last Battle" was
  // saved as "School Days".
  if (w.trim() !== f.trim()) {
    var wWords = w.trim().split(' ');
    var fWords = f.trim().split(' ');
    var hit = 0;
    for (var wi = 0; wi < wWords.length; wi++) {
      if (wWords[wi] && fWords.indexOf(wWords[wi]) >= 0) hit++;
    }
    var share = wWords.length ? hit / wWords.length : 0;
    // One title inside the other ("School Days" in "School Days (From Persona)"), or nearly all
    // of its words present: a re-titled release of the same recording still counts.
    var inside = f.indexOf(w) >= 0 || w.indexOf(f) >= 0;
    if (!inside && share < 0.7) return false;
  }
  for (var i = 0; i < NOT_THE_SONG.length; i++) {
    var word = ' ' + NOT_THE_SONG[i] + ' ';
    // Asked for this very version (a cover, a karaoke track, a slowed edit): it is the song
    // the user wants, not a stand-in for another one.
    if (w.indexOf(word) >= 0) continue;
    // Whole words only: "live" must not match "Deliverance", "cover" must not match "Discovery".
    if (f.indexOf(word) >= 0) return false;
  }
  return true;
}

function allowed(key) {
  return myspoti.settings.get(key) !== false;
}

// ── Qobuz ────────────────────────────────────────────────────────────────────────────────
// Answers one object for an ISRC and {results: [...]} for a name search.

function qobuzCandidates(track) {
  if (!allowed('qobuz')) return [];
  var wanted = String(track.durationMs || 0);
  var mine = artistList(track.artist || '');
  var strict = myspoti.settings.get('strict_artist') !== false;
  var isrc = String(track.isrc || '').trim();
  var out = [];
  var seen = {};

  function consider(row, byIsrc) {
    if (!row || !row.track_id) return;
    var id = String(row.track_id);
    if (seen[id]) return;
    var theirs = artistList(row.artist || '');
    if (strict && mine.length && theirs.length && !sameArtist(mine, theirs)) return;
    if (!titleOk(row.title, track.title)) return;
    if (!closeEnough(row.duration_ms, wanted)) return;
    seen[id] = true;
    out.push({
      provider: 'Qobuz',
      id: id,
      url: QOBUZ + '/api/stream/' + id,
      format: 'flac',
      bitDepth: row.bitDepth || 16,
      sampleRate: row.sampleRate || 44100,
      isrcMatched: byIsrc
    });
  }

  if (isrc) {
    var exact = httpGet('qobuz', QOBUZ + '/api/search/isrc/' + encodeURIComponent(isrc));
    if (exact.ok) {
      var one = exact.json();
      if (one && one.track_id) consider(one, true);
    }
  }

  if (!out.length) {
    var title = coreTitle(track.title || '');
    var artist = artistList(track.artist || '')[0] || '';
    var queries = [];
    if (title && artist) queries.push([title, artist]);
    if (title) queries.push([title, '']);
    for (var q = 0; q < queries.length && !out.length; q++) {
      var url = QOBUZ + '/api/search?title=' + encodeURIComponent(queries[q][0]) + '&limit=10';
      if (queries[q][1]) url += '&artist=' + encodeURIComponent(queries[q][1]);
      var r = httpGet('qobuz', url);
      if (!r.ok) continue;
      var body = r.json();
      var rows = (body && body.results) || [];
      for (var i = 0; i < rows.length; i++) consider(rows[i], false);
    }
  }
  return out;
}

// ── Tidal ────────────────────────────────────────────────────────────────────────────────
// An ISRC lookup answers ONE object, a name search {data: {items: [...]}}; both lead to the
// track id the stream endpoint wants.

function tidalRow(row, byIsrc) {
  if (!row) return null;
  var id = row.track_id || row.id;
  if (!id) return null;
  var artist = row.artist;
  var name = typeof artist === 'string' ? artist : (artist && artist.name) || '';
  if (!name && row.artists && row.artists.length) {
    var first = row.artists[0];
    name = typeof first === 'string' ? first : (first && first.name) || '';
  }
  var ms = row.duration_ms || (row.duration ? row.duration * 1000 : 0);
  var tags = (row.mediaMetadata && row.mediaMetadata.tags) || row.mediaMetadataTags || [];
  var hires = false;
  for (var i = 0; i < tags.length; i++) if (String(tags[i]).indexOf('HIRES') >= 0) hires = true;
  return {
    provider: 'Tidal',
    id: String(id),
    title: row.title || '',
    artist: name,
    durationMs: ms,
    bitDepth: row.bitDepth || (hires ? 24 : 16),
    sampleRate: row.sampleRate || 44100,
    isrcMatched: byIsrc
  };
}

function tidalCandidates(track) {
  if (!allowed('tidal')) return [];
  var wanted = String(track.durationMs || 0);
  var mine = artistList(track.artist || '');
  var strict = myspoti.settings.get('strict_artist') !== false;
  var isrc = String(track.isrc || '').trim();
  var rows = [];

  if (isrc) {
    var exact = httpGet('tidal', TIDAL + '/api/search/isrc/' + encodeURIComponent(isrc));
    if (exact.ok) {
      var one = exact.json();
      // One object for an ISRC; a list only if the service ever answers that way.
      if (one && one.track_id) {
        var single = tidalRow(one, true);
        if (single) rows.push(single);
      } else if (Array.isArray(one)) {
        for (var a = 0; a < one.length; a++) {
          var c0 = tidalRow(one[a], true);
          if (c0) rows.push(c0);
        }
      }
    }
  }

  // Tidal's own `/search/` does not answer any more (measured: 60 s, zero bytes, twice), so only
  // the ISRC lookup is used. Asking a dead endpoint costs the whole budget and finds nothing.
  if (!rows.length) {
    var title = coreTitle(track.title || '');
    var artist = artistList(track.artist || '')[0] || '';
    var query = (title + ' ' + artist).trim();
    var r = { ok: false, status: 0 };
    if (!isrc) myspoti.log('tidal: no ISRC and /search/ does not answer, skipped');
    if (r.ok) {
      var body = r.json();
      var items = (body && body.data && body.data.items) || (body && body.items) || [];
      for (var i = 0; i < items.length; i++) {
        var c = tidalRow(items[i], false);
        if (c) rows.push(c);
      }
    }
  }

  var out = [];
  var seen = {};
  for (var k = 0; k < rows.length; k++) {
    var cand = rows[k];
    if (seen[cand.id]) continue;
    var theirs = artistList(cand.artist);
    if (strict && mine.length && theirs.length && !sameArtist(mine, theirs)) continue;
    if (!titleOk(cand.title, track.title)) continue;
    if (!closeEnough(cand.durationMs, wanted)) continue;
    seen[cand.id] = true;
    out.push(cand);
  }
  return out;
}

// ── Deezer ───────────────────────────────────────────────────────────────────────────────
// The biggest catalogue of the three, and the only one whose files arrive encrypted: the app
// opens them (deezerTrackId / deezerMd5 below), so this file only has to name the track.

var isrcBroken = 0;

function deezerCandidates(track) {
  if (!allowed('deezer')) return [];
  var strict = myspoti.settings.get('strict_artist') !== false;
  var mine = artistList(track.artist || '');
  var wanted = String(track.durationMs || 0);
  var isrc = String(track.isrc || '').trim();
  var title = coreTitle(track.title || '');
  var rows = 0;
  var drop = { title: 0, artist: 0, length: 0 };
  var near = [];
  var loose = [];

  /**
   * A row as a candidate, or null with the reason counted. Two tiers: an exact match (same title,
   * same artist, same length) is taken at once; anything weaker is only remembered, because a
   * soundtrack is often filed under a different composer ("A Beautiful Song" is Keigo Hoashi on
   * Deezer and Keiichi Okabe on Spotify) and a remix is often filed under the plain title.
   */
  function accept(row, byIsrc) {
    var found = String(row.title || '');
    var ms = row.duration_ms || (row.duration ? row.duration * 1000 : 0);
    var sameTitle = byIsrc || titleOk(found, title);
    var sameName = byIsrc || sameTitle || looseTitle(found, title);
    if (!sameName) { drop.title++; return null; }
    var artistOk = !(strict && mine.length) || sameArtist(mine, artistList(row.artist || ''));
    var lengthOk = closeEnough(ms, wanted);
    var exactLength = Math.abs(ms - Number(wanted)) <= 2500;
    var c = {
      provider: 'Deezer', id: String(row.track_id || row.id), bitDepth: row.bitDepth || 16,
      sampleRate: row.sampleRate || 44100,
      // No md5 lookup: /api/track is one more round trip through a VPN, and the app proves the
      // file anyway — a wrong key leaves no FLAC header, which it checks itself.
      md5: null,
      isrcMatched: !!byIsrc
    };
    if (sameTitle && artistOk && lengthOk) return c;
    // Weaker, but still the same recording: the title may differ only in a "- Remix" tail, or the
    // artist may be a different composer credit, and the length has to agree almost to the second.
    if (exactLength && (!strict || artistOk || sameTitle)) {
      if (loose.length < 3) loose.push(c);
      near.push(found + ' / ' + (row.artist || '?') + ' / ' +
        (sameTitle ? 'title ok' : 'title close') + ', ' + Math.round(ms / 1000) + 's, kept as a fallback');
      return null;
    }
    if (!artistOk) { drop.artist++; near.push(found + ' / ' + (row.artist || '?') + ' / another artist'); }
    else { drop.length++; near.push(found + ' / ' + (row.artist || '?') + ' / ' + Math.round(ms / 1000) + 's'); }
    return null;
  }

  function pickAll(list, byIsrc) {
    var out = [];
    for (var i = 0; i < list.length; i++) {
      var c = accept(list[i], byIsrc);
      if (c) out.push(c);
    }
    return out;
  }

  /** A Deezer request. A non-2xx is said out loud: it used to look like "the service has nothing". */
  function ask(path) {
    var r = httpGet('deezer', DEEZER + path);
    if (!r.ok) {
      // /api/search/isrc answers 500 for every call right now: do not spend a round trip on it.
      if (path.indexOf('/api/search/isrc/') === 0) isrcBroken++;
      myspoti.log('deezer ' + path.split('?')[0] + ': http ' + (r.status || '?') + ', the service did not answer');
      return null;
    }
    return r.json();
  }

  // 1. By ISRC: one request, and the exact recording by definition. Skipped once the service has
  //    shown twice that this endpoint is down.
  if (isrc && isrcBroken < 2 && timeLeft() > 10000) {
    var exact = ask('/api/search/isrc/' + encodeURIComponent(isrc));
    if (exact && (exact.track_id || exact.id)) {
      rows += 1;
      var byIsrc = pickAll([exact], true);
      if (byIsrc.length) return byIsrc;
    }
  }

  // 2. One wide search by title, the artist matched here. The old code asked the service once per
  //    artist name: three round trips through a VPN are 15 s of a 30 s hook, and the song was lost
  //    to the timeout, not to the catalogue.
  if (timeLeft() > 8000) {
    var body = ask('/api/search?title=' + encodeURIComponent(title) + '&limit=30');
    var page = (body && body.results) || [];
    rows += page.length;
    var picked = pickAll(page, false);
    if (picked.length) return picked;
  }

  // 3. The artist's own catalogue. Needed not only when the wide search came back empty but also
  //    when it came back full and nothing in it was the song: a self-titled track ("Low Roar" by
  //    Low Roar) sits deep in a plain title search, behind the artist's better-known songs.
  if (timeLeft() > 9000) {
    for (var ai = 0; ai < mine.length && ai < 2; ai++) {
      if (timeLeft() < 8000) break;
      var queries = [
        '/api/search?title=' + encodeURIComponent(title) + '&limit=30&artist=' + encodeURIComponent(mine[ai]),
        '/api/search?artist=' + encodeURIComponent(mine[ai]) + '&limit=30'
      ];
      for (var qi = 0; qi < queries.length; qi++) {
        if (timeLeft() < 8000) break;
        var body2 = ask(queries[qi]);
        var more = (body2 && body2.results) || [];
        rows += more.length;
        var p2 = pickAll(more, false);
        if (p2.length) return p2;
      }
    }
  }

  if (loose.length) {
    myspoti.log('deezer: "' + title + '": no exact match, ' + loose.length +
      ' fallback(s) by title and length — ' + near[near.length - 1]);
    return loose;
  }
  if (rows) {
    myspoti.log('deezer: ' + rows + ' row(s) for "' + title + '", kept 0 (title ' + drop.title +
      ', artist ' + drop.artist + ', length ' + drop.length + ')' +
      (near.length ? ', nearest: ' + near.slice(0, 3).join(' | ') : '') +
      ', the song is ' + Math.round(Number(wanted) / 1000) + 's');
  }
  return [];
}

// ── Files, and the order they are tried in ───────────────────────────────────────────────

// Deezer's own CDN, instead of the provider's /api/stream. Measured from the server: the CDN
// gives 30 MB/s, the proxy 4.7-9.5 MB/s, and it fails with 502 whenever its own egress to Deezer
// hangs — a song then waits 45 s for nothing. One /api/track call per song buys the direct link.
// The proxy stream stays in the list right after it, for a phone whose country the CDN refuses.
var cdnCache = {};
function cdnStore() {
  try {
    var saved = myspoti.storage.get('cdn') || {};
    return saved;
  } catch (e) {
    return {};
  }
}

function cdnRemember(id, url, md5) {
  try {
    var saved = cdnStore();
    // Links live about 20 h (`hdnea=exp=`); a stale one costs one failed request, so they are kept
    // but the newest 60 only — the store is 512 KB for everything.
    saved[String(id)] = { url: url, md5: md5, at: new Date().getTime() };
    var keys = [];
    for (var k in saved) keys.push(k);
    if (keys.length > 60) {
      keys.sort(function (a, b) { return (saved[a].at || 0) - (saved[b].at || 0); });
      for (var i = 0; i < keys.length - 60; i++) delete saved[keys[i]];
    }
    myspoti.storage.set('cdn', saved);
  } catch (e) {
    // Storage is optional: a full or missing store must not stop a download.
  }
}

function deezerCdn(c) {
  if (cdnCache[c.id] !== undefined) return cdnCache[c.id];
  var found = { url: null, md5: null };
  // A link resolved earlier — even in another session — saves the whole retry dance. This is what
  // makes a second tap on "download" instant after the provider's route has had a bad minute.
  var kept = cdnStore()[String(c.id)];
  if (kept && kept.url) {
    cdnCache[c.id] = { url: kept.url, md5: kept.md5 || null };
    return cdnCache[c.id];
  }
  // The provider's own route to Deezer drops often: from the server, two of three /api/track calls
  // come back as a connect timeout after ~15 s, and its /api/stream is answering 502 outright. So
  // this call is made carefully: a short timeout of its own (a dead route must not eat the hook),
  // up to three tries, and no "service is dead" mark — one slow metadata call is not a dead service.
  var r = null;
  var tries = 0;
  // Four attempts at once when the app can: the provider answers about one call in two, and a
  // parallel round costs one timeout instead of four. Falls back to one-by-one on older builds.
  var canBatch = myspoti.http && myspoti.http.all && myspoti.features &&
    myspoti.features.indexOf('http.all') >= 0;
  if (canBatch && timeLeft() > 8000) {
    try {
      var batch = [];
      for (var bi = 0; bi < 4; bi++) {
        batch.push({ url: DEEZER + '/api/track/' + c.id, headers: { 'X-API-Key': KEY }, timeout: 6000 });
      }
      var answers = myspoti.http.all(batch) || [];
      tries = answers.length;
      for (var ai2 = 0; ai2 < answers.length; ai2++) {
        if (answers[ai2] && answers[ai2].ok) { r = answers[ai2]; break; }
      }
    } catch (e) {
      r = null;
    }
  }
  // Measured: about one call in two comes back, and a failure takes the whole 15 s the provider
  // waits for its own route. A 5 s timeout with a handful of tries costs less and gets through
  // far more often — 5 tries at ~50% leave the song without a link about one time in thirty.
  for (var attempt = 0; (!r || !r.ok) && attempt < 4; attempt++) {
    var left = timeLeft() - 1500;
    if (left < 5000) break;
    tries++;
    try {
      r = myspoti.http.get(DEEZER + '/api/track/' + c.id, {
        headers: { 'X-API-Key': KEY }, timeout: Math.min(6000, left)
      });
      if (r && r.ok) break;
    } catch (e) {
      r = null;
      // A cut-off call is the usual case here; the next try may still get through.
    }
  }
  try {
    if (r && r.ok) {
      var info = r.json() || {};
      var url = String(info.streamUrl || info.fallbackUrl || '');
      if (url) {
        found.url = url;
        // The decrypted file's md5 is the file's name on the CDN; `md5Origin` is the master's.
        var m = url.match(/([0-9a-f]{32})\.(?:flac|mp3|m4a)/i);
        if (m) found.md5 = m[1].toLowerCase();
        else if (info.md5Origin) found.md5 = String(info.md5Origin).toLowerCase();
        cdnRemember(c.id, url, found.md5);
      }
    } else {
      myspoti.log('deezer: the provider cannot reach Deezer for id ' + c.id + ' (' + tries +
        ' tries, ' + (r ? 'http ' + (r.status || '?') : 'no answer') + '): this track has no direct link right now');
    }
  } catch (e) {
    myspoti.log('deezer: no direct link for ' + c.id + ' (' + e + '), the proxy stream is used');
  }
  cdnCache[c.id] = found;
  return found;
}


/**
 * The files to try for one candidate. For Deezer that is the direct CDN link only: the provider's
 * /api/stream answers 502 for whole minutes at a time, and a file the app is about to refuse is
 * worse than no answer at all — the app asks the next download-source extension (YouTube Music)
 * only when this one comes back empty.
 */
function losslessFiles(c) {
  if (c.provider !== 'Deezer') return [losslessFile(c)];
  var cdn = deezerCdn(c);
  if (!cdn.url) return [];
  return [{
    url: cdn.url, format: 'flac', headers: {},
    bitDepth: c.bitDepth, sampleRate: c.sampleRate,
    provider: 'Deezer CDN', isrcMatched: !!c.isrcMatched,
    deezerTrackId: c.id, deezerMd5: cdn.md5
  }];
}

function losslessFile(c) {
  if (c.provider === 'Deezer') {
    return {
      url: DEEZER + '/api/stream/' + c.id,
      format: 'flac',
      headers: { 'X-API-Key': KEY },
      bitDepth: c.bitDepth,
      sampleRate: c.sampleRate,
      provider: 'Deezer',
      isrcMatched: !!c.isrcMatched,
      // The app opens the file itself: the id gives the key, the md5 proves the result.
      deezerTrackId: c.id,
      deezerMd5: c.md5 || null
    };
  }
  return {
    url: c.provider === 'Qobuz' ? c.url : TIDAL + '/api/stream/' + c.id,
    format: 'flac',
    headers: { 'X-API-Key': KEY },
    bitDepth: c.bitDepth,
    sampleRate: c.sampleRate,
    provider: c.provider,
    isrcMatched: !!c.isrcMatched
  };
}

// A real 320 from Tidal: no re-encoding on the phone, and it plays where a FLAC of 35 MB
// would crawl. This is the last step of the cascade.
function aacFile(c) {
  return {
    url: TIDAL + '/api/stream/' + c.id + '?prefer_aac=true',
    format: 'm4a',
    headers: { 'X-API-Key': KEY },
    provider: 'Tidal 320',
    isrcMatched: !!c.isrcMatched
  };
}

function byDepth(list, wantHigh) {
  return list.slice().sort(function (a, b) {
    if (a.bitDepth === b.bitDepth) return 0;
    return wantHigh ? (b.bitDepth - a.bitDepth) : (a.bitDepth - b.bitDepth);
  });
}

myspoti.provide('status', function () {
  var out = [];
  var qLive = false;
  var q = myspoti.http.get(QOBUZ + '/status', { headers: { 'X-API-Key': KEY }, timeout: 4000 });
  if (q.ok) {
    var qb = q.json();
    qLive = !!(qb && qb.healthy_accounts > 0);
  }
  out.push(qLive ? 'Qobuz ok' : 'Qobuz down');
  var t = myspoti.http.get(TIDAL + '/status', { headers: { 'X-API-Key': KEY }, timeout: 4000 });
  out.push(t.ok ? 'Tidal ok' : 'Tidal down');
  return { live: qLive || t.ok, detail: out.join(', ') };
});

function pushAll(into, more, limit) {
  for (var i = 0; i < more.length && into.length < limit; i++) into.push(more[i]);
}

myspoti.provide('download-source', function (track) {
  var quality = track.quality === 'hi-res' || track.quality === 'cd' || track.quality === 'small'
    || track.quality === 'aac320' ? track.quality : 'cd';

  // The service the user picked for this download ("qobuz", "tidal", "deezer"), or null for the
  // extension's own order. Naming one means that one only: a song it does not have stays
  // undownloaded rather than quietly coming from somewhere else.
  startedAt = new Date().getTime();
  var only = String(track.source || '').trim().toLowerCase();
  var qobuz = [];
  var tidal = [];
  var deezer = [];
  // Which service to ask first, and when to stop. Asking all three costs a timeout each on the
  // ones that are dead: a search took 32 s that way, where Deezer alone answered in a second.
  // A service is asked only while something better is still missing.
  // Measured from this server: Deezer answers a search in 0.4 s, Tidal in 6-13 s, and Qobuz does
  // not answer at all any more (`/api/search` hangs until the client gives up; its `/status` is
  // still green, so it is not dead — it is unusable). So the fast one goes first, and Qobuz is
  // asked only when the user picked it: otherwise it would cost half the hook's budget.
  // Deezer answers a search in under a second; Tidal in 6-13 s; Qobuz's `/api/search` does not
  // answer at all (its `/status` is green, so it is not "dead" — it is unusable). With ~27 s of
  // hook budget, three services cannot be asked: the first two are, and Qobuz only when the user
  // picked it.
  var order = only === 'qobuz' ? ['qobuz'] : ['deezer', 'tidal'];
  var hasHiRes = false;
  var hasLossless = false;
  var hasAac = false;
  for (var oi = 0; oi < order.length; oi++) {
    var name = order[oi];
    if (only && only !== name) continue;
    // What is still missing, if anything: nothing better can come from the next service.
    if (!only) {
      if (quality === 'hi-res' && hasHiRes) break;
      if ((quality === 'cd') && hasLossless) break;
      if ((quality === 'small' || quality === 'aac320') && (hasAac || hasLossless)) break;
    }
    if (deadUntil(name) > new Date().getTime()) {
      myspoti.log(name + ': skipped, it timed out minutes ago');
      continue;
    }
    if (!canAsk()) {
      myspoti.log('budget spent, stopped before ' + name);
      break;
    }
    try {
      if (name === 'qobuz') qobuz = qobuzCandidates(track);
      else if (name === 'tidal') tidal = tidalCandidates(track);
      else deezer = deezerCandidates(track);
    } catch (e) {
      myspoti.log(name + ': ' + e);
    }
    // A candidate is a song the service has (its stream URL is built later), so a non-empty list
    // already is the file that was wanted. Tidal is also the one service that streams AAC 320.
    if (tidal.length) hasLossless = true;
    if (qobuz.length) hasLossless = true;
    if (deezer.length) hasLossless = true;
    for (var bi = 0; bi < tidal.length; bi++) if ((tidal[bi].bitDepth || 0) >= 24) hasHiRes = true;
    for (var qi = 0; qi < qobuz.length; qi++) if ((qobuz[qi].bitDepth || 0) >= 24) hasHiRes = true;
    for (var di = 0; di < deezer.length; di++) if ((deezer[di].bitDepth || 0) >= 24) hasHiRes = true;
  }

  // Deezer found the song but the provider would not give its direct CDN link (its /api/track is
  // down half the time, and its /api/stream answers 502). Tidal is a different route to the same
  // song: worth one search rather than handing back a link that is known to fail.
  if (deezer.length && !tidal.length && only !== 'deezer' && !only) {
    var linked = false;
    for (var li = 0; li < deezer.length && li < 2; li++) {
      if (deezerCdn(deezer[li]).url) { linked = true; break; }
    }
    if (!linked && canAsk()) {
      try {
        tidal = tidalCandidates(track);
        if (tidal.length) myspoti.log('tidal: ' + tidal.length + ' file(s) as the route round a dead Deezer link');
      } catch (e) {
        myspoti.log('tidal: ' + e);
      }
    }
  }

  var high = quality === 'hi-res';
  var files = [];

  if (quality === 'small' || quality === 'aac320') {
    // A small file: the real 320 first, then whatever lossless a service has (the app re-encodes
    // that one — at 96 for "smallest", at 320 for "AAC 320").
    for (var s = 0; s < tidal.length && files.length < 3; s++) files.push(aacFile(tidal[s]));
    var small = byDepth(qobuz, false).concat(byDepth(deezer, false));
    for (var s2 = 0; s2 < small.length && files.length < 6; s2++) pushAll(files, losslessFiles(small[s2]), 6);
  } else {
    // The quality asked for first, then the other services' lossless, then 320 as the floor.
    var lossless = byDepth(tidal, high).concat(byDepth(qobuz, high)).concat(byDepth(deezer, high));
    var max = quality === 'hi-res' ? 5 : 4;
    for (var i = 0; i < lossless.length && files.length < max; i++) pushAll(files, losslessFiles(lossless[i]), max);
    for (var j = 0; j < tidal.length && files.length < 7; j++) files.push(aacFile(tidal[j]));
  }

  if (files.length) {
    myspoti.log(track.title + ': ' + files.length + ' file(s), first ' + files[0].provider +
      (files[0].bitDepth ? ' ' + files[0].bitDepth + ' bit' : ' ' + files[0].format));
  } else {
    // Why nothing: which service was asked at all, and what it had. Without this a song that stays
    // undownloaded says only "nothing", and the reason has to be guessed.
    myspoti.log(
      track.title + ': nothing found' +
      ' (deezer=' + deezer.length + ' tidal=' + tidal.length + ' qobuz=' + qobuz.length +
      (deadUntil('deezer') > new Date().getTime() ? ', deezer set aside' : '') +
      (deadUntil('tidal') > new Date().getTime() ? ', tidal set aside' : '') +
      (deadUntil('qobuz') > new Date().getTime() ? ', qobuz set aside' : '') + ')'
    );
  }
  return files;
});


// The "Check the sources now" button sends this event. Each service is asked whether it answers,
// and the answer is shown to the user — a button that does nothing looks like a broken extension.
myspoti.on('setting', function (e) {
  if (!e || e.key !== 'check') return;
  var lines = [];
  var found = 0;
  var probes = [
    { key: 'qobuz', name: 'Qobuz', url: QOBUZ + '/status', test: function (j) { return j && j.healthy_accounts > 0; } },
    { key: 'tidal', name: 'Tidal', url: TIDAL + '/status', test: function (j) { return j && j.service === 'tidal'; } },
    { key: 'deezer', name: 'Deezer', url: DEEZER + '/status', test: function (j) { return j && j.service === 'deezer'; } }
  ];
  for (var i = 0; i < probes.length; i++) {
    var p = probes[i];
    if (myspoti.settings.get(p.key) === false) {
      lines.push(p.name + ': off');
      continue;
    }
    var r = null;
    try {
      r = myspoti.http.get(p.url, { headers: { 'X-API-Key': KEY }, timeout: 6000 });
    } catch (err) {
      r = null;
    }
    if (r && r.ok) {
      var ok = false;
      try {
        ok = p.test(r.json());
      } catch (err2) {
        ok = false;
      }
      if (ok) {
        found++;
        lines.push(p.name + ': ok');
      } else {
        lines.push(p.name + ': answers, but not ready');
      }
    } else {
      lines.push(p.name + ': no answer' + (r && r.status ? ' (' + r.status + ')' : ''));
    }
  }
  myspoti.log('sources: ' + lines.join(' | '));
  try {
    myspoti.notify(found ? lines.join(' · ') : 'No source answers: ' + lines.join(' · '));
  } catch (err3) {
    // notify is optional in older builds.
  }
});
