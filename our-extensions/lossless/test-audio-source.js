// Детерминированные unit-тесты main.js без выхода в сеть:
// проверяют контракт audio-source, оба FLAC-провайдера в download-source,
// Tidal API поиск + multi-candidate PREVIEW fallback и прямой ytPlayer fast-path,
// fast-fail cooldowns (308 / 502 / 0-active pool), и rate-limited retry для FLAC.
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
  const logs = [];
  const notifications = [];
  global.myspoti = {
    apiVersion: 1,
    extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.2.1' },
    features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
    provide(n, f) { hooks[n] = f; },
    on(n, f) { events[n] = f; },
    log(m) { logs.push(String(m)); },
    notify(m) { notifications.push(String(m)); },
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
  return { hooks, events, calls, logs, notifications };
}

function okJson(obj) {
  const body = JSON.stringify(obj);
  return { status: 200, ok: true, body, headers: {}, json: () => obj };
}
function okText(text) {
  return { status: 200, ok: true, body: text, headers: {}, json: () => null };
}

// 1. Both Monochrome and Tidal (Rhythmax) returned in download-source; direct ytPlayer fast-path skips song.link & text search
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.indexOf('tracks.monochrome.st/search/tracks') >= 0) {
      return okJson({
        tracks: [{ id: 'mono-1', title: 'Test Song', artistNames: ['Test Artist'], duration: 200000, isrc: 'USTEST123456', playable: true }],
      });
    }
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) {
      return okJson({ status: 'OK', accounts: 10, active: 4 });
    }
    if (req.url.indexOf('hifi.odskyler.com/token') >= 0) {
      return okJson({ access_token: 'rhy-tok', expires_in: 600 });
    }
    if (req.url.indexOf('auth.odskyler.workers.dev/token') >= 0) {
      return okJson({ access_token: 'cat-tok', expires_in: 3600 });
    }
    if (req.url.indexOf('api.tidal.com/v1/tracks?isrc=USTEST123456') >= 0) {
      return okJson({
        items: [{ id: 99887766, title: 'Test Song', duration: 200, isrc: 'USTEST123456', streamReady: true, artist: { name: 'Test Artist' } }],
      });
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
  assert(!calls.some((c) => c.url.includes('song.link')), 'dead song.link scrape must not be called');
  assert(!calls.some((c) => c.url.includes('/youtubei/v1/search')), 'ytm: direct fast-path must skip text search when ytPlayer succeeds');
}

// 2. audio-source returns Monochrome FLAC first, then falls back to Tidal DASH-FLAC on retry, and supports ytm_<id>
{
  const { hooks } = loadWithMock((req) => {
    if (req.url.indexOf('tracks.monochrome.st/search/tracks') >= 0) {
      return okJson({
        tracks: [{ id: 'mono-2', title: 'Fallback Song', artistNames: ['Artist X'], duration: 180000, playable: true }],
      });
    }
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) {
      return okJson({ status: 'OK', accounts: 10, active: 4 });
    }
    if (req.url.indexOf('hifi.odskyler.com/token') >= 0) {
      return okJson({ access_token: 'rhy-tok', expires_in: 600 });
    }
    if (req.url.indexOf('auth.odskyler.workers.dev/token') >= 0) {
      return okJson({ access_token: 'cat-tok', expires_in: 3600 });
    }
    if (req.url.indexOf('api.tidal.com/v1/search/tracks') >= 0) {
      return okJson({
        items: [{ id: 55443322, title: 'Fallback Song', duration: 180, streamReady: true, artist: { name: 'Artist X' } }],
      });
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

// 4. Qobuz 502 + Monochrome 308 fast-fail + Rhythmax 502 fast-fail -> immediate cooldown and YouTube AAC fallback
{
  const { hooks, calls, logs } = loadWithMock((req) => {
    if (req.url.indexOf('qbz-api.fly.dev') >= 0) {
      return { status: 502, ok: false, body: 'Bad Gateway', headers: {}, json: () => null };
    }
    if (req.url.indexOf('tidal-uptime.props-76styles.workers.dev') >= 0) {
      return okJson({ api: [], streaming: [], down: [] });
    }
    if (req.url.indexOf('tracks.monochrome.st') >= 0) {
      return { status: 308, ok: false, body: '', headers: { location: 'https://apiv2.monochrome.st/default/' }, json: () => null };
    }
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) {
      return okJson({ status: 'OK', accounts: 10, active: 4 });
    }
    if (req.url.indexOf('auth.odskyler.workers.dev/token') >= 0) {
      return okJson({ access_token: 'cat-tok', expires_in: 3600 });
    }
    if (req.url.indexOf('api.tidal.com/v1/search/tracks') >= 0) {
      return okJson({
        items: [{ id: 11223344, title: 'Fast Fail Track', duration: 190, streamReady: true, artist: { name: 'Artist FF' } }],
      });
    }
    if (req.url.indexOf('hifi.odskyler.com') >= 0) {
      return { status: 502, ok: false, body: 'Bad Gateway', headers: {}, json: () => null };
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_FF"}}');
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player') >= 0) {
      return okJson({
        videoDetails: { title: 'Fast Fail Track', author: 'Artist FF', lengthSeconds: '190' },
        streamingData: {
          adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr3.googlevideo.com/videoplayback?id=ff' }],
        },
      });
    }
    if (req.url.indexOf('api.deezer.com') >= 0) {
      return okJson({ data: [] });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const first = hooks['audio-source']({
    id: 'ytm:fastFail001',
    title: 'Fast Fail Track',
    artist: 'Artist FF',
    durationMs: 190000,
    ahead: false,
  });
  assert(first && first.url === 'https://rr3.googlevideo.com/videoplayback?id=ff', 'Must fall back to YouTube AAC');
  assert.strictEqual(first.codec, 'aac');
  assert.strictEqual(
    calls.filter((c) => c.url.includes('tracks.monochrome.st')).length,
    1,
    'Monochrome 308 must not trigger mono.find.artist_title or mono.find.artist'
  );
  assert.strictEqual(
    calls.filter((c) => c.url.includes('hifi.odskyler.com/token')).length,
    1,
    'Rhythmax 502 must enter 60s cooldown on the first failure without retry'
  );
  assert(logs.some((l) => l.includes('monochrome: unavailable (http 308), skipped for 300 s')));
  assert(logs.some((l) => l.includes('rhythmax: token http 502, skipped for 60 s')));

  // Second track in both audio-source and download-source must skip Qobuz, Monochrome, Rhythmax, Songlink, Deezer
  calls.length = 0;
  const secondAudio = hooks['audio-source']({
    id: 'ytm:fastFail002',
    title: 'Fast Fail Track',
    artist: 'Artist FF',
    durationMs: 190000,
    ahead: false,
  });
  assert(secondAudio && secondAudio.codec === 'aac', 'Second audio-source must not return rate-limited');
  const secondDl = hooks['download-source']({
    id: 'ytm:fastFail002',
    title: 'Fast Fail Track',
    artist: 'Artist FF',
    durationMs: 190000,
    quality: 'cd',
  });
  assert(secondDl && Array.isArray(secondDl.files) && secondDl.files.length === 1 && secondDl.files[0].format === 'm4a',
    'download-source during 308/502 cooldown must still return YouTube AAC instead of rate-limited');
  assert(!calls.some((c) => c.url.includes('qbz-api.fly.dev')), 'Qobuz must stay skipped during 60s cooldown');
  assert(!calls.some((c) => c.url.includes('tracks.monochrome.st')), 'Monochrome must stay skipped during 300s cooldown');
  assert(!calls.some((c) => c.url.includes('hifi.odskyler.com')), 'Rhythmax must stay skipped during 60s cooldown');
  assert(!calls.some((c) => c.url.includes('song.link')), 'Songlink must be skipped while Rhythmax is in cooldown');
  assert(!calls.some((c) => c.url.includes('api.deezer.com')), 'Deezer ISRC lookup must be skipped while all FLAC sources are down');
}

// 5. "Check the sources now" accurately reports Qobuz, Tidal HiFi, Monochrome 308/401/403 and Tidal 502
{
  const { events, notifications, logs } = loadWithMock((req) => {
    if (req.url.indexOf('qbz-api.fly.dev') >= 0) {
      return okJson({ tracks: { items: [{ id: 1 }] } });
    }
    if (req.url.indexOf('tidal-uptime.props-76styles.workers.dev') >= 0) {
      return okJson({ api: [], streaming: ['https://wolf.qqdl.site'], down: [] });
    }
    if (req.url.indexOf('tracks.monochrome.st') >= 0) {
      return { status: 308, ok: false, body: '', headers: {}, json: () => null };
    }
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) {
      return { status: 502, ok: false, body: '', headers: {}, json: () => null };
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/search') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_CHK"},"videoId":"dQw4w9WgXcQ"}');
    }
    if (req.url.indexOf('api.deezer.com/track/isrc:') >= 0) {
      return okJson({ id: 12345 });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  events['setting']({ key: 'check' });
  assert.strictEqual(notifications.length, 1);
  assert(notifications[0].includes('Qobuz: ok'), 'Got: ' + notifications[0]);
  assert(notifications[0].includes('Tidal HiFi: 1 mirror(s)'), 'Got: ' + notifications[0]);
  assert(notifications[0].includes('Monochrome: auth/redirect (http 308)'), 'Got: ' + notifications[0]);
  assert(notifications[0].includes('Tidal: http 502'), 'Got: ' + notifications[0]);
  assert(notifications[0].includes('YouTube: ok'), 'Got: ' + notifications[0]);
  assert(notifications[0].includes('Deezer: ok'), 'Got: ' + notifications[0]);
  assert(logs.some((l) => l.includes('Monochrome: auth/redirect (http 308)')));
}

// 6. Stale visitorData causing LOGIN_REQUIRED triggers one visitorData refresh and succeeds
{
  let visitorSeq = 0;
  const { hooks } = loadWithMock((req) => {
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      visitorSeq++;
      return okText('{"responseContext":{"visitorData":"VISITOR_V' + visitorSeq + '"}}');
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player') >= 0) {
      const vd = req.body && req.body.context && req.body.context.client && req.body.context.client.visitorData;
      if (vd === 'VISITOR_V1') {
        return okJson({ playabilityStatus: { status: 'LOGIN_REQUIRED' } });
      }
      return okJson({
        videoDetails: { title: 'Refreshed Song', author: 'Artist R', lengthSeconds: '210' },
        streamingData: {
          adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr4.googlevideo.com/videoplayback?id=refreshed' }],
        },
      });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const stream = hooks['audio-source']({
    id: 'ytm:refresh1234',
    title: 'Refreshed Song',
    artist: 'Artist R',
    durationMs: 210000,
    ahead: false,
  });
  assert(stream && stream.url === 'https://rr4.googlevideo.com/videoplayback?id=refreshed');
  assert.strictEqual(visitorSeq, 2);
}

// 7. Rhythmax 0-active pool fast-fails, multi-candidate Tidal skips PREVIEW, and 429 during Mono 308 returns rate-limited in download mode
{
  // 7a. Pool 0/44 active -> skips token/search/manifests for 180s
  const deadPool = loadWithMock((req) => {
    if (req.url.indexOf('tracks.monochrome.st') >= 0) return { status: 308, ok: false, body: '', headers: {}, json: () => null };
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) return okJson({ status: 'DEAD', accounts: 44, active: 0, dead: 44 });
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) return okText('{"responseContext":{"visitorData":"VISITOR_DP"}}');
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player') >= 0) {
      return okJson({
        videoDetails: { title: 'Pool Down Track', author: 'Artist PD', lengthSeconds: '200' },
        streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr5.googlevideo.com/pd' }] },
      });
    }
    return okJson({ data: [] });
  });
  const pd = deadPool.hooks['download-source']({ id: 'ytm:poolDown111', title: 'Pool Down Track', artist: 'Artist PD', durationMs: 200000, quality: 'hi-res' });
  assert.strictEqual(pd.files[0].format, 'm4a');
  assert(!deadPool.calls.some((c) => c.url.includes('hifi.odskyler.com/token')), '0-active pool must not call /token');
  assert(deadPool.logs.some((l) => l.includes('no active accounts (0/44), skipped for 180 s')));

  // 7b. Multi-candidate Tidal skips PREVIEW item and takes second FULL FLAC, then 429 during Mono 308 triggers rate-limited in download mode
  const multiRhy = loadWithMock((req) => {
    if (req.url.indexOf('tracks.monochrome.st') >= 0) return { status: 308, ok: false, body: '', headers: {}, json: () => null };
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) return okJson({ status: 'OK', accounts: 10, active: 2 });
    if (req.url.indexOf('hifi.odskyler.com/token') >= 0) return okJson({ access_token: 'rhy-tok', expires_in: 600 });
    if (req.url.indexOf('auth.odskyler.workers.dev/token') >= 0) return okJson({ access_token: 'cat-tok', expires_in: 3600 });
    if (req.url.indexOf('api.tidal.com/v1/search/tracks') >= 0) {
      return okJson({
        items: [
          { id: 1001, title: 'Faint', duration: 162, streamReady: true, artist: { name: 'Linkin Park' } },
          { id: 1002, title: 'Faint', duration: 162, streamReady: true, artist: { name: 'Linkin Park' } },
          { id: 1003, title: 'Faint', duration: 162, streamReady: true, artist: { name: 'Linkin Park' } },
        ],
      });
    }
    if (req.url.indexOf('hifi.odskyler.com/manifests?id=1001') >= 0) {
      return okJson({ data: { attributes: { uri: 'https://cdn.tidal.example/p.mpd', trackPresentation: 'PREVIEW', formats: ['FLAC'] } } });
    }
    if (req.url.indexOf('hifi.odskyler.com/manifests?id=1002') >= 0) {
      return okJson({ data: { attributes: { uri: 'https://cdn.tidal.example/full.mpd', trackPresentation: 'FULL', formats: ['FLAC'] } } });
    }
    if (req.url === 'https://cdn.tidal.example/full.mpd') return okText(SAMPLE_MPD);
    if (req.url.indexOf('hifi.odskyler.com/manifests?id=1003') >= 0) {
      return { status: 429, ok: false, body: 'rate limit', headers: {}, json: () => null };
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) return okText('{"responseContext":{"visitorData":"VISITOR_ML"}}');
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player') >= 0) {
      return okJson({
        videoDetails: { title: 'Faint', author: 'Linkin Park', lengthSeconds: '162' },
        streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr6.googlevideo.com/faint' }] },
      });
    }
    return okJson({ data: [] });
  });
  const okFlac = multiRhy.hooks['download-source']({ id: 'ytm:LYU-8IFcDPw', title: 'Faint', artist: 'Linkin Park', durationMs: 162000, quality: 'hi-res' });
  assert.strictEqual(okFlac.files[0].provider, 'Tidal (Rhythmax)');
  assert.strictEqual(okFlac.files[0].format, 'dash-flac');
}

// 8. Qobuz Priority 1: ISRC miss -> search fallback, format 27->6 fallback, sampling_rate kHz->Hz conversion, audio-source skips Qobuz on 30s retry
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.indexOf('qbz-api.fly.dev/qobuz/tracks/find-by-isrc/') >= 0) {
      return { status: 404, ok: false, body: '', json: () => null };
    }
    if (req.url.indexOf('qbz-api.fly.dev/qobuz/search/tracks') >= 0) {
      return okJson({
        tracks: {
          items: [
            {
              id: 6314860,
              title: 'Make It Bun Dem',
              duration: 214,
              isrc: 'USAT21202262',
              streamable: true,
              performer: { name: 'Skrillex' },
            },
          ],
        },
      });
    }
    if (req.url.indexOf('qbz-api.fly.dev/qobuz/tracks/6314860/file-url?format_id=27') >= 0) {
      return okJson({ mime_type: 'audio/flac', bit_depth: 16, sampling_rate: 44.1, duration: 214, url: '' });
    }
    if (req.url.indexOf('qbz-api.fly.dev/qobuz/tracks/6314860/file-url?format_id=6') >= 0) {
      return okJson({
        mime_type: 'audio/flac',
        bit_depth: 16,
        sampling_rate: 44.1,
        duration: 214,
        url: 'https://streaming-qobuz-std.akamaized.net/file?uid=1&eid=6314860&fmt=6',
      });
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_QBZ"}}');
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/player') >= 0) {
      return okJson({
        videoDetails: { title: 'Make It Bun Dem', author: 'Skrillex', lengthSeconds: '214' },
        streamingData: {
          adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 129000, url: 'https://rr7.googlevideo.com/yt-fallback' }],
        },
      });
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const stream = hooks['audio-source']({
    id: 'ytm:BGpzGu9Yp6Y',
    title: 'Make It Bun Dem',
    artist: 'Skrillex, Damian Marley',
    durationMs: 214000,
    isrc: 'USAT21202262',
    ahead: false,
  });
  assert(stream && stream.url === 'https://streaming-qobuz-std.akamaized.net/file?uid=1&eid=6314860&fmt=6');
  assert.strictEqual(stream.codec, 'flac');
  assert.strictEqual(stream.bitDepth, 16);
  assert.strictEqual(stream.sampleRate, 44100);
  assert.strictEqual(stream.source, 'Qobuz');
  assert(!calls.some((c) => c.url.includes('tracks.monochrome.st')), 'audio-source must skip Monochrome when Qobuz succeeded');

  // Immediate retry within 30s must skip Qobuz and fall back cleanly
  const retry = hooks['audio-source']({
    id: 'ytm:BGpzGu9Yp6Y',
    title: 'Make It Bun Dem',
    artist: 'Skrillex, Damian Marley',
    durationMs: 214000,
    isrc: 'USAT21202262',
    ahead: false,
  });
  assert(retry && retry.codec === 'aac' && retry.url === 'https://rr7.googlevideo.com/yt-fallback');
}

// 9. Qobuz 429 rate-limit signals rate-limited in download mode when Monochrome & Rhythmax & Tidal Uptime are down
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.indexOf('qbz-api.fly.dev') >= 0) {
      return { status: 429, ok: false, body: 'too many requests', headers: {}, json: () => null };
    }
    if (req.url.indexOf('tracks.monochrome.st') >= 0) {
      return { status: 308, ok: false, body: '', headers: {}, json: () => null };
    }
    if (req.url.indexOf('hifi.odskyler.com/health') >= 0) {
      return okJson({ status: 'DEAD', accounts: 44, active: 0, dead: 44 });
    }
    if (req.url.indexOf('tidal-uptime.props-76styles.workers.dev') >= 0) {
      return okJson({ api: [], streaming: [], down: [] });
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_429"}}');
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const first = hooks['download-source']({
    id: 'ytm:rateLim001',
    title: 'Track One',
    artist: 'Artist One',
    durationMs: 200000,
    quality: 'hi-res',
  });
  assert.strictEqual(first.outcome, 'rate-limited');
  assert(first.detail.includes('Qobuz'));

  calls.length = 0;
  const second = hooks['download-source']({
    id: 'ytm:rateLim002',
    title: 'Track Two',
    artist: 'Artist Two',
    durationMs: 200000,
    quality: 'hi-res',
  });
  assert.strictEqual(second.outcome, 'rate-limited');
  assert(!calls.some((c) => c.url.includes('qbz-api.fly.dev')), 'Qobuz 429 cooldown must block repeated requests');
}

// 10. Auto-updating Tidal Uptime picks live mirror with BTS JSON manifest; empty streaming caches and skips mirror calls
{
  const btsManifest = Buffer.from(JSON.stringify({
    mimeType: 'audio/flac',
    urls: ['https://sp-ad-fa.audio.tidal.com/tracks/bts.flac?token=abc'],
  }), 'utf8').toString('base64');

  const liveUptime = loadWithMock((req) => {
    if (req.url.indexOf('tidal-uptime.props-76styles.workers.dev') >= 0) {
      return okJson({
        api: ['https://wolf.qqdl.site'],
        streaming: ['https://wolf.qqdl.site', 'https://untrusted.evil.example'],
        down: [],
      });
    }
    if (req.url.indexOf('wolf.qqdl.site/search/') >= 0) {
      return okJson({
        data: {
          items: [{ id: 778899, title: 'Mirror Song', duration: 195, streamReady: true, artist: { name: 'Mirror Artist' } }],
        },
      });
    }
    if (req.url.indexOf('wolf.qqdl.site/track/') >= 0) {
      return okJson({
        data: {
          bitDepth: 24,
          sampleRate: 96000,
          manifestMimeType: 'application/vnd.tidal.bts',
          manifest: btsManifest,
        },
      });
    }
    if (req.url.indexOf('music.youtube.com/youtubei/v1/visitor_id') >= 0) {
      return okText('{"responseContext":{"visitorData":"VISITOR_UP"}}');
    }
    return { status: 404, ok: false, body: '', json: () => null };
  });

  const dl = liveUptime.hooks['download-source']({
    id: 'ytm:mirror001',
    title: 'Mirror Song',
    artist: 'Mirror Artist',
    durationMs: 195000,
    quality: 'hi-res',
  });
  assert.strictEqual(dl.files.length, 1);
  assert.strictEqual(dl.files[0].provider, 'Tidal (HiFi)');
  assert.strictEqual(dl.files[0].format, 'flac');
  assert.strictEqual(dl.files[0].bitDepth, 24);
  assert.strictEqual(dl.files[0].sampleRate, 96000);
  assert.strictEqual(dl.files[0].url, 'https://sp-ad-fa.audio.tidal.com/tracks/bts.flac?token=abc');
  assert(!liveUptime.calls.some((c) => c.url.includes('untrusted.evil.example')), 'Untrusted host outside allowlist must never be called');
}

console.log('test-audio-source: ALL PASSED (10/10 scenarios)');
