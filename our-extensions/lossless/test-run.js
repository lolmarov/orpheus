// Прогон расширения на реальных треках: myspoti реализован синхронно через curl,
// как в приложении. Ничего в main.js не переписывается.
'use strict';
const { execFileSync } = require('child_process');
const path = require('path');

function httpRequest(spec) {
  const method = (spec.method || 'GET').toUpperCase();
  const timeout = spec.timeout || 15000;
  const args = ['-s', '-m', String(Math.ceil(timeout / 1000)), '-L', '-X', method];
  const headers = spec.headers || {};
  for (const k of Object.keys(headers)) args.push('-H', k + ': ' + headers[k]);
  if (method !== 'GET' && spec.body !== undefined && spec.body !== null) {
    const isObject = typeof spec.body !== 'string';
    const body = isObject ? JSON.stringify(spec.body) : spec.body;
    if (isObject) args.push('-H', 'Content-Type: application/json');
    args.push('--data-binary', body);
  }
  args.push(spec.url, '-w', '\n__STATUS__%{http_code}');
  try {
    const res = execFileSync('curl', args, { encoding: 'utf8', maxBuffer: 20 * 1024 * 1024 });
    const m = res.match(/\n__STATUS__(\d+)$/);
    const status = m ? parseInt(m[1], 10) : 0;
    const body = m ? res.slice(0, m.index) : res;
    return {
      status,
      ok: status >= 200 && status < 300,
      body,
      json: () => { try { return JSON.parse(body); } catch (e) { return null; } },
    };
  } catch (e) {
    return { status: 0, ok: false, error: String(e), body: '', json: () => null };
  }
}

const hooks = {};
const events = {};
const logs = [];
const settings = { qobuz: true, tidal: true, strict_artist: true };
const store = new Map();

global.myspoti = {
  apiVersion: 1,
  extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.2.0' },
  features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
  provide(n, f) { hooks[n] = f; },
  on(n, f) { events[n] = f; },
  log(...a) { logs.push(a.map((x) => typeof x === 'string' ? x : JSON.stringify(x)).join(' ')); },
  notify(t) { logs.push('[notify] ' + t); },
  settings: { get: (k) => settings[k] },
  storage: { get: (k) => store.get(k), set: (k, v) => store.set(k, v), remove: (k) => store.delete(k) },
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

const TRACKS = [
  { name: 'unhappy / s0rrow', t: { title: 'unhappy', artist: 's0rrow', durationMs: 97000, isrc: 'QT6G72582171', quality: 'cd' } },
  { name: 'Hoshi No Arika / Falcom', t: { title: 'Hoshi No Arika', artist: 'Falcom Sound Team jdk', durationMs: 290000, isrc: 'JPC892500232', quality: 'cd' } },
  { name: 'MY JEALOUSY / vivi baby', t: { title: 'MY JEALOUSY', artist: 'vivi baby', durationMs: 150000, isrc: 'QT6G32578110', quality: 'cd' } },
  { name: 'Loser / Tame Impala (контроль)', t: { title: 'Loser', artist: 'Tame Impala', durationMs: 223000, isrc: 'USQX92504224', quality: 'cd' } },
  { name: 'Blinding Lights / YTM id', t: { id: 'ytm:4NRXx6U8ABQ', title: 'Blinding Lights', artist: 'The Weeknd', durationMs: 200000, quality: 'cd' } },
];

for (const { name, t } of TRACKS) {
  logs.length = 0;
  let res;
  try {
    res = hooks['download-source'](t);
  } catch (e) {
    res = 'ОШИБКА: ' + e.message;
  }
  console.log('\n=== ' + name + ' ===');
  if (typeof res === 'string') { console.log('  ' + res); continue; }
  const out = (res && res.files) || (Array.isArray(res) ? res : []);
  if (!out.length) {
    console.log('  ничего не найдено' + (res && res.outcome ? ' (' + res.outcome + ')' : ''));
    if (logs.length) console.log('  log: ' + logs.join(' | '));
    continue;
  }
  for (const f of out.slice(0, 3)) {
    console.log('  ' + (f.provider || '?') + ' | ' + f.format + ' | ' + (f.bitDepth || '-') + 'bit | ISRC: ' + (f.isrcMatched ? 'да' : 'нет'));
    console.log('    ' + (f.url || '[dash-manifest]'));
  }
  if (logs.length) console.log('  log: ' + logs.join(' | '));
}

console.log('\n=== audio-source probe (Blinding Lights) ===');
logs.length = 0;
const stream = hooks['audio-source']({ id: '0VjIjW4GlUZAMYd2vXMi3b', title: 'Blinding Lights', artist: 'The Weeknd', durationMs: 200000, isrc: 'USUG11904206', ahead: false });
console.log('  stream:', stream ? (stream.source + ' | ' + stream.codec + ' | ' + (stream.url ? stream.url.slice(0, 70) : '[dash-manifest]')) : 'null');
