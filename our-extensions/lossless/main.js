// Lossless sources for Myspoti: Qobuz first, then Tidal.
//
// The rule this file is built around: hand back the song the user asked for, never a
// different recording of it. So every candidate is checked twice — the artist has to be
// the same one, and the length has to be the song's — and a cover by someone else is
// dropped even when it is the only thing a service has.

var KEY = 'ak_8e3f1a7c2b5d9e4f0a6c3b8d1e5f2a9c7b4d0e6f';
var QOBUZ = 'https://qobuz.anandserver.cfd';
var TIDAL = 'https://tidal.anandserver.cfd';

// Spotify's length is what the app checks the saved file against; a service copy that
// runs further than this from it is another version (a live take, an extended mix).
var LENGTH_SLACK_MS = 10000;

function norm(s) {
  return String(s == null ? '' : s)
    .toLowerCase()
    .replace(/[\u2018\u2019\u02bc]/g, "'")
    .replace(/&/g, ' and ')
    .replace(/[^a-z0-9\u0400-\u04ff']+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

// "A, B feat. C" is three artists, and any of them matching is enough: the song is by
// the same people even when the services list the order or the guests differently.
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

function qualityOn(quality) {
  return quality === 'hi-res' || quality === 'cd' || quality === 'small';
}

function qobuzFiles(track, quality) {
  if (myspoti.settings.get('qobuz') === false) return [];
  var wanted = String(track.durationMs || 0);
  var myArtists = artistList(track.artist || '');
  var strict = myspoti.settings.get('strict_artist') !== false;
  var isrc = String(track.isrc || '').trim();
  var picks = [];

  function consider(found, byIsrc) {
    if (!found || !found.track_id) return;
    var foundArtists = artistList(found.artist || '');
    if (strict && myArtists.length && foundArtists.length && !sameArtist(myArtists, foundArtists)) return;
    if (!closeEnough(found.duration_ms, wanted)) return;
    picks.push({
      id: String(found.track_id),
      byIsrc: byIsrc,
      bitDepth: found.bitDepth || 16,
      rate: found.sampleRate || 44100,
      title: found.title || '',
      artist: found.artist || ''
    });
  }

  if (isrc) {
    var exact = myspoti.http.get(QOBUZ + '/api/search/isrc/' + encodeURIComponent(isrc), {
      headers: { 'X-API-Key': KEY }, timeout: 12000
    });
    if (exact.ok) {
      var one = exact.json();
      if (one && one.track_id) consider(one, true);
    }
  }

  if (!picks.length) {
    var title = coreTitle(track.title || '');
    var artist = (artistList(track.artist || '')[0] || '');
    var queries = [];
    if (title && artist) queries.push([title, artist]);
    if (title) queries.push([title, '']);
    for (var q = 0; q < queries.length; q++) {
      var url = QOBUZ + '/api/search?title=' + encodeURIComponent(queries[q][0]) + '&limit=10';
      if (queries[q][1]) url += '&artist=' + encodeURIComponent(queries[q][1]);
      var r = myspoti.http.get(url, { headers: { 'X-API-Key': KEY }, timeout: 12000 });
      if (!r.ok) continue;
      var body = r.json();
      var rows = (body && body.results) || [];
      for (var i = 0; i < rows.length; i++) consider(rows[i], false);
      if (picks.length) break;
    }
  }

  // 24 bit first when it is hi-res, 16 bit first otherwise: a hi-res file is a bigger
  // download and some phones stutter on it, so it is only taken when it was asked for.
  picks.sort(function (a, b) {
    var wantHigh = quality === 'hi-res';
    if (a.bitDepth === b.bitDepth) return 0;
    return wantHigh ? (b.bitDepth - a.bitDepth) : (a.bitDepth - b.bitDepth);
  });

  var files = [];
  for (var p = 0; p < picks.length && files.length < 5; p++) {
    files.push({
      url: QOBUZ + '/api/stream/' + picks[p].id,
      format: 'flac',
      headers: { 'X-API-Key': KEY },
      bitDepth: picks[p].bitDepth,
      sampleRate: picks[p].rate,
      provider: 'Qobuz',
      isrcMatched: picks[p].byIsrc
    });
  }
  return files;
}

function tidalFiles(track, quality) {
  if (myspoti.settings.get('tidal') === false) return [];
  var myArtists = artistList(track.artist || '');
  var wanted = String(track.durationMs || 0);
  var strict = myspoti.settings.get('strict_artist') !== false;
  var isrc = String(track.isrc || '').trim();
  var found = null;

  if (isrc) {
    var r = myspoti.http.get(TIDAL + '/api/search/isrc/' + encodeURIComponent(isrc), {
      headers: { 'X-API-Key': KEY }, timeout: 12000
    });
    if (r.ok) {
      var body = r.json();
      var rows = Array.isArray(body) ? body : (body && body.results) || (body && body.tracks) || [];
      for (var i = 0; i < rows.length; i++) {
        var t = rows[i];
        var id = t.track_id || t.id;
        if (!id) continue;
        var foundArtists = artistList(t.artist || (t.artists && t.artists[0] && t.artists[0].name) || '');
        if (strict && myArtists.length && foundArtists.length && !sameArtist(myArtists, foundArtists)) continue;
        if (!closeEnough(t.duration_ms || (t.duration && t.duration * 1000), wanted)) continue;
        found = { id: String(id) };
        break;
      }
    }
  }

  if (!found) return [];

  // small: a real 320 file, which Tidal serves without the album art and the rest of a
  // FLAC; anything else: lossless.
  var small = quality === 'small';
  var url = TIDAL + '/api/stream/' + found.id;
  if (small) url += '?prefer_aac=true';
  return [{
    url: url,
    format: small ? 'm4a' : 'flac',
    headers: { 'X-API-Key': KEY },
    provider: 'Tidal',
    isrcMatched: !!isrc
  }];
}

myspoti.provide('status', function () {
  var out = [];
  var q = myspoti.http.get(QOBUZ + '/status', { headers: { 'X-API-Key': KEY }, timeout: 4000 });
  out.push((q.ok && q.json() && q.json().healthy_accounts > 0) ? 'Qobuz ok' : 'Qobuz down');
  var t = myspoti.http.get(TIDAL + '/status', { timeout: 4000 });
  out.push(t.ok ? 'Tidal ok' : 'Tidal down');
  var live = q.ok && q.json() && q.json().healthy_accounts > 0;
  return { live: live, detail: out.join(', ') };
});

myspoti.provide('download-source', function (track) {
  var quality = qualityOn(track.quality) ? track.quality : 'cd';
  var files = [];
  try {
    files = qobuzFiles(track, quality);
  } catch (e) {
    myspoti.log('qobuz: ' + e);
  }
  if (!files.length) {
    try {
      files = tidalFiles(track, quality);
    } catch (e) {
      myspoti.log('tidal: ' + e);
    }
  }
  if (files.length) {
    myspoti.log(track.title + ' — ' + files.length + ' file(s) from ' + files[0].provider +
      (files[0].isrcMatched ? ' (by ISRC)' : ' (by name)'));
  }
  return files;
});
