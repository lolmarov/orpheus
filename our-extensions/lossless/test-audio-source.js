// Deterministic offline unit tests for our-extensions/lossless/main.js:
// - ZERO requests to removed Monochrome / Tidal HiFi / Rhythmax / song.link domains (even after restart)
// - Qobuz FLAC + YouTube Music fallback (honest AAC vs Opus), no forced HEAD
// - Per-source backoff on 401/403/429/timeout + bounded recovery probe + outage vs not-found
// - Catalog match != confirmed FLAC; honors "Пропустить" (skip_when_no_flac / skip_strict)
// - Audit #16: strict_artist rejects foreign artist before ranking, missing duration across scripts rejected,
//   negative cases, version preservation, direct videoId vs text search
// - Server Source Gateway client: unconnected state, minimal metadata, untrusted URL refusal, graceful failure
'use strict';
const assert = require('assert');
const path = require('path');

const REMOVED_HOST_FRAGMENTS = [
  'monochrome.st',
  'monochrome.tf',
  'tidal-uptime',
  'props-76styles',
  'odskyler',
  'tidal.com',
  'samidy.com',
  'squid.wtf',
  'qqdl.site',
  'spotisaver.net',
  'geeked.wtf',
  'dyamuh.dev',
  'aluratech.org',
  'studentsneed.help',
  'binimum.org',
  'p1nkhamster.xyz',
  'song.link',
];

function loadWithMock(responder, opts) {
  opts = opts || {};
  delete require.cache[require.resolve(path.join(__dirname, 'main.js'))];
  const hooks = {};
  const events = {};
  const calls = [];
  const logs = [];
  const notifications = [];
  const settingsMap = Object.assign({ strict_artist: true, skip_when_no_flac: false, gateway_url: '', gateway_token: '' }, opts.settings || {});
  const storageMap = opts.storage || new Map();

  const ALLOWED_EVENTS = new Set(['track', 'playback', 'auth', 'online', 'setting']);
  global.myspoti = {
    apiVersion: 1,
    extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.6.0' },
    features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
    provide(n, f) { hooks[n] = f; },
    on(n, f) {
      if (!ALLOWED_EVENTS.has(n)) throw new Error('unknown event "' + n + '"');
      events[n] = f;
    },
    log(m) { logs.push(String(m)); },
    notify(m) { notifications.push(String(m)); },
    settings: {
      get: (k) => (Object.prototype.hasOwnProperty.call(settingsMap, k) ? settingsMap[k] : undefined),
    },
    storage: {
      get: (k) => (storageMap.has(k) ? storageMap.get(k) : null),
      set: (k, v) => { storageMap.set(k, v); },
      remove: (k) => { storageMap.delete(k); },
    },
    http: {
      get: (url, reqOpts) => {
        calls.push({ method: 'GET', url, headers: reqOpts && reqOpts.headers, timeout: reqOpts && reqOpts.timeout });
        return responder({ method: 'GET', url, headers: reqOpts && reqOpts.headers, timeout: reqOpts && reqOpts.timeout });
      },
      post: (url, body, reqOpts) => {
        calls.push({ method: 'POST', url, body, headers: reqOpts && reqOpts.headers, timeout: reqOpts && reqOpts.timeout });
        return responder({ method: 'POST', url, body, headers: reqOpts && reqOpts.headers, timeout: reqOpts && reqOpts.timeout });
      },
      head: (url, reqOpts) => {
        calls.push({ method: 'HEAD', url, headers: reqOpts && reqOpts.headers });
        return responder({ method: 'HEAD', url, headers: reqOpts && reqOpts.headers });
      },
      all: (specs) => specs.map((s) => {
        const m = (s.method || 'GET').toUpperCase();
        calls.push({ method: m, url: s.url, body: s.body, headers: s.headers, timeout: s.timeout });
        return responder({ method: m, url: s.url, body: s.body, headers: s.headers, timeout: s.timeout });
      }),
    },
    util: {
      sleep() {},
      base64Encode: (s) => Buffer.from(String(s), 'utf8').toString('base64'),
      base64Decode: (s) => Buffer.from(String(s), 'base64').toString('utf8'),
    },
  };
  require(path.join(__dirname, 'main.js'));
  return { hooks, events, calls, logs, notifications, settingsMap, storageMap };
}

function okJson(obj, headers) {
  const body = JSON.stringify(obj);
  return { status: 200, ok: true, body, headers: headers || {}, json: () => obj };
}
function okText(text, headers) {
  return { status: 200, ok: true, body: text, headers: headers || {}, json: () => null };
}
function httpErr(status, objOrText, headers) {
  const isStr = typeof objOrText === 'string';
  const body = isStr ? objOrText : JSON.stringify(objOrText || {});
  return {
    status,
    ok: false,
    body,
    headers: headers || {},
    json: () => (isStr ? null : objOrText),
  };
}
function assertNoRemovedCalls(calls, context) {
  for (const c of calls) {
    const low = String(c.url || '').toLowerCase();
    for (const frag of REMOVED_HOST_FRAGMENTS) {
      assert(!low.includes(frag), `${context}: unexpected call to removed domain "${frag}": ${c.url}`);
    }
  }
}

// 1. Mocked-network proof of ZERO requests to removed domains (including after simulated restart)
{
  const sharedStorage = new Map([
    ['monochrome_cache', { url: 'https://tracks.monochrome.st/track/1' }],
    ['tidal_uptime_mirrors', ['https://wolf.qqdl.site']],
    ['rhythmax_token', 'old-rhy-tok'],
  ]);
  const responder = (req) => {
    if (req.url.includes('qbz-api.fly.dev/qobuz/search/tracks')) {
      return okJson({ tracks: { items: [{ id: 101, title: 'Clean Song', duration: 200, streamable: true, performer: { name: 'Clean Artist' } }] } });
    }
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/101/file-url')) {
      return okJson({ bit_depth: 16, sampling_rate: 44.1, duration: 200, url: 'https://streaming-qobuz-std.akamaized.net/101.flac' });
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) {
      return okText('{"responseContext":{"visitorData":"VISITOR_1"}}');
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/search')) {
      return okText('{"responseContext":{"visitorData":"VISITOR_1"},"videoId":"vidClean111"}');
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
      return okJson({
        videoDetails: { title: 'Clean Song', author: 'Clean Artist - Topic', lengthSeconds: '200' },
        streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr1.googlevideo.com/clean' }] },
      });
    }
    if (req.url.includes('api.deezer.com/track/isrc:')) return okJson({ id: 999 });
    if (req.url.includes('api.deezer.com/search')) return okJson({ data: [] });
    return httpErr(404, {});
  };

  const firstBoot = loadWithMock(responder, { storage: sharedStorage });
  const dl1 = firstBoot.hooks['download-source']({ id: 'sp1', title: 'Clean Song', artist: 'Clean Artist', durationMs: 200000, quality: 'hi-res' });
  assert.strictEqual(dl1.files[0].provider, 'Qobuz');
  const au1 = firstBoot.hooks['audio-source']({ id: 'ytm:vidClean111', title: 'Clean Song', artist: 'Clean Artist', durationMs: 200000, ahead: false });
  assert(au1 && au1.url);
  firstBoot.events['setting']({ key: 'check' });
  assertNoRemovedCalls(firstBoot.calls, 'initial boot');
  assert(!firstBoot.calls.some((c) => c.method === 'HEAD'), 'Must NOT force HEAD on downloads');

  // Simulated restart: reload main.js with persisted storage
  const secondBoot = loadWithMock(responder, { storage: sharedStorage });
  secondBoot.hooks['download-source']({ id: 'sp1', title: 'Clean Song', artist: 'Clean Artist', durationMs: 200000, quality: 'hi-res' });
  secondBoot.hooks['audio-source']({ id: 'sp1', title: 'Clean Song', artist: 'Clean Artist', durationMs: 200000, ahead: false });
  secondBoot.events['setting']({ key: 'check' });
  assertNoRemovedCalls(secondBoot.calls, 'after simulated restart');
  assert(secondBoot.notifications[0].includes('Аккаунт не подключён'), 'Default gateway check must report Аккаунт не подключён');
}

// 2. Qobuz ISRC miss -> search fallback, format 27->6 fallback, audio-source 30s retry skips Qobuz -> YTM AAC
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/find-by-isrc/')) return httpErr(404, {});
    if (req.url.includes('qbz-api.fly.dev/qobuz/search/tracks')) {
      return okJson({
        tracks: { items: [{ id: 6314860, title: 'Make It Bun Dem', duration: 214, isrc: 'USAT21202262', streamable: true, performer: { name: 'Skrillex' } }] },
      });
    }
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/6314860/file-url?format_id=27')) {
      return okJson({ mime_type: 'audio/flac', bit_depth: 16, sampling_rate: 44.1, duration: 214, url: '' });
    }
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/6314860/file-url?format_id=6')) {
      return okJson({ mime_type: 'audio/flac', bit_depth: 16, sampling_rate: 44.1, duration: 214, url: 'https://streaming-qobuz-std.akamaized.net/file?id=6314860' });
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VISITOR_QBZ"}}');
    if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
      return okJson({
        videoDetails: { title: 'Make It Bun Dem', author: 'Skrillex', lengthSeconds: '214' },
        streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 129500, url: 'https://rr7.googlevideo.com/yt-fallback' }] },
      });
    }
    return httpErr(404, {});
  });

  const stream = hooks['audio-source']({
    id: 'ytm:BGpzGu9Yp6Y', title: 'Make It Bun Dem', artist: 'Skrillex, Damian Marley', durationMs: 214000, isrc: 'USAT21202262', ahead: false,
  });
  assert.strictEqual(stream.url, 'https://streaming-qobuz-std.akamaized.net/file?id=6314860');
  assert.strictEqual(stream.codec, 'flac');
  assert.strictEqual(stream.bitDepth, 16);
  assert.strictEqual(stream.sampleRate, 44100);
  assert.strictEqual(stream.source, 'Qobuz');
  assert(!calls.some((c) => c.method === 'HEAD'), 'No HEAD request allowed');

  const retry = hooks['audio-source']({
    id: 'ytm:BGpzGu9Yp6Y', title: 'Make It Bun Dem', artist: 'Skrillex, Damian Marley', durationMs: 214000, isrc: 'USAT21202262', ahead: false,
  });
  assert.strictEqual(retry.codec, 'aac');
  assert.strictEqual(retry.mimeType, 'audio/mp4');
  assert.strictEqual(retry.url, 'https://rr7.googlevideo.com/yt-fallback');
  assert.strictEqual(retry.source, 'YouTube Music · 130 kbit/s');
}

// 3. Honest AAC vs Opus distinction on YouTube Music
{
  const opusOnly = loadWithMock((req) => {
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VISITOR_OPUS"}}');
    if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
      return okJson({
        videoDetails: { title: 'Opus Track', author: 'Indie Opus', lengthSeconds: '180' },
        streamingData: {
          adaptiveFormats: [{ mimeType: 'audio/webm; codecs="opus"', bitrate: 142000, url: 'https://rr1.googlevideo.com/opus-stream' }],
        },
      });
    }
    return httpErr(404, {});
  });
  const au = opusOnly.hooks['audio-source']({ id: 'ytm:opusOnly123', title: 'Opus Track', artist: 'Indie Opus', durationMs: 180000, ahead: false });
  assert.strictEqual(au.codec, 'opus', 'Opus stream must declare codec opus, never aac');
  assert.strictEqual(au.mimeType, 'audio/webm', 'Opus stream must declare audio/webm');
  assert(au.source.includes('Opus'), 'Source label must honestly identify Opus');

  const dl = opusOnly.hooks['download-source']({ id: 'ytm:opusOnly123', title: 'Opus Track', artist: 'Indie Opus', durationMs: 180000, quality: 'small' });
  assert(!dl.files.some((f) => f.format === 'm4a'), 'download-source must NOT mislabel an Opus/WebM stream as m4a/AAC');
}

// 4. Catalog match alone is NOT confirmed FLAC; check reports catalog only
{
  const { hooks, events, notifications } = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev/qobuz/search/tracks')) {
      return okJson({ tracks: { items: [{ id: 777, title: 'Catalog Only', duration: 200, streamable: true, performer: { name: 'Artist' } }] } });
    }
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/777/file-url')) {
      return httpErr(403, { error: 'forbidden' });
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VISITOR_CAT"}}');
    if (req.url.includes('music.youtube.com/youtubei/v1/search')) return okText('{"responseContext":{"visitorData":"VISITOR_CAT"},"videoId":"catVid11111"}');
    if (req.url.includes('api.deezer.com/track/isrc:')) return okJson({ id: 123 });
    return httpErr(404, {});
  });

  const dl = hooks['download-source']({ id: 'spCat1', title: 'Catalog Only', artist: 'Artist', durationMs: 200000, quality: 'hi-res' });
  assert(!dl.files || !dl.files.some((f) => f.format === 'flac'), 'Catalog match without valid file-url must NOT return FLAC');

  events['setting']({ key: 'check' });
  assert(notifications[0].includes('Qobuz:') && !notifications[0].includes('FLAC ok'), 'Check must not mark catalog search alone as confirmed FLAC');
}

// 5. Per-source backoff on repeated 403/401/429/timeout + bounded recovery probe + outage vs not-found + honor "Пропустить"
{
  const RealDate = Date;
  let fakeNow = 1700000000000;
  global.Date = class extends RealDate {
    constructor(...args) { return args.length ? new RealDate(...args) : new RealDate(fakeNow); }
    static now() { return fakeNow; }
  };
  try {
    let qobuzMode = '403';
    let qobuzCalls = 0;
    const { hooks, calls } = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) {
        qobuzCalls++;
        if (qobuzMode === '403') return httpErr(403, { error: 'forbidden' });
        if (qobuzMode === '429') return httpErr(429, { error: 'rate limited' }, { 'retry-after': '45' });
        if (qobuzMode === '404') return httpErr(404, {});
        if (qobuzMode === 'ok') {
          if (req.url.includes('search/tracks')) {
            return okJson({ tracks: { items: [{ id: 555, title: 'Recovered Track', duration: 190, streamable: true, performer: { name: 'Artist R' } }] } });
          }
          if (req.url.includes('file-url')) {
            return okJson({ bit_depth: 16, sampling_rate: 44.1, duration: 190, url: 'https://streaming-qobuz-std.akamaized.net/555.flac' });
          }
        }
      }
      if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VISITOR_BK"}}');
      if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
        return okJson({
          videoDetails: { title: 'Recovered Track', author: 'Artist R', lengthSeconds: '190' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr1.googlevideo.com/bk' }] },
        });
      }
      return httpErr(404, {});
    });

    // Repeated 403 on public Qobuz triggers server-down/service_unavailable outage (never device_revoked/session_expired) & enters backoff
    const res1 = hooks['download-source']({ id: 'ytm:bk111111111', title: 'Recovered Track', artist: 'Artist R', durationMs: 190000, isrc: 'US0000001', quality: 'hi-res' });
    assert.strictEqual(res1.outcome, 'server-down', '403 outage on public Qobuz must report server-down instead of sign-in');
    assert.strictEqual(res1.reason, 'service_unavailable', 'Public Qobuz 403 must map to service_unavailable, never device_revoked');
    const callsAfterFirst = qobuzCalls;

    // During backoff: Qobuz is skipped (0 new Qobuz calls), audio-source still plays YTM!
    const res2 = hooks['download-source']({ id: 'ytm:bk222222222', title: 'Recovered Track', artist: 'Artist R', durationMs: 190000, isrc: 'US0000002', quality: 'hi-res' });
    assert.strictEqual(qobuzCalls, callsAfterFirst, 'Qobuz must be skipped during backoff');
    assert(res2.outcome, 'During Qobuz outage, download-source must report outage rather than silent AAC');

    const auDuringOutage = hooks['audio-source']({ id: 'ytm:bk111111111', title: 'Recovered Track', artist: 'Artist R', durationMs: 190000, ahead: false });
    assert.strictEqual(auDuringOutage.codec, 'aac', 'audio-source must never block playback during FLAC outage');

    // Advance past backoff: bounded recovery probe runs ONCE and succeeds!
    fakeNow += 305000;
    qobuzMode = 'ok';
    const recovered = hooks['download-source']({ id: 'ytm:bk333333333', title: 'Recovered Track', artist: 'Artist R', durationMs: 190000, quality: 'hi-res' });
    assert.strictEqual(recovered.files[0].provider, 'Qobuz');
    assert.strictEqual(recovered.files[0].format, 'flac');

    // Now test 404 (healthy source, track not found) vs "Пропустить"
    qobuzMode = '404';
    const notFoundAllowAac = hooks['download-source']({ id: 'ytm:nf111111111', title: 'Missing Song', artist: 'Artist R', durationMs: 190000, quality: 'hi-res' });
    assert.strictEqual(notFoundAllowAac.files[0].format, 'm4a', 'Healthy Qobuz 404 allows AAC fallback when Пропустить is off');

    const notFoundSkip = hooks['download-source']({ id: 'ytm:nf111111111', title: 'Missing Song', artist: 'Artist R', durationMs: 190000, quality: 'hi-res', skipWhenNoFlac: true });
    assert.strictEqual(notFoundSkip.outcome, 'quality-unavailable', 'When Пропустить is active and FLAC is unavailable, must return quality-unavailable with no m4a');

    // Test 429 with Retry-After
    qobuzMode = '429';
    const rateLim = hooks['download-source']({ id: 'ytm:rl111111111', title: 'Rate Track', artist: 'Artist R', durationMs: 190000, quality: 'hi-res' });
    assert.strictEqual(rateLim.outcome, 'rate-limited');
    assert(rateLim.retryAfterMs >= 45000, 'Must respect Retry-After header');
  } finally {
    global.Date = RealDate;
  }
}

// 6. Audit #16 negative tests: Sexy Minus, Камелеон (missing duration), Test Drive tutorial, POP IN 2 short, Alice vs Robert
{
  function runYtSearchScenario(track, videos, strictArtist) {
    const { hooks } = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
      if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
      if (req.url.includes('music.youtube.com/youtubei/v1/search')) {
        const rows = videos.map((v) => ({
          videoId: v.id,
          musicVideoType: v.isSong ? 'MUSIC_VIDEO_TYPE_ATV' : 'MUSIC_VIDEO_TYPE_OMV',
        }));
        return okText(JSON.stringify({ responseContext: { visitorData: 'VIS_16' }, contents: rows }));
      }
      if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
        const vid = new URL(req.url).searchParams.get('id');
        const v = videos.find((x) => x.id === vid);
        if (!v) return httpErr(404, {});
        return okJson({
          videoDetails: { title: v.title, author: v.author, lengthSeconds: String(v.sec) },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/' + vid }] },
        });
      }
      return httpErr(404, {});
    }, { settings: { strict_artist: strictArtist !== false } });
    return hooks['download-source'](Object.assign({ quality: 'small' }, track));
  }

  // Sexy Minus -> Got My Number (even with symbol/punctuation in YT title)
  const sexy = runYtSearchScenario(
    { id: 'spSexy', title: 'Sexy Minus', artist: 'Artist S', durationMs: 180000 },
    [{ id: 'vidGot00001', isSong: true, title: 'Got My Number — Official', author: 'Artist S - Topic', sec: 180 }]
  );
  assert.strictEqual(sexy.files.length, 0, 'Sexy Minus must NOT match Got My Number');

  // カメレオン -> Senryo Yakusha with missing durationMs across different scripts
  const cham = runYtSearchScenario(
    { id: 'spCham', title: 'カメレオン', artist: 'King Gnu', durationMs: 0 },
    [{ id: 'vidSenryo01', isSong: true, title: 'Senryo Yakusha', author: 'King Gnu - Topic', sec: 200 }]
  );
  assert.strictEqual(cham.files.length, 0, 'Missing duration across different scripts must NOT match Senryo Yakusha');

  // Test Drive -> video tutorial
  const tut = runYtSearchScenario(
    { id: 'spTut', title: 'Test Drive', artist: 'John Powell', durationMs: 156000 },
    [{ id: 'vidTut00001', isSong: false, title: 'Test Drive (Video Tutorial)', author: 'John Powell', sec: 156 }]
  );
  assert.strictEqual(tut.files.length, 0, 'Test Drive must reject Video Tutorial');

  // POP IN 2 MV short -> full
  const pop = runYtSearchScenario(
    { id: 'spPop', title: 'POP IN 2 MV short', artist: 'B-Komachi', durationMs: 95000 },
    [
      { id: 'vidPopFull1', isSong: true, title: 'POP IN 2', author: 'B-Komachi - Topic', sec: 210 },
      { id: 'vidPopFull2', isSong: true, title: 'POP IN 2 (Full Ver.)', author: 'B-Komachi - Topic', sec: 95 },
    ]
  );
  assert.strictEqual(pop.files.length, 0, 'POP IN 2 MV short must NOT match full version');

  // Alice vs Robert (strict_artist=true rejects foreign artist BEFORE ranking; strict_artist=false allows; title="Alice" by Alice vs Robert also rejected)
  const robertStrict = runYtSearchScenario(
    { id: 'spAlice', title: 'Wonderland', artist: 'Alice', durationMs: 180000 },
    [{ id: 'vidRob00001', isSong: true, title: 'Wonderland', author: 'Robert', sec: 180 }],
    true
  );
  assert.strictEqual(robertStrict.files.length, 0, 'strict_artist=true must reject Robert before ranking');

  const aliceSameTitle = runYtSearchScenario(
    { id: 'spAliceTitle', title: 'Alice', artist: 'Alice', durationMs: 180000 },
    [{ id: 'vidRob00002', isSong: true, title: 'Alice', author: 'Robert', sec: 180 }],
    true
  );
  assert.strictEqual(aliceSameTitle.files.length, 0, 'Title "Alice" by Robert must NOT match artist "Alice"');

  const robertLoose = runYtSearchScenario(
    { id: 'spAlice', title: 'Wonderland', artist: 'Alice', durationMs: 180000 },
    [{ id: 'vidRob00001', isSong: true, title: 'Wonderland', author: 'Robert', sec: 180 }],
    false
  );
  assert.strictEqual(robertLoose.files.length, 1, 'strict_artist=false may pick cover/other artist');
}

// 7. Version preservation: Dracula solo vs JENNIE, ODDTAXI vs SONGS Version, HEAVENLY JUMPSTYLE 128/144/151s
{
  function runYtPick(track, videos) {
    const { hooks } = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
      if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
      if (req.url.includes('music.youtube.com/youtubei/v1/search')) {
        return okText(JSON.stringify({
          responseContext: { visitorData: 'VIS_VER' },
          contents: videos.map((v) => ({ videoId: v.id, musicVideoType: 'MUSIC_VIDEO_TYPE_ATV' })),
        }));
      }
      if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
        const vid = new URL(req.url).searchParams.get('id');
        const v = videos.find((x) => x.id === vid);
        return okJson({
          videoDetails: { title: v.title, author: v.author, lengthSeconds: String(v.sec) },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/' + vid }] },
        });
      }
      return httpErr(404, {});
    });
    return hooks['download-source'](Object.assign({ quality: 'small' }, track));
  }

  // Dracula solo vs JENNIE
  const dracVideos = [
    { id: 'vidDracJenn', title: 'Dracula (with JENNIE)', author: 'Tame Impala, JENNIE', sec: 205 },
    { id: 'vidDracSolo', title: 'Dracula', author: 'Tame Impala', sec: 205 },
  ];
  const soloRes = runYtPick({ id: 'spDrac1', title: 'Dracula', artist: 'Tame Impala', durationMs: 205000 }, dracVideos);
  assert.strictEqual(soloRes.files[0].url, 'https://rr1.googlevideo.com/vidDracSolo', 'Solo Dracula must pick solo, not JENNIE');

  const jennRes = runYtPick({ id: 'spDrac2', title: 'Dracula (with JENNIE)', artist: 'Tame Impala, JENNIE', durationMs: 205000 }, [
    { id: 'vidDracSolo', title: 'Dracula', author: 'Tame Impala', sec: 205 },
    { id: 'vidDracJenn', title: 'Dracula (with JENNIE)', author: 'Tame Impala, JENNIE', sec: 205 },
  ]);
  assert.strictEqual(jennRes.files[0].url, 'https://rr1.googlevideo.com/vidDracJenn', 'Dracula (with JENNIE) must pick JENNIE version, not solo');

  // Dracula (with JENNIE) when ONLY solo exists must reject solo completely
  const jennOnlySolo = runYtPick({ id: 'spDracOnlySolo', title: 'Dracula (with JENNIE)', artist: 'Tame Impala, JENNIE', durationMs: 205000 }, [
    { id: 'vidDracSolo', title: 'Dracula', author: 'Tame Impala', sec: 205 },
  ]);
  assert.strictEqual(jennOnlySolo.files.length, 0, 'Dracula (with JENNIE) must NEVER match solo version');

  // Dracula solo vs JENNIE when JENNIE is ONLY in author metadata (not in title)
  const dracMetaOnly = [
    { id: 'vidDracMtaJ', title: 'Dracula', author: 'Tame Impala, JENNIE', sec: 205 },
    { id: 'vidDracMtaS', title: 'Dracula', author: 'Tame Impala', sec: 205 },
  ];
  const soloMetaRes = runYtPick({ id: 'spDrac3', title: 'Dracula', artist: 'Tame Impala', durationMs: 205000 }, dracMetaOnly);
  assert.strictEqual(soloMetaRes.files[0].url, 'https://rr1.googlevideo.com/vidDracMtaS', 'Solo Dracula must rank exact solo artist above Tame Impala, JENNIE');

  const jennMetaRes = runYtPick({ id: 'spDrac4', title: 'Dracula', artist: 'Tame Impala, JENNIE', durationMs: 205000 }, [
    { id: 'vidDracMtaS', title: 'Dracula', author: 'Tame Impala', sec: 205 },
    { id: 'vidDracMtaJ', title: 'Dracula', author: 'Tame Impala, JENNIE', sec: 205 },
  ]);
  assert.strictEqual(jennMetaRes.files[0].url, 'https://rr1.googlevideo.com/vidDracMtaJ', 'Collab Dracula must rank exact Tame Impala, JENNIE above solo');

  // ODDTAXI vs SONGS Version
  const oddRes = runYtPick({ id: 'spOdd1', title: 'ODDTAXI', artist: 'Skirt, PUNPEE', durationMs: 210000 }, [
    { id: 'vidOddSongs', title: 'ODDTAXI (SONGS Version)', author: 'Skirt, PUNPEE', sec: 210 },
    { id: 'vidOddOrig0', title: 'ODDTAXI', author: 'Skirt, PUNPEE', sec: 210 },
  ]);
  assert.strictEqual(oddRes.files[0].url, 'https://rr1.googlevideo.com/vidOddOrig0', 'ODDTAXI must not pick SONGS Version');

  // HEAVENLY JUMPSTYLE 128/144/151s: 144s target must pick 144s even when 151s appears first
  const hjRes = runYtPick({ id: 'spHj144', title: 'HEAVENLY JUMPSTYLE (Slowed)', artist: 'Artist HJ', durationMs: 144000 }, [
    { id: 'vidHj151000', title: 'HEAVENLY JUMPSTYLE (Super Slowed)', author: 'Artist HJ', sec: 151 },
    { id: 'vidHj144000', title: 'HEAVENLY JUMPSTYLE (Slowed)', author: 'Artist HJ', sec: 144 },
    { id: 'vidHj128000', title: 'HEAVENLY JUMPSTYLE', author: 'Artist HJ', sec: 128 },
  ]);
  assert.strictEqual(hjRes.files[0].url, 'https://rr1.googlevideo.com/vidHj144000', 'HEAVENLY JUMPSTYLE 144s Slowed must pick 144s over 151s/128s');

  // Same-title HEAVENLY JUMPSTYLE cuts distinguished purely by duration (128 / 144 / 151s)
  const hjPlain = [
    { id: 'vidHjP15100', title: 'HEAVENLY JUMPSTYLE', author: 'Artist HJ', sec: 151 },
    { id: 'vidHjP14400', title: 'HEAVENLY JUMPSTYLE', author: 'Artist HJ', sec: 144 },
    { id: 'vidHjP12800', title: 'HEAVENLY JUMPSTYLE', author: 'Artist HJ', sec: 128 },
  ];
  assert.strictEqual(runYtPick({ id: 'spHjP128', title: 'HEAVENLY JUMPSTYLE', artist: 'Artist HJ', durationMs: 128000 }, hjPlain).files[0].url, 'https://rr1.googlevideo.com/vidHjP12800');
  assert.strictEqual(runYtPick({ id: 'spHjP144', title: 'HEAVENLY JUMPSTYLE', artist: 'Artist HJ', durationMs: 144000 }, hjPlain).files[0].url, 'https://rr1.googlevideo.com/vidHjP14400');
  assert.strictEqual(runYtPick({ id: 'spHjP151', title: 'HEAVENLY JUMPSTYLE', artist: 'Artist HJ', durationMs: 151000 }, hjPlain).files[0].url, 'https://rr1.googlevideo.com/vidHjP15100');

  // HEAVENLY JUMPSTYLE wrong speed titles must be rejected even when they are the only candidates
  const hjWrongSpeeds = runYtPick({ id: 'spHjOnlyWrong', title: 'HEAVENLY JUMPSTYLE', artist: 'Artist HJ', durationMs: 128000 }, [
    { id: 'vidHj144000', title: 'HEAVENLY JUMPSTYLE (Slowed)', author: 'Artist HJ', sec: 144 },
    { id: 'vidHj151000', title: 'HEAVENLY JUMPSTYLE (Super Slowed)', author: 'Artist HJ', sec: 151 },
  ]);
  assert.strictEqual(hjWrongSpeeds.files.length, 0, 'HEAVENLY JUMPSTYLE 128s must NOT cross-match Slowed 144s or Super Slowed 151s');
}

// 8. Direct videoId vs text search (Crossed Flames, mcbaise - Alice)
{
  const { hooks, calls } = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
    if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VIS_DIR"}}');
    if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
      const vid = new URL(req.url).searchParams.get('id');
      if (vid === 'crossed1234') {
        return okJson({
          videoDetails: { title: 'Crossed Flames', author: 'Artist CF', lengthSeconds: '195' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/crossed' }] },
        });
      }
      if (vid === 'mcbaiseAlc1') {
        return okJson({
          videoDetails: { title: 'mcbaise - Alice', author: 'mcbaise', lengthSeconds: '220' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/alice' }] },
        });
      }
      if (vid === 'wrongAlice1') {
        return okJson({
          videoDetails: { title: 'Alice', author: 'Random Cover', lengthSeconds: '220' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/wrong' }] },
        });
      }
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/search')) {
      return okText(JSON.stringify({
        responseContext: { visitorData: 'VIS_DIR' },
        contents: [
          { videoId: 'wrongAlice1', musicVideoType: 'MUSIC_VIDEO_TYPE_ATV' },
          { videoId: 'mcbaiseAlc1', musicVideoType: 'MUSIC_VIDEO_TYPE_ATV' },
        ],
      }));
    }
    return httpErr(404, {});
  });

  const direct = hooks['download-source']({ id: 'ytm:crossed1234', title: 'Crossed Flames', artist: 'Artist CF', durationMs: 195000, quality: 'small' });
  assert.strictEqual(direct.files[0].url, 'https://rr1.googlevideo.com/crossed');
  assert(!calls.some((c) => c.url.includes('/youtubei/v1/search')), 'Direct videoId must skip text search');

  calls.length = 0;
  const textSearch = hooks['download-source']({ id: 'spMcbaise', title: 'Alice', artist: 'mcbaise', durationMs: 220000, quality: 'small' });
  assert.strictEqual(textSearch.files[0].url, 'https://rr1.googlevideo.com/alice', 'Text search must reject Random Cover and pick mcbaise - Alice');

  // Text search for Crossed Flames rejects wrong artist
  const cfWrong = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
    if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
    if (req.url.includes('music.youtube.com/youtubei/v1/search')) {
      return okText(JSON.stringify({ responseContext: { visitorData: 'VIS_CF' }, contents: [{ videoId: 'cfWrong0001', musicVideoType: 'MUSIC_VIDEO_TYPE_ATV' }] }));
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
      return okJson({
        videoDetails: { title: 'Crossed Flames', author: 'Wrong Artist', lengthSeconds: '195' },
        streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/cfwrong' }] },
      });
    }
    return httpErr(404, {});
  });
  const cfRes = cfWrong.hooks['download-source']({ id: 'spCrossed', title: 'Crossed Flames', artist: 'Artist CF', durationMs: 195000, quality: 'small' });
  assert.strictEqual(cfRes.files.length, 0, 'Text search for Crossed Flames must reject Wrong Artist');
}

// 9. Server Source Gateway integration: minimal metadata, untrusted URL refusal, graceful failure without silent AAC switch
{
  const capturedBodies = [];
  const gatewayOk = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
    if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
    if (req.url === 'https://gw.tail1234.ts.net/v1/resolve') {
      capturedBodies.push({ headers: req.headers, body: req.body });
      return okJson({
        source_id: 'test_source',
        provider: 'Test Source',
        format: 'flac',
        bit_depth: 24,
        sample_rate: 96000,
        duration_ms: 180000,
        isrc_matched: true,
        grant_url: 'https://gw.tail1234.ts.net:443/v1/grants/grant-abc',
        expires_in: 120,
      });
    }
    if (req.url === 'https://gw.tail1234.ts.net/v1/status') {
      return okJson({ ok: true, sources: [{ id: 'test_source', state: 'connected', state_label: 'Работает' }] });
    }
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VIS_GW"}}');
    if (req.url.includes('music.youtube.com/youtubei/v1/search')) return okText('{"responseContext":{"visitorData":"VIS_GW"},"videoId":"gwVid123456"}');
    if (req.url.includes('api.deezer.com/track/isrc:')) return okJson({ id: 123 });
    return httpErr(404, {});
  }, {
    settings: {
      strict_artist: true,
      gateway_url: 'https://gw.tail1234.ts.net/',
      gateway_token: 'dev-tok-12345',
    },
  });

  const gwDl = gatewayOk.hooks['download-source']({
    id: 'spGw1', title: 'Orpheus Signal', artist: 'Test Artist', album: 'Secret Album', cover: 'https://cover', durationMs: 180000, isrc: 'USTEST0000001', quality: 'hi-res',
  });
  assert.strictEqual(gwDl.files[0].format, 'flac');
  assert.strictEqual(gwDl.files[0].url, 'https://gw.tail1234.ts.net/v1/grants/grant-abc');
  assert.strictEqual(capturedBodies.length, 1);
  assert.strictEqual(capturedBodies[0].headers.Authorization, 'Bearer dev-tok-12345');
  assert(!gatewayOk.calls.some((c) => c.url.includes('/youtubei/v1/search')), 'FLAC download from gateway must NOT waste YouTube search');
  assert(!gatewayOk.calls.some((c) => c.url.includes('qbz-api.fly.dev')), 'FLAC download from gateway must NOT call Qobuz');
  assert.deepStrictEqual(
    Object.keys(capturedBodies[0].body).sort(),
    ['artist', 'catalogId', 'durationMs', 'isrc', 'quality', 'title', 'version'],
    'Gateway request must send ONLY minimal metadata'
  );
  assert(!gatewayOk.storageMap.has('provider_token') && !gatewayOk.storageMap.has('provider_cookie'), 'Zero provider secrets stored in client');

  // Untrusted URL returned by gateway must be refused
  for (const badUrl of ['https://evil.example/a.flac', 'http://169.254.169.254/latest', 'file:///etc/passwd', 'https://tracks.monochrome.st/track/1']) {
    const evilGw = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
      if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
      if (req.url === 'https://gw.tail1234.ts.net/v1/resolve') {
        return okJson({ provider: 'Evil', format: 'flac', url: badUrl });
      }
      return httpErr(404, {});
    }, { settings: { gateway_url: 'https://gw.tail1234.ts.net', gateway_token: 'tok' } });
    const res = evilGw.hooks['download-source']({ id: 'spEvil', title: 'Song', artist: 'Art', durationMs: 180000, quality: 'hi-res' });
    assert(!res.files || !res.files.some((f) => f.url === badUrl), 'Untrusted URL must be refused: ' + badUrl);
  }

  // Gateway 401/503 failure must NOT silently mass-switch to AAC in download-source, and must NOT block audio-source
  const failingGw = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
    if (req.url.includes('api.deezer.com')) return okJson({ data: [] });
    if (req.url === 'https://gw.tail1234.ts.net/v1/resolve') return httpErr(401, { error: 'device_revoked' });
    if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VIS_FAIL"}}');
    if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
      return okJson({
        videoDetails: { title: 'Fallback Play', author: 'Art', lengthSeconds: '180' },
        streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 131000, url: 'https://rr1.googlevideo.com/play' }] },
      });
    }
    return httpErr(404, {});
  }, { settings: { gateway_url: 'https://gw.tail1234.ts.net', gateway_token: 'revoked-tok' } });

  const failDl = failingGw.hooks['download-source']({ id: 'ytm:gwFail11111', title: 'Fallback Play', artist: 'Art', durationMs: 180000, quality: 'hi-res' });
  assert.strictEqual(failDl.outcome, 'sign-in', 'Gateway 401 must fail gracefully with sign-in outcome instead of silent AAC');
  assert.strictEqual(failDl.reason, 'device_revoked', 'Gateway error must propagate exact device_revoked reason');
  assert(!failingGw.calls.some((c) => c.url.includes('/youtubei/v1/search') || c.url.includes('/youtubei/v1/player')), 'Outage download must NOT waste YouTube calls');

  const okAudio = failingGw.hooks['audio-source']({ id: 'ytm:gwFail11111', title: 'Fallback Play', artist: 'Art', durationMs: 180000, ahead: false });
  assert.strictEqual(okAudio.codec, 'aac', 'Gateway failure must never block playback');
}

// 10. Strict download priority: Qobuz FLAC success skips YTM; gateway 403 device_revoked still tries Qobuz first
{
  // 10a: server-less Qobuz FLAC -> zero YTM calls
  const qobuzFirst = loadWithMock((req) => {
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/find-by-isrc/')) {
      return okJson({ id: 42, duration: 200, streamable: true });
    }
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/42/file-url')) {
      return okJson({ bit_depth: 24, sampling_rate: 96, duration: 200, url: 'https://streaming-qobuz-std.akamaized.net/42.flac' });
    }
    return httpErr(404, {});
  });
  const qRes = qobuzFirst.hooks['download-source']({ id: 'spQ1', title: 'FLAC First', artist: 'Artist', durationMs: 200000, isrc: 'USQ0000001', quality: 'hi-res' });
  assert.strictEqual(qRes.files[0].format, 'flac');
  assert(!qobuzFirst.calls.some((c) => c.url.includes('music.youtube.com')), 'Qobuz FLAC hit must NOT launch YouTube search');

  // 10b: gateway 403 device_revoked -> independent Qobuz MUST still run and succeed
  const gwRevokedQobuzOk = loadWithMock((req) => {
    if (req.url === 'https://gw.tail1234.ts.net/v1/resolve') return httpErr(403, { error: 'device_revoked' });
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/find-by-isrc/')) return okJson({ id: 99, duration: 180, streamable: true });
    if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/99/file-url')) {
      return okJson({ bit_depth: 16, sampling_rate: 44.1, duration: 180, url: 'https://streaming-qobuz-std.akamaized.net/99.flac' });
    }
    return httpErr(404, {});
  }, { settings: { gateway_url: 'https://gw.tail1234.ts.net', gateway_token: 'rev-tok' } });
  const revOk = gwRevokedQobuzOk.hooks['download-source']({ id: 'spRevOk', title: 'Saved By Qobuz', artist: 'Artist', durationMs: 180000, isrc: 'USQ0000099', quality: 'cd' });
  assert.strictEqual(revOk.files[0].provider, 'Qobuz');
  assert.strictEqual(revOk.files[0].format, 'flac');
  assert(!gwRevokedQobuzOk.calls.some((c) => c.url.includes('music.youtube.com')), 'No YTM call when Qobuz rescues revoked gateway');

  // 10c: confirmed absence reasons in strict skip mode (not_found, version_mismatch, download_forbidden)
  const forbiddenGw = loadWithMock((req) => {
    if (req.url === 'https://gw.tail1234.ts.net/v1/resolve') return httpErr(403, { error: 'download_forbidden' });
    if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
    return httpErr(404, {});
  }, { settings: { gateway_url: 'https://gw.tail1234.ts.net', gateway_token: 'ok-tok', skip_when_no_flac: true } });
  const forbRes = forbiddenGw.hooks['download-source']({ id: 'spForb', title: 'Private Only', artist: 'Artist', durationMs: 180000, isrc: 'USFORB001', quality: 'cd' });
  assert.strictEqual(forbRes.outcome, 'quality-unavailable');
  assert.strictEqual(forbRes.reason, 'download_forbidden');

  const mismatchGw = loadWithMock((req) => {
    if (req.url === 'https://gw.tail1234.ts.net/v1/resolve') return httpErr(422, { error: 'version_mismatch' });
    if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
    return httpErr(404, {});
  }, { settings: { gateway_url: 'https://gw.tail1234.ts.net', gateway_token: 'ok-tok', skip_when_no_flac: true } });
  const misRes = mismatchGw.hooks['download-source']({ id: 'spMis', title: 'Wrong Cut', artist: 'Artist', durationMs: 180000, isrc: 'USMIS001', quality: 'cd' });
  assert.strictEqual(misRes.outcome, 'quality-unavailable');
  assert.strictEqual(misRes.reason, 'version_mismatch');
}

console.log('test-audio-source: ALL PASSED (10/10 scenarios)');
