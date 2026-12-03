// Проверка фильтра версий: что отбрасывается как «не та песня», а что пропускается.
// Функции берутся из main.js как есть, чтобы тест не расходился с кодом.
const fs = require('fs');
const src = fs.readFileSync(__dirname + '/main.js', 'utf8');

function grab(name) {
  const start = src.indexOf('function ' + name);
  if (start < 0) throw new Error('нет ' + name);
  let depth = 0, i = src.indexOf('{', start);
  const from = i;
  for (; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}') { depth--; if (depth === 0) break; }
  }
  return src.slice(start, i + 1);
}

const code = [
  grab('norm'),
  (function () {
    const at = src.indexOf('var NOT_THE_SONG');
    const open = src.indexOf('[', at);
    const close = src.indexOf('];', open);
    return 'var NOT_THE_SONG = ' + src.slice(open, close + 1) + ';';
  })(),
  grab('titleOk'),
  'module.exports = titleOk;'
].join('\n');
const mod = { exports: {} };
new Function('module', code)(mod);
const titleOk = mod.exports;

// [запрошенный трек, найденный вариант, ожидание]
const CASES = [
  ['Hoshi No Arika', 'Hoshi No Arika', true, 'оригинал'],
  ['Hoshi No Arika', 'Hoshi No Arika (Less Vocal)', false, 'минусовка'],
  ['Hoshi No Arika', 'Hoshi No Arika (Karaoke Version)', false, 'караоке вместо оригинала'],
  ['Hoshi No Arika', 'Hoshi No Arika Full Ver.', false, 'другая версия'],
  ['MY JEALOUSY', 'MY JEALOUSY (Slowed)', false, 'замедленная'],
  ['unhappy', 'unhappy (Nightcore)', false, 'найткор'],
  ['Song', 'Song (Instrumental)', false, 'инструментал'],
  // Пользователь САМ просит такую версию — она должна качаться.
  ['Hoshi No Arika (Karaoke Version)', 'Hoshi No Arika (Karaoke Version)', true, 'просили караоке'],
  ['Song (Slowed + Reverb)', 'Song (Slowed + Reverb)', true, 'просили замедленную'],
  ['Song (Cover)', 'Song (Cover)', true, 'просили кавер'],
  ['Song [Live]', 'Song (Live at Wembley)', true, 'просили концертную'],
  // Слова, где запретное слово лишь часть другого слова.
  ['Deliverance', 'Deliverance', true, 'live внутри deliverance'],
  ['Discovery', 'Discovery', true, 'cover внутри discovery'],
  ['Alive', 'Alive', true, 'live внутри alive'],
  ['M@GICAL CURE! LOVE SHOT! (feat. Hatsune Miku)', 'M@GICAL☆CURE! LOVE SHOT! (feat. Hatsune Miku)', true, 'декоративные юникод-символы'],
  ['M@GICAL CURE! LOVE SHOT! (feat. Hatsune Miku)', 'Miku', false, 'одиночное слово feat не должно матчить весь трек'],
  ['Purple Lamborghini (with Rick Ross)', 'Purple Lamborghini', true, 'убирает (with ...) в скобках'],
  ['Purple Lamborghini (with Rick Ross)', 'Lamborghini', false, 'не матчит обрубок названия при (with ...)'],
  ['Purple Lamborghini (with Rick Ross)', 'Sucker for Pain (with Logic, Ty Dolla $ign & X Ambassadors)', false, 'другая песня с (with ...)'],
  ['Dance With Me', 'Dance', false, 'with без скобок остаётся частью названия'],
  ['Song [with Guest] (Remix)', 'Song (Remix)', true, 'квадратные скобки [with ...] и сохранение (Remix)'],
];

let ok = 0, bad = 0;
for (const [wanted, found, expect, why] of CASES) {
  const got = titleOk(found, wanted);
  const pass = got === expect;
  if (pass) ok++; else bad++;
  console.log((pass ? '  ok   ' : '  ПЛОХО') + ' | ' + (got ? 'пропущен' : 'отброшен') + ' | ' + why + '   (' + wanted + ' ← ' + found + ')');
}
console.log('\nитого: ' + ok + ' верно, ' + bad + ' ошибок');
process.exit(bad ? 1 : 0);
