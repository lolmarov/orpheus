// Проверка расширения так, как его вызывает Orpheus 2.4.1: полная поверхность хоста —
// http.get/post/all, features (с http.all и download.transform), storage, settings, provide,
// on, log, notify. main.js не переписывается: подменяется только объект myspoti.
'use strict';
const { execFileSync } = require('child_process');
const fs = require('fs');
const path = require('path');

const DIR = __dirname;

function curl(args, timeoutSec) {
  try {
    const res = execFileSync('curl', args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, timeout: timeoutSec * 1000 + 3000 });
    return res;
  } catch (e) {
    return '';
  }
}

function parse(res) {
  const m = res.match(/\n__S__(\d+)$/);
  const status = m ? parseInt(m[1], 10) : 0;
  const body = m ? res.slice(0, m.index) : res;
  return { status, body };
}

function request(spec) {
  const method = (spec.method || 'GET').toUpperCase();
  const timeout = spec.timeout || 15000;
  const args = ['-s', '-m', String(Math.ceil(timeout / 1000)), '-L', '-X', method];
  const headers = spec.headers || {};
  for (const k of Object.keys(headers)) args.push('-H', k + ': ' + headers[k]);
  if (method !== 'GET' && spec.body !== undefined && spec.body !== null) {
    // The host sends a non-string body as JSON and sets the type itself; a test must do the same,
    // or YouTube answers 400 and the lane looks broken when it is not.
    const isObject = typeof spec.body !== 'string';
    const body = isObject ? JSON.stringify(spec.body) : spec.body;
    if (isObject) args.push('-H', 'Content-Type: application/json');
    args.push('--data-binary', body);
  }
  args.push(spec.url, '-w', '\n__S__%{http_code}');
  const started = Date.now();
  const raw = curl(args, Math.ceil(timeout / 1000));
  const { status, body } = parse(raw);
  const ms = Date.now() - started;
  if (!raw) return { error: 'http: timeout or connection failure', ms };
  return {
    status, ok: status >= 200 && status < 300, url: spec.url, body, ms,
    headers: {},
    json: () => { try { return JSON.parse(body); } catch (e) { return null; } },
  };
}

const store = new Map();
const FEATURES = ['http.all', 'download.transform', 'audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'status', 'results', 'util.sleep', 'settings.section'];

const hooks = {};
const events = {};
const logs = [];
let requests = 0;

const myspoti = {
  apiVersion: 1,
  extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '3.0.1' },
  features: FEATURES,
  provide(name, fn) { hooks[name] = fn; },
  on(name, fn) { events[name] = fn; },
  log(...a) { logs.push(a.map(x => typeof x === 'string' ? x : JSON.stringify(x)).join(' ')); },
  notify(text) { logs.push('[notify] ' + text); },
  settings: { get: () => true },
  storage: {
    get: (k) => store.get(k),
    set: (k, v) => { store.set(k, v); },
    remove: (k) => { store.delete(k); },
  },
  http: {
    get(url, opts) { requests++; return request({ url, headers: opts && opts.headers, timeout: opts && opts.timeout }); },
    post(url, body, opts) { requests++; return request({ url, method: 'POST', body, headers: opts && opts.headers, timeout: opts && opts.timeout }); },
    request(spec) { requests++; return request(spec); },
    all(specs) {
      if (specs.length > 4) throw new Error('http.all: at most 4 requests at once');
      // The host sends them at the same time; for the test one after another is enough and the
      // numbers stay honest about how long the whole round takes.
      return specs.map(s => { requests++; return request(s); });
    },
  },
  util: {
    sleep() {},
    base64Encode(s) { return Buffer.from(String(s), 'utf8').toString('base64'); },
    base64Decode(s) { return Buffer.from(String(s), 'base64').toString('utf8'); },
  },
};

global.myspoti = myspoti;
require(path.join(DIR, 'main.js'));

const TRACKS = JSON.parse(fs.readFileSync(process.argv[2] || path.join(DIR, 'tracks.json'), 'utf8'));

function score(f, want) {
  return require('util').inspect(f).length; // not used, keeps the shape visible
}

let ok = 0, partial = 0, none = 0;
const rows = [];

for (const item of TRACKS) {
  logs.length = 0;
  requests = 0;
  const started = Date.now();
  let answer;
  try {
    answer = hooks['download-source'](item);
  } catch (e) {
    answer = { error: String(e && e.message || e) };
  }
  const ms = Date.now() - started;
  const files = (answer && answer.files) || (Array.isArray(answer) ? answer : []);
  const outcome = answer && answer.outcome ? `outcome=${answer.outcome}${answer.detail ? ' (' + answer.detail + ')' : ''}` : '';
  const tag = outcome || (files.length ? (files.length > 1 ? 'OK' : 'ONE') : 'NONE');
  if (files.length > 1) ok++; else if (files.length === 1) partial++; else none++;
  rows.push({ item, files, ms, requests, tag });
  console.log(`\n=== ${item.title} / ${item.artist} [${item.quality}] → ${tag}, ${files.length} файл(ов), ${ms} мс, ${requests} запросов`);
  for (const l of logs) console.log('    log: ' + l);
  files.forEach((f, i) => {
    const extra = f.transform ? ' +transform' : '';
    const u = (f.url || '').slice(0, 70);
    console.log(`    ${i + 1}. ${f.provider} | ${f.format} | ${f.bitDepth || '-'}bit${extra} | ${u}`);
  });
  if (answer && answer.error) console.log('    ОШИБКА: ' + answer.error);
}

console.log(`\nИТОГО: ${ok} с запасом, ${partial} один файл, ${none} пусто — из ${TRACKS.length}`);
process.exitCode = 0;
