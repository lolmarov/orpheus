// Проверка: качество hi-res/cd/aac320 на живых запросах и наличие audio-source + download-source.
'use strict';
const { execFileSync } = require('child_process');
const path = require('path');

function httpRequest(spec) {
  const method = (spec.method || 'GET').toUpperCase();
  const timeout = spec.timeout || 40000;
  const args = ['-s', '-m', String(Math.ceil(timeout / 1000)), '-L', '-X', method];
  const headers = spec.headers || {};
  for (const k of Object.keys(headers)) args.push('-H', k + ': ' + headers[k]);
  if (method !== 'GET' && spec.body !== undefined && spec.body !== null) {
    const isObject = typeof spec.body !== 'string';
    const body = isObject ? JSON.stringify(spec.body) : spec.body;
    if (isObject) args.push('-H', 'Content-Type: application/json');
    args.push('--data-binary', body);
  }
  args.push(spec.url, '-w', '\n__S__%{http_code}');
  try {
    const res = execFileSync('curl', args, { encoding: 'utf8', maxBuffer: 4e7 });
    const m = res.match(/\n__S__(\d+)$/);
    const status = m ? parseInt(m[1], 10) : 0;
    const body = m ? res.slice(0, m.index) : res;
    return { status, ok: status >= 200 && status < 300, body, json: () => { try { return JSON.parse(body); } catch (e) { return null; } } };
  } catch (e) {
    return { status: 0, ok: false, error: String(e), body: '', json: () => null };
  }
}

const hooks = {};
global.myspoti = {
  apiVersion: 1,
  extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.2.0' },
  features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
  provide(n, f) { hooks[n] = f; },
  on() {},
  log() {},
  notify() {},
  settings: { get: () => true },
  storage: { get: () => null, set() {}, remove() {} },
  http: {
    get: (url, opts) => httpRequest({ url, headers: opts && opts.headers, timeout: opts && opts.timeout }),
    post: (url, body, opts) => httpRequest({ url, method: 'POST', body, headers: opts && opts.headers, timeout: opts && opts.timeout }),
    request: (spec) => httpRequest(spec),
    all: (specs) => specs.map((s) => httpRequest(s)),
  },
  util: {
    sleep() {},
    base64Encode: (s) => Buffer.from(String(s), 'utf8').toString('base64'),
    base64Decode: (s) => Buffer.from(String(s), 'base64').toString('utf8'),
  },
};

require(path.join(__dirname, 'main.js'));

const TRACK = { id: 'testTrack', title: 'MY JEALOUSY', artist: 'vivi baby', durationMs: 150000, isrc: 'QT6G32578110', quality: 'cd' };

console.log('— download-source (CD) —');
const resCd = hooks['download-source'](TRACK);
const cdFiles = (resCd && resCd.files) || [];
console.log('  cd → ' + (cdFiles.map((f) => f.provider + '/' + f.format).join(', ') || 'ничего'));

console.log('\n— audio-source (live stream) —');
const stream = hooks['audio-source'](Object.assign({ ahead: false }, TRACK));
console.log('  stream → ' + (stream ? (stream.source + ' | ' + stream.codec + ' | ' + (stream.url || '[dash]')) : 'ничего'));

console.log('\n— качество aac320 —');
const aacRes = hooks['download-source'](Object.assign({}, TRACK, { quality: 'aac320' }));
const aac = (aacRes && aacRes.files) || [];
console.log('  ' + (aac.map((f) => f.provider + '/' + f.format).join(' → ') || 'ничего'));
