// Deterministic offline simulation for 500-track playlist outage handling:
// - <=2 gateway network calls during the outage window (never 500 consecutive timeouts)
// - Immediate fallback to independent Qobuz FLAC when Qobuz works
// - Structured outage error (ZERO silent mass AAC downgrade, ZERO wasted YTM calls) when FLAC cannot be verified
// - Backoff escalation up to 300_000 ms (5 min) respecting HTTP Retry-After
// - Single-flight recovery probe lock across concurrent queue items
// - Automatic return to server FLAC once gateway recovers
// - Phone-offline (network_error) vs server-down (service_unavailable) separation + network recovery reset
// - Server-less users (empty gateway_url) still fall back cleanly from Qobuz 404 to YTM
'use strict';
const assert = require('assert');
const path = require('path');

function loadWithMock(responder, opts) {
  opts = opts || {};
  delete require.cache[require.resolve(path.join(__dirname, 'main.js'))];
  const hooks = {};
  const events = {};
  const calls = [];
  const logs = [];
  const settingsMap = Object.assign({
    strict_artist: true,
    skip_when_no_flac: false,
    gateway_url: 'https://gw.example.ts.net',
    gateway_token: 'tok-outage-test',
  }, opts.settings || {});

  const ALLOWED_EVENTS = new Set(['track', 'playback', 'auth', 'online', 'setting']);
  global.myspoti = {
    apiVersion: 1,
    extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.7.1' },
    features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
    provide(n, f) { hooks[n] = f; },
    on(n, f) {
      if (!ALLOWED_EVENTS.has(n)) throw new Error('unknown event "' + n + '"');
      events[n] = f;
    },
    log(m) { logs.push(String(m)); },
    notify() {},
    settings: {
      get: (k) => (Object.prototype.hasOwnProperty.call(settingsMap, k) ? settingsMap[k] : undefined),
    },
    storage: { get: () => null, set() {}, remove() {} },
    http: {
      get: (url, reqOpts) => {
        calls.push({ method: 'GET', url, headers: reqOpts && reqOpts.headers });
        return responder({ method: 'GET', url, headers: reqOpts && reqOpts.headers });
      },
      post: (url, body, reqOpts) => {
        calls.push({ method: 'POST', url, body, headers: reqOpts && reqOpts.headers });
        return responder({ method: 'POST', url, body, headers: reqOpts && reqOpts.headers });
      },
      all: (specs) => specs.map((s) => {
        const m = (s.method || 'GET').toUpperCase();
        calls.push({ method: m, url: s.url, body: s.body, headers: s.headers });
        return responder({ method: m, url: s.url, body: s.body, headers: s.headers });
      }),
    },
    util: {
      sleep() {},
      base64Encode: (s) => Buffer.from(String(s), 'utf8').toString('base64'),
      base64Decode: (s) => Buffer.from(String(s), 'base64').toString('utf8'),
    },
  };
  require(path.join(__dirname, 'main.js'));
  return { hooks, events, calls, logs, settingsMap };
}

function okJson(obj, headers) {
  return { status: 200, ok: true, body: JSON.stringify(obj), headers: headers || {}, json: () => obj };
}
function okText(text) {
  return { status: 200, ok: true, body: text, headers: {}, json: () => null };
}
function httpErr(status, obj, headers) {
  return { status, ok: false, body: JSON.stringify(obj || {}), headers: headers || {}, json: () => (obj || {}) };
}

const RealDate = Date;
let fakeNow = 1700000000000;
global.Date = class extends RealDate {
  constructor(...args) { return args.length ? new RealDate(...args) : new RealDate(fakeNow); }
  static now() { return fakeNow; }
};

try {
  // Scenario A: 500-track playlist download during gateway outage window
  {
    let gwMode = '503';
    let gwCalls = 0;
    let qobuzFlacCount = 0;
    let outageCount = 0;
    let serverDownCount = 0;
    let aacDowngradeCount = 0;
    let ytmCalls = 0;

    const { hooks } = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/v1/resolve') {
        gwCalls++;
        if (gwMode === '503') return httpErr(503, { error: 'service_unavailable' });
        if (gwMode === 'ok') {
          return okJson({
            provider: 'Server FLAC',
            format: 'flac',
            bit_depth: 24,
            sample_rate: 96000,
            duration_ms: 200000,
            isrc_matched: true,
            grant_url: 'https://gw.example.ts.net/v1/grants/ok-' + gwCalls,
          });
        }
      }
      if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/find-by-isrc/')) {
        // Every even-indexed track is available on independent Qobuz.
        const m = /US500(\d+)/.exec(req.url);
        const idx = m ? Number(m[1]) : 1;
        if (idx % 2 === 0) return okJson({ id: 5000 + idx, duration: 200, streamable: true });
        return httpErr(404, {});
      }
      if (req.url.includes('qbz-api.fly.dev/qobuz/search/tracks')) {
        return okJson({ tracks: { items: [] } });
      }
      if (req.url.includes('qbz-api.fly.dev/qobuz/tracks/') && req.url.includes('/file-url')) {
        return okJson({ bit_depth: 16, sampling_rate: 44.1, duration: 200, url: 'https://streaming-qobuz-std.akamaized.net/qobuz.flac' });
      }
      if (req.url.includes('music.youtube.com')) {
        ytmCalls++;
        return okJson({
          videoDetails: { title: 'Track', author: 'Artist', lengthSeconds: '200' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/aac' }] },
        });
      }
      return httpErr(404, {});
    });

    for (let i = 0; i < 500; i++) {
      fakeNow += 50; // 25s total outage window across 500 tracks
      const res = hooks['download-source']({
        id: 'sp' + i,
        title: 'Track ' + i,
        artist: 'Artist ' + i,
        isrc: 'US500' + String(i).padStart(4, '0'),
        durationMs: 200000,
        quality: 'hi-res',
      });
      if (res && res.files && res.files.length) {
        if (res.files[0].format === 'flac' && res.files[0].provider === 'Qobuz') qobuzFlacCount++;
        if (res.files[0].format === 'm4a' || res.files[0].format === 'opus') aacDowngradeCount++;
      } else if (res && res.outcome) {
        outageCount++;
        if (res.outcome === 'server-down' && res.reason === 'service_unavailable') serverDownCount++;
      } else {
        assert.fail('Track ' + i + ' returned neither FLAC nor structured outage: ' + JSON.stringify(res));
      }
    }

    assert(gwCalls <= 2, 'Expected <=2 gateway calls during 500-track outage window, got ' + gwCalls);
    assert(qobuzFlacCount > 0, 'Expected fast fallback to independent Qobuz FLAC during gateway outage');
    assert(serverDownCount > 0, 'Expected structured server-down/service_unavailable outage responses');
    assert.strictEqual(outageCount + qobuzFlacCount, 500, 'Every track must yield FLAC or structured outage');
    assert.strictEqual(aacDowngradeCount, 0, 'ZERO silent mass AAC downgrades allowed during gateway outage');
    assert.strictEqual(ytmCalls, 0, 'ZERO wasted YouTube calls allowed during gateway outage');

    // Recover after backoff expires (advance past 60s window & pacing window)
    fakeNow += 65000;
    gwMode = 'ok';
    const gwCallsBeforeRecover = gwCalls;
    const rec1 = hooks['download-source']({ id: 'spRec1', title: 'Recover 1', artist: 'Artist', isrc: 'USREC0001', durationMs: 200000, quality: 'hi-res' });
    const rec2 = hooks['download-source']({ id: 'spRec2', title: 'Recover 2', artist: 'Artist', isrc: 'USREC0002', durationMs: 200000, quality: 'hi-res' });
    assert.strictEqual(rec1.files[0].provider, 'Server FLAC', 'First probe after backoff must recover server FLAC');
    assert.strictEqual(rec2.files[0].provider, 'Server FLAC', 'Subsequent tracks must automatically return to server FLAC');
    assert.strictEqual(gwCalls - gwCallsBeforeRecover, 2, 'Both recovered tracks should resolve directly on gateway');
  }

  // Scenario B: Escalation to 5 minutes (300_000 ms) + single-flight probing lock across concurrent callers
  {
    let gwCalls = 0;
    let reentrantOutcome = null;
    let hooksRef = null;
    const env = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/v1/resolve') {
        gwCalls++;
        if (gwCalls === 4) {
          // Simulate a concurrent download item entering while recovery probe #4 is in flight!
          reentrantOutcome = hooksRef['download-source']({
            id: 'spConcurrent', title: 'Concurrent', artist: 'Artist', isrc: 'USCONC001', durationMs: 180000, quality: 'cd',
          });
        }
        return httpErr(503, { error: 'service_unavailable' });
      }
      return httpErr(404, {});
    });
    hooksRef = env.hooks;

    // 1st fail -> 60s
    const f1 = env.hooks['download-source']({ id: 'e1', title: 'E1', artist: 'A', isrc: 'USE001', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(f1.outcome, 'server-down');
    assert.strictEqual(f1.reason, 'service_unavailable');
    assert.strictEqual(f1.retryAfterMs, 60000);

    // 2nd fail after 61s (probe failed) -> escalates straight to 300_000 ms (5 min)
    fakeNow += 61000;
    const f2 = env.hooks['download-source']({ id: 'e2', title: 'E2', artist: 'A', isrc: 'USE002', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(f2.outcome, 'server-down');
    assert.strictEqual(f2.retryAfterMs, 300000, 'Failed recovery probe must escalate backoff to 5 minutes (300_000 ms)');

    // At +200s (still within 5 min): 0 gateway calls
    fakeNow += 200000;
    const skipped = env.hooks['download-source']({ id: 'e3', title: 'E3', artist: 'A', isrc: 'USE003', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(skipped.outcome, 'server-down');
    assert.strictEqual(gwCalls, 2, 'Gateway must stay skipped during 5-minute backoff');

    // Reset via token rotation -> tries immediately (call #3)
    env.settingsMap.gateway_token = 'tok-rotated-fresh';
    env.hooks['download-source']({ id: 'e4', title: 'E4', artist: 'A', isrc: 'USE004', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(gwCalls, 3, 'Rotated gateway_token must reset gateway health immediately');

    // Advance past 60s backoff -> call #4 triggers single-flight probe; concurrent item must NOT start probe #5!
    fakeNow += 61000;
    env.hooks['download-source']({ id: 'e5', title: 'E5', artist: 'A', isrc: 'USE005', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(gwCalls, 4, 'Concurrent item during recovery probe must NOT launch a second probe');
    assert(reentrantOutcome && reentrantOutcome.outcome === 'server-down', 'Concurrent item during probe must return outage (no silent AAC)');
  }

  // Scenario C: Retry-After respected on 429 and 503
  {
    const rl = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/v1/resolve') return httpErr(429, { error: 'rate_limited' }, { 'Retry-After': '240' });
      return httpErr(404, {});
    });
    const r429 = rl.hooks['download-source']({ id: 'ra1', title: 'RA1', artist: 'A', isrc: 'USRA01', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(r429.outcome, 'rate-limited');
    assert.strictEqual(r429.reason, 'rate_limited');
    assert.strictEqual(r429.retryAfterMs, 240000);

    const s503 = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/v1/resolve') return httpErr(503, { error: 'service_unavailable' }, { 'Retry-After': '180' });
      return httpErr(404, {});
    });
    const r503 = s503.hooks['download-source']({ id: 'ra2', title: 'RA2', artist: 'A', isrc: 'USRA02', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(r503.outcome, 'server-down');
    assert.strictEqual(r503.reason, 'service_unavailable');
    assert.strictEqual(r503.retryAfterMs, 180000);
  }

  // Scenario D: Phone-offline (network_error) vs server-down (service_unavailable) + network recovery reset
  {
    let offline = true;
    let gwCalls = 0;
    const net = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/v1/resolve') {
        gwCalls++;
        if (offline) throw new Error('ENETUNREACH: Network is unreachable');
        return okJson({
          provider: 'Server FLAC', format: 'flac', bit_depth: 16, sample_rate: 44100,
          grant_url: 'https://gw.example.ts.net/v1/grants/net-ok',
        });
      }
      if (offline) throw new Error('Unable to resolve host "qbz-api.fly.dev"');
      return httpErr(404, {});
    });
    const offRes = net.hooks['download-source']({ id: 'n1', title: 'Offline', artist: 'A', isrc: 'USNET01', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(offRes.outcome, 'network');
    assert.strictEqual(offRes.reason, 'network_error');

    // Network recovery event ('online') resets network_error immediately without waiting for backoff timer
    offline = false;
    net.events['online']({ online: true });
    const backRes = net.hooks['download-source']({ id: 'n2', title: 'Online', artist: 'A', isrc: 'USNET02', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(backRes.files[0].provider, 'Server FLAC');
    assert.strictEqual(gwCalls, 2);
  }

  // Scenario E: Server-less user (gateway_url empty) with Qobuz 404 falls back cleanly to YTM AAC
  {
    const serverless = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) return httpErr(404, {});
      if (req.url.includes('music.youtube.com/youtubei/v1/visitor_id')) return okText('{"responseContext":{"visitorData":"VIS_SL"}}');
      if (req.url.includes('music.youtube.com/youtubei/v1/player')) {
        return okJson({
          videoDetails: { title: 'Clean Miss', author: 'Artist', lengthSeconds: '180' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/sl-aac' }] },
        });
      }
      return httpErr(404, {});
    }, { settings: { gateway_url: '', gateway_token: '' } });

    const slRes = serverless.hooks['download-source']({ id: 'ytm:slClean1111', title: 'Clean Miss', artist: 'Artist', isrc: 'USSL01', durationMs: 180000, quality: 'hi-res' });
    assert.strictEqual(slRes.files[0].format, 'm4a', 'Server-less Qobuz 404 must fall back cleanly to YTM AAC');
  }

  // Scenario F: Public Qobuz 401/403 NEVER emit device_revoked or session_expired (must be service_unavailable)
  {
    for (const st of [401, 403]) {
      const qAuth = loadWithMock((req) => {
        if (req.url.includes('qbz-api.fly.dev')) return httpErr(st, { error: 'device_revoked' });
        return httpErr(404, {});
      }, { settings: { gateway_url: '', gateway_token: '' } });
      const qr = qAuth.hooks['download-source']({ id: 'qa' + st, title: 'QA', artist: 'A', isrc: 'USQA01', durationMs: 180000, quality: 'hi-res' });
      assert.strictEqual(qr.outcome, 'server-down', 'Qobuz ' + st + ' must report server-down, never sign-in');
      assert.strictEqual(qr.reason, 'service_unavailable', 'Qobuz ' + st + ' must report service_unavailable, never device_revoked/session_expired');
    }
  }

  // Scenario G: Qobuz HTTP 200 HTML error page & quota throw do NOT reset health or silently downgrade to AAC
  {
    const htmlQ = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) {
        return { status: 200, ok: true, body: '<html>Bad Gateway</html>', headers: {}, json: () => null };
      }
      if (req.url.includes('music.youtube.com')) {
        return okJson({
          videoDetails: { title: 'HTML Test', author: 'A', lengthSeconds: '180' },
          streamingData: { adaptiveFormats: [{ mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, url: 'https://rr1.googlevideo.com/aac' }] },
        });
      }
      return httpErr(404, {});
    }, { settings: { gateway_url: '', gateway_token: '' } });
    const hr = htmlQ.hooks['download-source']({ id: 'ytm:html1111111', title: 'HTML Test', artist: 'A', isrc: 'USHT01', durationMs: 180000, quality: 'hi-res' });
    assert.strictEqual(hr.outcome, 'server-down', 'HTTP 200 HTML from Qobuz must trigger outage, never silent AAC');
    assert.strictEqual(hr.reason, 'service_unavailable');
    assert(!htmlQ.calls.some((c) => c.url.includes('music.youtube.com')), 'Must NOT call YouTube after Qobuz HTML 200 error');

    const quotaQ = loadWithMock((req) => {
      if (req.url.includes('qbz-api.fly.dev')) throw new Error('quota: too many requests in a minute');
      return httpErr(404, {});
    }, { settings: { gateway_url: '', gateway_token: '' } });
    const qt = quotaQ.hooks['download-source']({ id: 'ytm:quota111111', title: 'Quota Test', artist: 'A', isrc: 'USQT01', durationMs: 180000, quality: 'hi-res' });
    assert.strictEqual(qt.outcome, 'rate-limited', 'Quota exception must return rate-limited, never silent AAC');
    assert.strictEqual(qt.reason, 'rate_limited');
  }

  // Scenario H: Path-prefixed gateway_url preserves prefix for relative /v1/grants/... URLs
  {
    const prefixed = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/sources/v1/resolve') {
        return okJson({
          provider: 'Server FLAC',
          format: 'flac',
          bit_depth: 16,
          sample_rate: 44100,
          grant_url: '/v1/grants/abc123',
        });
      }
      return httpErr(404, {});
    }, { settings: { gateway_url: 'https://gw.example.ts.net/sources', gateway_token: 'tok-pref' } });
    const pr = prefixed.hooks['download-source']({ id: 'pref1', title: 'Pref', artist: 'A', isrc: 'USPR01', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(pr.files[0].url, 'https://gw.example.ts.net/sources/v1/grants/abc123', 'Relative grant_url must keep gateway path prefix');

    const alreadyPrefixed = loadWithMock((req) => {
      if (req.url === 'https://gw.example.ts.net/sources/v1/resolve') {
        return okJson({
          provider: 'Server FLAC',
          format: 'flac',
          bit_depth: 16,
          sample_rate: 44100,
          grant_url: '/sources/v1/grants/xyz789',
        });
      }
      return httpErr(404, {});
    }, { settings: { gateway_url: 'https://gw.example.ts.net/sources', gateway_token: 'tok-pref' } });
    const apr = alreadyPrefixed.hooks['download-source']({ id: 'pref2', title: 'Pref2', artist: 'A', isrc: 'USPR02', durationMs: 180000, quality: 'cd' });
    assert.strictEqual(apr.files[0].url, 'https://gw.example.ts.net/sources/v1/grants/xyz789', 'Already-prefixed grant_url must not double-prefix');
  }

  // Scenario I: Gateway 422 quality_unavailable -> not_found vs version_mismatch/isrc_mismatch -> version_mismatch
  {
    const cases = [
      ['quality_unavailable', 'not_found'],
      ['version_mismatch', 'version_mismatch'],
      ['isrc_mismatch', 'version_mismatch'],
    ];
    for (const [errCode, expectedReason] of cases) {
      const env422 = loadWithMock((req) => {
        if (req.url === 'https://gw.example.ts.net/v1/resolve') return httpErr(422, { error: errCode });
        return httpErr(404, {});
      }, { settings: { skip_when_no_flac: true } });
      const res422 = env422.hooks['download-source']({ id: 'c422-' + errCode, title: 'T', artist: 'A', isrc: 'US422', durationMs: 180000, quality: 'cd' });
      assert.strictEqual(res422.outcome, 'quality-unavailable');
      assert.strictEqual(res422.reason, expectedReason, '422 ' + errCode + ' must map to ' + expectedReason);
    }
  }

  console.log('test-outage-500: ALL PASSED (9/9 scenarios)');
} finally {
  global.Date = RealDate;
}
