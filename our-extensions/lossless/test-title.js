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
  grab('norm('),
  (function () {
    const at = src.indexOf('var NOT_THE_SONG');
    const open = src.indexOf('[', at);
    const close = src.indexOf('];', open);
    return 'var NOT_THE_SONG = ' + src.slice(open, close + 1) + ';';
  })(),
  grab('hasNonLatin'),
  grab('titleOk'),
  'module.exports = titleOk;'
].join('\n');
const mod = { exports: {} };
new Function('module', code)(mod);
const titleOk = mod.exports;

// [запрошенный трек, найденный вариант, ожидание, пояснение, исполнитель (необязательно)]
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
  // U-03: безопасные суффиксы издания/саундтрека/официалки снимаются у wanted.
  ['Test Drive (From How To Train Your Dragon)', 'Test Drive', true, 'суффикс (From ...) не мешает оригиналу'],
  ['Test Drive', 'Test Drive (From How To Train Your Dragon)', true, 'суффикс (From ...) у найденного'],
  ['Test Drive (From How To Train Your Dragon)', 'Drive', false, 'обрубок названия при (From ...)'],
  ['Song (Original Soundtrack)', 'Song', true, '(Original Soundtrack) снят'],
  ['Song (Original Motion Picture Soundtrack)', 'Song', true, '(Original ... Soundtrack) снят'],
  ['Song (Original Score)', 'Song', true, '(Original Score) снят'],
  ['Song (Official Audio)', 'Song', true, '(Official Audio) снят'],
  ['Song (Official Video)', 'Song', true, '(Official Video) снят'],
  ['Song (Official Lyric Video)', 'Song', true, '(Official Lyric Video) снят'],
  ['Song (Official Audio)', 'Different Tune', false, 'чужое название с (Official Audio)'],
  ['Song (Original Soundtrack)', 'Song (Remix)', false, 'ремикс под видом саундтрека'],
  ['Song (Official Audio)', 'Song (Cover)', false, 'кавер под видом официалки'],
  ['Song (Official Video)', 'Song (Karaoke Version)', false, 'караоке под видом официалки'],
  ['Test Drive (From How To Train Your Dragon)', 'Test Drive (Live)', false, 'концертная запись при (From ...)'],
  ['Song (Original Score)', 'Song (Instrumental)', false, 'инструментал при (Original Score)'],
  ['Song (Original Soundtrack)', 'Song (Acoustic)', false, 'акустика при (Original Soundtrack)'],
  // U-03: префикс исполнителя снимается только если совпадает с реальным артистом.
  ['King Gnu - カメレオン', 'カメレオン', true, 'префикс артиста снят у wanted', 'King Gnu'],
  ['カメレオン', 'King Gnu - カメレオン', true, 'префикс артиста снят у найденного', 'King Gnu'],
  ['King Gnu - カメレオン', 'カメレオン', false, 'префикс артиста не снимается без совпадения исполнителя'],
  ['King Gnu - カメレオン', 'カメレオン (Remix)', false, 'ремикс с префиксом артиста', 'King Gnu'],
  // U-03: двуязычная пара разных письменностей — только при точном совпадении половины и проверке артиста.
  ['星の在り処 - Hoshi No Arika', '星の在り処', true, 'двуязычная пара, первая половина', 'Suara'],
  ['星の在り処 - Hoshi No Arika', 'Hoshi No Arika', true, 'двуязычная пара, вторая половина', 'Suara'],
  ['星の在り処 - Hoshi No Arika', '星の在り処', false, 'двуязычная пара без артиста не принимается'],
  ['星の在り処 - Hoshi No Arika', '在り処', false, 'двуязычная пара: половина не точная', 'Suara'],
  ['星の在り処 - Hoshi No Arika', 'Hoshi No Arika (Live)', false, 'двуязычная пара: концертная запись', 'Suara'],
  ['星の在り処 - Hoshi No Arika', 'Hoshi No Arika (Cover)', false, 'двуязычная пара: кавер', 'Suara'],
  // Audit #16 & version preservation: negative and strict version cases.
  ['Sexy Minus', 'Got My Number', false, 'не матчит чужое название'],
  ['カメレオン', 'Senryo Yakusha', false, 'разные названия на разных письменностях без длительности', 'King Gnu'],
  ['Test Drive', 'Test Drive (Video Tutorial)', false, 'видеоурок отброшен'],
  ['Test Drive', 'Test Drive Guitar Tutorial', false, 'гитарный урок отброшен'],
  ['POP IN 2 MV short', 'POP IN 2', false, 'короткая версия не матчит полную'],
  ['POP IN 2 MV short', 'POP IN 2 (Full Ver.)', false, 'короткая версия не матчит Full Ver'],
  ['POP IN 2 (Short Ver.)', 'POP IN 2 (Short Ver.)', true, 'короткая версия к короткой'],
  ['Dracula', 'Dracula (feat. JENNIE)', false, 'сольная версия не принимает чужой feat', 'Tame Impala'],
  ['Dracula', 'Dracula (with JENNIE)', false, 'сольная версия не принимает чужой with', 'Tame Impala'],
  ['Dracula (with JENNIE)', 'Dracula (with JENNIE)', true, 'версия с JENNIE к версии с JENNIE', 'Tame Impala, JENNIE'],
  ['ODDTAXI', 'ODDTAXI (SONGS Version)', false, 'оригинал не принимает SONGS Version', 'Skirt, PUNPEE'],
  ['ODDTAXI (SONGS Version)', 'ODDTAXI', false, 'SONGS Version не принимает оригинал', 'Skirt, PUNPEE'],
  ['ODDTAXI (SONGS Version)', 'ODDTAXI (SONGS Version)', true, 'SONGS Version к SONGS Version', 'Skirt, PUNPEE'],
  ['HEAVENLY JUMPSTYLE (Slowed)', 'HEAVENLY JUMPSTYLE (Super Slowed)', false, 'Slowed не принимает Super Slowed'],
  ['HEAVENLY JUMPSTYLE (Super Slowed)', 'HEAVENLY JUMPSTYLE (Slowed)', false, 'Super Slowed не принимает Slowed'],
  ['HEAVENLY JUMPSTYLE (Super Slowed)', 'HEAVENLY JUMPSTYLE (Super Slowed)', true, 'Super Slowed к Super Slowed'],
  ['HEAVENLY JUMPSTYLE', 'HEAVENLY JUMPSTYLE (Slowed)', false, 'оригинал не принимает Slowed'],
  ['HEAVENLY JUMPSTYLE', 'HEAVENLY JUMPSTYLE (Super Slowed)', false, 'оригинал не принимает Super Slowed'],
  ['HEAVENLY JUMPSTYLE', 'HEAVENLY JUMPSTYLE (Sped Up)', false, 'оригинал не принимает Sped Up'],
  ['Test Drive', 'Test Drive (Piano Tutorial)', false, 'фортепианный урок отброшен'],
  ['Test Drive', 'Test Drive Lesson', false, 'урок отброшен'],
  ['POP IN 2', 'POP IN 2 (Short Ver.)', false, 'полная версия не матчит Short Ver'],
  ['POP IN 2 (Full Ver.)', 'POP IN 2 (Short Ver.)', false, 'Full Ver не матчит Short Ver'],
  // Russian conjunction 'и' inside feat credits
  ['Damascus (feat. Yasiin Bey и Omar Souleyman)', 'Damascus (feat. Yasiin Bey & Omar Souleyman)', true, 'русский союз и в feat', 'Gorillaz'],
  ['Orange County (feat. Bizarrap и Kara Jackson)', 'Orange County (feat. Bizarrap, Kara Jackson)', true, 'русский союз и с запятой', 'Gorillaz'],
];

let ok = 0, bad = 0;
for (const [wanted, found, expect, why, artist] of CASES) {
  const got = titleOk(found, wanted, artist);
  const pass = got === expect;
  if (pass) ok++; else bad++;
  console.log((pass ? '  ok   ' : '  ПЛОХО') + ' | ' + (got ? 'пропущен' : 'отброшен') + ' | ' + why + '   (' + wanted + ' ← ' + found + ')');
}
console.log('\nитого: ' + ok + ' верно, ' + bad + ' ошибок');
process.exit(bad ? 1 : 0);
