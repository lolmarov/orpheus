// Проверка: выбор источника фильтрует выдачу, качество aac320 отдаёт файл.
const { execFileSync } = require('child_process');
const fs = require('fs');

function httpGet(url, opts) {
  const args = ['-s', '-m', '40', '-L'];
  const headers = (opts && opts.headers) || {};
  for (const k of Object.keys(headers)) args.push('-H', k + ': ' + headers[k]);
  args.push(url, '-w', '\n__S__%{http_code}');
  let res = '';
  try {
    res = execFileSync('curl', args, { encoding: 'utf8', maxBuffer: 4e7 });
  } catch (e) {
    return { status: 0, ok: false, json: () => null };
  }
  const m = res.match(/\n__S__(\d+)$/);
  const status = m ? parseInt(m[1], 10) : 0;
  const body = m ? res.slice(0, m.index) : res;
  return { status, ok: status >= 200 && status < 300, json: () => { try { return JSON.parse(body); } catch (e) { return null; } } };
}

let src = fs.readFileSync(__dirname + '/main.js', 'utf8');
src = src.replace(/myspoti\.http\.get/g, 'httpGet');
src = src.replace(/myspoti\.provide\(/g, 'registry.__set(');
src = src.replace(/myspoti\.settings\.get/g, 'settingGet');
src = src.replace(/myspoti\.log/g, 'log');
src = 'module.exports = function(httpGet, settingGet, log, registry) {\n' + src + '\n};\n';

const registry = { handlers: {}, __set(n, f) { this.handlers[n] = f; } };
const mod = { exports: {} };
new Function('module', 'exports', src)(mod, mod.exports);
mod.exports(httpGet, () => true, () => {}, registry);

const TRACK = { title: 'MY JEALOUSY', artist: 'vivi baby', durationMs: 150000, isrc: 'QT6G32578110', quality: 'cd' };

console.log('— выбор источника (качество CD) —');
for (const source of [null, 'qobuz', 'tidal', 'deezer']) {
  const out = registry.handlers['download-source'](Object.assign({ source }, TRACK));
  const names = out.map((f) => f.provider).join(', ');
  console.log('  ' + (source || 'авто').padEnd(8) + ' → ' + (names || 'ничего'));
}

console.log('\n— качество aac320 —');
const aac = registry.handlers['download-source'](Object.assign({}, TRACK, { source: null, quality: 'aac320' }));
console.log('  ' + (aac.map((f) => f.provider + '/' + f.format).join(' → ') || 'ничего'));
