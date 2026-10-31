// Проверка каскада качества на живых запросах.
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
const settings = { qobuz: true, tidal: true, strict_artist: true };
const mod = { exports: {} };
new Function('module', 'exports', src)(mod, mod.exports);
mod.exports(httpGet, (k) => settings[k], (m) => console.log('    log: ' + m), registry);

const TRACK = {
  title: 'Hoshi No Arika',
  artist: 'Falcom Sound Team jdk',
  durationMs: 290000,
  isrc: 'JPC892500232'
};

for (const q of ['hi-res', 'cd', 'small']) {
  const out = registry.handlers['download-source'](Object.assign({ quality: q }, TRACK));
  console.log('\n' + q + ' → ' + (out.length ? out.length + ' файл(ов)' : 'ничего'));
  out.forEach((f, i) => {
    console.log('  ' + (i + 1) + ') ' + f.provider + ' | ' + f.format + (f.bitDepth ? ' | ' + f.bitDepth + ' бит' : '') + ' | ' + f.url.replace('https://', ''));
  });
}
