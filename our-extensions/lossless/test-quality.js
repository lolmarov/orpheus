// Проверка каскада качества на живых запросах.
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
const settings = { qobuz: true, tidal: true, strict_artist: true };
global.myspoti = {
  apiVersion: 1,
  extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.2.0' },
  features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
  provide(n, f) { hooks[n] = f; },
  on() {},
  log(m) { console.log('    log: ' + m); },
  notify() {},
  settings: { get: (k) => settings[k] },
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

const TRACK = {
  title: 'Hoshi No Arika',
  artist: 'Falcom Sound Team jdk',
  durationMs: 290000,
  isrc: 'JPC892500232'
};

for (const q of ['hi-res', 'cd', 'small']) {
  const res = hooks['download-source'](Object.assign({ quality: q }, TRACK));
  const out = (res && res.files) || (Array.isArray(res) ? res : []);
  console.log('\n' + q + ' → ' + (out.length ? out.length + ' файл(ов)' : 'ничего'));
  out.forEach((f, i) => {
    console.log('  ' + (i + 1) + ') ' + f.provider + ' | ' + f.format + (f.bitDepth ? ' | ' + f.bitDepth + ' бит' : '') + ' | ' + (f.url ? f.url.replace('https://', '') : '[dash-manifest]'));
  });
}
