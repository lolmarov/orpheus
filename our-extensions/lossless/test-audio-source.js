// Детерминированные unit-тесты main.js без выхода в сеть:
// проверяют контракт audio-source, оба FLAC-провайдера в download-source,
// Songlink /y/ и прямой ytPlayer fast-path для ytm:<videoId> и ytm_<videoId>,
// а также fallback с Monochrome на Tidal DASH-FLAC при повторном запросе.
'use strict';
const assert = require('assert');
const path = require('path');

const SAMPLE_MPD = [
  '<?xml version="1.0" encoding="UTF-8"?>',
  '<MPD xmlns="urn:mpeg:dash:schema:mpd:2011">',
  '<Period><AdaptationSet mimeType="audio/flac"><Representation id="FLAC,16,16" codecs="flac" audioSamplingRate="44100">',
  '<SegmentTemplate timescale="44100" initialization="https://cdn.tidal.example/init.mp4" media="https://cdn.tidal.example/seg-$Number$.m4s" startNumber="1">',
  '<SegmentTimeline><S d="176400" r="2"/></SegmentTimeline>',
  '</SegmentTemplate></Representation></AdaptationSet></Period></MPD>',
].join('');

function loadWithMock(responder) {
  delete require.cache[require.resolve(path.join(__dirname, 'main.js'))];
  const hooks = {};
  const events = {};
  const calls = [];
  global.myspoti = {
    apiVersion: 1,
    extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.2.0' },
    features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
    provide(n, f) { hooks[n] = f; },
    on(n, f) { events[n] = f; },
    log() {},
    notify() {},
    settings: { get: () => true },
    storage: { get: () => null, set() {}, remove() {} },
    http: {
      get: (url, opts) => {
        calls.push({ method: 'GET', url });
        return responder({ method: 'GET', url, headers: opts && opts.headers });
      },
      post: (url, body, opts) => {
        calls.push({ method: 'POST', url, body });
        return responder({ method: 'POST', url, body, headers: opts && opts.headers });
      },
      all: (specs) => specs.map((s) => {
        calls.push({ method: s.method || 'GET', url: s.url, body: s.body });
        return responder(s);
      }),
    },
    util: {
      sleep() {},
      base64Encode: (s) => Buffer.from(String(s), 'utf8').toString('base64'),
      base64Decode: (s) => Buffer.from(String(s), 'base64').toString('utf8'),
    },
  };
  require(path.join(__dirname, 'main.js'));
  return { hooks, events, calls };
}

function okJson(obj) {
  const body = JSON.stringify(obj);
  return { status: 200, ok: true, body, headers: {}, json: () => obj };
}
function okText(text) {
  return { status: 200, ok: true, body: text, headers: {}, json: () => null };
}

// 1. Both Monochrome and Tidal (Rhythmax) returned in download-source; YTM track uses /y/ + direct ytPlayer
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.indexOf('tracks.monochrome.st/search/tracks') >= 0) {
      return okJson({
        tracks: [{ id: 'mono-1', title: 'Test Song', artistNames: ['Test Artist'], duration: 200000, isrc: 'USTEST123456', playable: true }],
      });
    }
    if (req.url.indexOf('song.link/y/vidABC12345') >= 0) {
      return okText('<a href="https://tidal.com/browse/track/99887766">Tidal</a>');
    }
    if (req.url.indexOf('hifi.odskyler.com/token') >= 0) {
      return okJson({ access_token: 'rhy-tok', expires_in: 600 });
    }
    if (req.url.indexOf('hifi.odskyler.com/manifests?id=99887766') >= 0) {
      return okJson({ data: { attributes: { uri: 'https://cdn.tidal.example/manifest.mpd', trackPresentation: 'FULL', formats: ['FLAC'] } } });
    }
    if (req.url === 'https://cdn.tidal.example/manifest.mpd') {
      return okText(SAMPLE_MPD);
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_123"}}');
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player?prettyPrint=false&id=vidABC12345') >= 0) {
      return okJson({
        videoDetails: { title: 'Test Song', author: 'Test Artist - Topic', lengthSeconds: '200' },
        streamingData: {
          adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, contentLength: '3200000', url: 'https://rr1.googlevideo.com/videoplayback?id=1' }],
        },
      });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const dl = hooks['download-source']({
    id: 'ytm:vidABC12345',
    title: 'Test Song',
    artist: 'Test Artist',
    durationMs: 200000,
    isrc: 'USTEST123456',
    quality: 'hi-res',
  });
  assert(dl && Array.isArray(dl.files), 'download-source must return { files }');
  assert.deepStrictEqual(
    dl.files.map((f) => f.provider),
    ['Monochrome', 'Tidal (Rhythmax)', 'YouTube Music'],
    'Both Monochrome FLAC and Tidal DASH-FLAC must be returned ahead of YouTube Music AAC'
  );
  assert.strictEqual(dl.files[0].format, 'flac');
  assert.strictEqual(dl.files[1].format, 'dash-flac');
  assert(dl.files[1].manifest && Buffer.from(dl.files[1].manifest, 'base64').toString('utf8').includes('<MPD'));
  assert.strictEqual(dl.files[2].format, 'm4a');
  assert(calls.some((c) => c.url.includes('song.link/y/vidABC12345')), 'ytm: track must query song.link/y/');
  assert(!calls.some((c) => c.url.includes('song.link/s/')), 'ytm: track must not query song.link/s/');
  assert(!calls.some((c) => c.url.includes('/youtubei/v1/search')), 'ytm: direct fast-path must skip text search when ytPlayer succeeds');
}

// 2. audio-source returns Monochrome FLAC first, then falls back to Tidal DASH-FLAC on retry, and supports ytm_<id>
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.indexOf('tracks.monochrome.st/search/tracks') >= 0) {
      return okJson({
        tracks: [{ id: 'mono-2', title: 'Fallback Song', artistNames: ['Artist X'], duration: 180000, playable: true }],
      });
    }
    if (req.url.indexOf('song.link/y/ytmUnderscore') >= 0) {
      return okText('https://tidal.com/track/55443322');
    }
    if (req.url.indexOf('hifi.odskyler.com/token') >= 0) {
      return okJson({ access_token: 'rhy-tok', expires_in: 600 });
    }
    if (req.url.indexOf('hifi.odskyler.com/manifests?id=55443322') >= 0) {
      return okJson({ data: { attributes: { uri: 'https://cdn.tidal.example/m2.mpd', trackPresentation: 'FULL', formats: ['FLAC'] } } });
    }
    if (req.url === 'https://cdn.tidal.example/m2.mpd') {
      return okText(SAMPLE_MPD);
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_999"}}');
    }
    if (req.url.indexOf('api.deezer.com') >= 0) {
      return okJson({ data: [] });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const first = hooks['audio-source']({
    id: 'ytm_ytmUnderscore',
    title: 'Fallback Song',
    artist: 'Artist X',
    durationMs: 180000,
    ahead: false,
  });
  assert(first && first.url === 'https://tracks.monochrome.st/track/mono-2');
  assert.strictEqual(first.codec, 'flac');
  assert.strictEqual(first.bitDepth, 24);
  assert.strictEqual(first.sampleRate, 44100);
  assert.strictEqual(first.source, 'Monochrome');
  assert(calls.some((c) => c.url.includes('song.link/y/ytmUnderscore')), 'ytm_ track must query song.link/y/');

  // Simulate immediate retry (e.g. AudioRoute.openStream / LocalPlayer.onPlayerError after 404/429/500 on Monochrome)
  const retry = hooks['audio-source']({
    id: 'ytm_ytmUnderscore',
    title: 'Fallback Song',
    artist: 'Artist X',
    durationMs: 180000,
    ahead: false,
  });
  assert(retry && !retry.url && retry.manifest, 'Retry after Monochrome must return Tidal DASH manifest');
  assert.strictEqual(retry.codec, 'flac');
  assert.strictEqual(retry.bitDepth, 16);
  assert.strictEqual(retry.sampleRate, 44100);
  assert.strictEqual(retry.source, 'Tidal (Rhythmax)');
  assert(Buffer.from(retry.manifest, 'base64').toString('utf8').includes('<MPD'));
}

// 3. audio-source YouTube Music direct fallback when both FLAC providers miss
{
  const { hooks } = loadWithMock((req) => {
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_YT"}}');
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player?prettyPrint=false&id=onlyYt11111') >= 0) {
      return okJson({
        videoDetails: { title: 'YT Only Track', author: 'Indie Artist', lengthSeconds: '142' },
        streamingData: {
          adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 129500, url: 'https://rr2.googlevideo.com/videoplayback?id=yt' }],
        },
      });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const stream = hooks['audio-source']({
    id: 'ytm:onlyYt11111',
    title: 'YT Only Track',
    artist: 'Indie Artist',
    durationMs: 142000,
    ahead: false,
  });
  assert(stream && stream.url === 'https://rr2.googlevideo.com/videoplayback?id=yt');
  assert.strictEqual(stream.codec, 'aac');
  assert.strictEqual(stream.mimeType, 'audio/mp4');
  assert.strictEqual(stream.source, 'YouTube Music · 130 kbit/s');
}

console.log('test-audio-source: ALL PASSED (3/3 scenarios)');
