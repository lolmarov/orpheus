// Прогон расширения на реальных треках: myspoti.http реализован синхронно через curl,
// как в приложении. Ничего в main.js не переписывается.
const { execFileSync } = require('child_process');
const fs = require('fs');

function httpGet(url, opts) {
  const args = ['-s', '-m', String(Math.ceil(((opts && opts.timeout) || 15000) / 1000)), '-L'];
  const headers = (opts && opts.headers) || {};
  for (const k of Object.keys(headers)) args.push('-H', k + ': ' + headers[k]);
  args.push(url);
  let body = '';
  let status = 0;
  try {
    const res = execFileSync('curl', args.concat(['-w', '\n__STATUS__%{http_code}']), { encoding: 'utf8', maxBuffer: 20 * 1024 * 1024 });
    const m = res.match(/\n__STATUS__(\d+)$/);
    status = m ? parseInt(m[1], 10) : 0;
    body = m ? res.slice(0, m.index) : res;
  } catch (e) {
    return { status: 0, ok: false, body: String(e), json: () => null };
  }
  return {
    status,
    ok: status >= 200 && status < 300,
    body,
    json: () => { try { return JSON.parse(body); } catch (e) { return null; } }
  };
}

let src = fs.readFileSync(__dirname + '/main.js', 'utf8');
src = src.replace(/myspoti\.http\.get/g, 'httpGet');
src = src.replace(/myspoti\.provide\(/g, 'registry.__set(');
src = src.replace(/myspoti\.settings\.get/g, 'settingsGet');
src = src.replace(/myspoti\.log/g, 'log');
src = 'module.exports = function(httpGet, settingsGet, log, registry) {\n' + src + '\n};\n';

const registry = { handlers: {}, __set(n, f) { this.handlers[n] = f; } };
const settings = { qobuz: true, tidal: true, strict_artist: true };
const logs = [];
const mod = { exports: {} };
new Function('module', 'exports', src)(mod, mod.exports);
mod.exports(httpGet, (k) => settings[k], (m) => logs.push(m), registry);

const TRACKS = [
  { name: 'unhappy / s0rrow', t: { title: 'unhappy', artist: 's0rrow', durationMs: 97000, isrc: 'QT6G72582171', quality: 'cd' } },
  { name: 'Hoshi No Arika / Falcom', t: { title: 'Hoshi No Arika', artist: 'Falcom Sound Team jdk', durationMs: 290000, isrc: 'JPC892500232', quality: 'cd' } },
  { name: 'MY JEALOUSY / vivi baby', t: { title: 'MY JEALOUSY', artist: 'vivi baby', durationMs: 150000, isrc: 'QT6G32578110', quality: 'cd' } },
  { name: 'Loser / Tame Impala (контроль)', t: { title: 'Loser', artist: 'Tame Impala', durationMs: 223000, isrc: 'USQX92504224', quality: 'cd' } },
];

for (const { name, t } of TRACKS) {
  logs.length = 0;
  let out;
  try {
    out = registry.handlers['download-source'](t);
  } catch (e) {
    out = 'ОШИБКА: ' + e.message;
  }
  console.log('\n=== ' + name + ' ===');
  if (typeof out === 'string') { console.log('  ' + out); continue; }
  if (!out || !out.length) { console.log('  ничего не найдено'); continue; }
  for (const f of out.slice(0, 3)) {
    console.log('  ' + (f.provider || '?') + ' | ' + f.format + ' | ' + (f.bitDepth || '-') + 'bit | ISRC: ' + (f.isrcMatched ? 'да' : 'нет'));
    console.log('    ' + f.url);
  }
  if (logs.length) console.log('  log: ' + logs.join(' | '));
}
