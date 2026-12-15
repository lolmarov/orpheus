// listening.test.cjs
const listening = require('./listening.js');
const assert = require('node:assert/strict');

const base = {
  id: 1, kind: 'music', title: 'T', artist: 'A', genre: 'pop',
  day: '2024-01-10', mins: 3, entry: 'Поиск', liked: false,
  visible: true, videoType: 'official',
};
const ev = (over) => ({ ...base, ...over, id: base.id++ });
const FROM = '2024-01-01';
const TO = '2024-01-31';
const pk = (list) => list.map((e) => [e.artist, e.title, e.day]);

// пустые события / пустой вход
{
  assert.deepEqual(listening([], FROM, TO), { music: [], clips: [], returns: [], discoveries: [] });
  assert.deepEqual(listening(null, FROM, TO), { music: [], clips: [], returns: [], discoveries: [] });
}

// клип DARE: официальный видимый клип попадает в music с kind=music, в clips и считается для returns
{
  const events = [
    ev({ artist: 'Gorillaz', title: 'DARE', day: '2023-11-01' }),
    ev({ kind: 'clip', artist: 'Gorillaz', title: 'DARE', day: '2024-01-10', videoType: 'official', visible: true }),
    ev({ kind: 'clip', artist: 'Gorillaz', title: 'DARE', day: '2024-01-11', videoType: 'official', visible: true }),
    ev({ kind: 'clip', artist: 'Gorillaz', title: 'DARE', day: '2024-01-12', videoType: 'official', visible: true }),
  ];
  const out = listening(events, FROM, TO);
  assert.deepEqual(pk(out.music), [
    ['Gorillaz', 'DARE', '2023-11-01'],
    ['Gorillaz', 'DARE', '2024-01-10'],
    ['Gorillaz', 'DARE', '2024-01-11'],
    ['Gorillaz', 'DARE', '2024-01-12'],
  ]);
  assert.equal(out.music.every((e) => e.kind === 'music'), true);
  assert.equal(out.clips.length, 3);
  assert.equal(out.clips.every((e) => e.kind === 'clip'), true);
  assert.deepEqual(out.returns, [{ artist: 'Gorillaz', title: 'DARE', count: 3, gap: 70, days: 3 }]);
}

// аудио + клип одного трека: считаются вместе
{
  const events = [
    ev({ artist: 'X', title: 'H', day: '2023-12-01' }),
    ev({ artist: 'X', title: 'H', day: '2024-01-05' }),
    ev({ kind: 'clip', artist: 'X', title: 'H', day: '2024-01-06' }),
    ev({ artist: 'X', title: 'H', day: '2024-01-06' }),
  ];
  const out = listening(events, FROM, TO);
  assert.equal(out.music.length, 4);
  assert.equal(out.clips.length, 1);
  assert.deepEqual(out.returns, [{ artist: 'X', title: 'H', count: 3, gap: 35, days: 2 }]);
}

// дубли импорта: одинаковый id — одна запись, вход не мутируется
{
  const events = [
    ev({ artist: 'D', title: 'Dup', day: '2024-01-10' }),
    ev({ artist: 'D', title: 'Dup', day: '2024-01-10' }),
    ev({ kind: 'clip', artist: 'D', title: 'Dup', day: '2024-01-10' }),
    ev({ kind: 'clip', artist: 'D', title: 'Dup', day: '2024-01-10' }),
  ];
  events[1] = { ...events[0] };
  events[3] = { ...events[2] };
  const snapshot = JSON.stringify(events);
  const out = listening(events, FROM, TO);
  assert.equal(JSON.stringify(events), snapshot);
  assert.equal(out.music.length, 2);
  assert.equal(out.clips.length, 1);
  assert.deepEqual(out.discoveries, [{ artist: 'D', title: 'Dup', day: '2024-01-10', entry: 'Поиск', count: 2 }]);
}

// фоновое видео: не официальное / невидимое не попадает ни в music, ни в clips
{
  const events = [
    ev({ kind: 'clip', artist: 'B', title: 'BG', day: '2024-01-05', videoType: 'background' }),
    ev({ kind: 'clip', artist: 'B', title: 'BG2', day: '2024-01-06', videoType: 'background', visible: true }),
    ev({ kind: 'clip', artist: 'B', title: 'CANVAS', day: '2024-01-07', videoType: 'canvas' }),
    ev({ kind: 'clip', artist: 'B', title: 'HIDDEN', day: '2024-01-08', videoType: 'official', visible: false }),
    ev({ kind: 'clip', artist: 'B', title: 'OK', day: '2024-01-09', videoType: 'official', visible: true }),
  ];
  const out = listening(events, FROM, TO);
  assert.deepEqual(pk(out.music), [['B', 'OK', '2024-01-09']]);
  assert.deepEqual(pk(out.clips), [['B', 'OK', '2024-01-09']]);
  assert.deepEqual(out.discoveries.map((d) => d.title), ['OK']);
}

// границы периода включительно; music — со всей истории, clips — только в периоде
{
  const events = [
    ev({ artist: 'E', title: 'Before', day: '2023-12-31' }),
    ev({ artist: 'E', title: 'Start', day: '2024-01-01' }),
    ev({ kind: 'clip', artist: 'E', title: 'LastDay', day: '2024-01-31' }),
    ev({ artist: 'E', title: 'After', day: '2024-02-01' }),
    ev({ kind: 'clip', artist: 'E', title: 'ClipBefore', day: '2023-12-31' }),
    ev({ kind: 'clip', artist: 'E', title: 'ClipAfter', day: '2024-02-01' }),
  ];
  const out = listening(events, FROM, TO);
  assert.deepEqual(pk(out.music), [
    ['E', 'Before', '2023-12-31'],
    ['E', 'ClipBefore', '2023-12-31'],
    ['E', 'Start', '2024-01-01'],
    ['E', 'LastDay', '2024-01-31'],
    ['E', 'After', '2024-02-01'],
    ['E', 'ClipAfter', '2024-02-01'],
  ]);
  assert.deepEqual(pk(out.clips), [['E', 'LastDay', '2024-01-31']]);
  assert.deepEqual(out.discoveries, []);
  // перевёрнутый период
  assert.deepEqual(listening(events, TO, FROM), { music: [], clips: [], returns: [], discoveries: [] });
}

// единичный возврат (нет >=3 включений) и несколько включений за один день
{
  const events = [
    ev({ title: 'One', day: '2023-11-01' }),
    ev({ title: 'One', day: '2024-01-10' }),
    ev({ title: 'SameDay', day: '2023-11-01' }),
    ev({ title: 'SameDay', day: '2024-01-10' }),
    ev({ title: 'SameDay', day: '2024-01-10' }),
    ev({ title: 'SameDay', day: '2024-01-10' }),
  ];
  const { returns } = listening(events, FROM, TO);
  assert.deepEqual(returns, []);
}

// разрыв 29 суток — не возврат; ровно 30 — возврат
{
  const events = [
    ev({ title: 'G29', day: '2023-12-03' }),
    ev({ title: 'G30', day: '2023-12-02' }),
    ...['G29','G30'].flatMap(title=>['2024-01-01','2024-01-02','2024-01-03'].map(day=>ev({title,day}))),
  ];
  const { returns } = listening(events, FROM, TO);
  assert.deepEqual(returns, [{ artist: 'A', title: 'G30', count: 3, gap: 30, days: 3 }]);
}

// разрыв внутри длинного периода: последнее прослушивание после возврата — новее
{
  const events = [
    ev({ title: 'Mid', day: '2023-06-01' }),
    ev({ title: 'Mid', day: '2023-12-15' }),
    ev({ title: 'Mid', day: '2023-12-20' }),
    ev({ title: 'Mid', day: '2023-12-21' }),
    ev({ title: 'Mid', day: '2024-01-10' }),
  ];
  const { returns } = listening(events, "2023-05-01", TO);
  assert.deepEqual(returns, [{ artist: 'A', title: 'Mid', count: 3, gap: 197, days: 3 }]);
}

// частый возврат: count только после возврата, сортировка по убыванию count
{
  const events = [
    ev({ title: 'Freq', day: '2023-11-01' }),
    ev({ title: 'Freq', day: '2023-11-02' }),
    ev({ title: 'Freq', day: '2023-11-03' }),
    ...['2024-01-02', '2024-01-03', '2024-01-04', '2024-01-05', '2024-01-06'].map((d) => ev({ title: 'Freq', day: d })),
    ev({ title: 'Less', day: '2023-11-01' }),
    ...['2024-01-02', '2024-01-03', '2024-01-04'].map((d) => ev({ title: 'Less', day: d })),
  ];
  const { returns } = listening(events, FROM, TO);
  assert.deepEqual(returns, [
    { artist: 'A', title: 'Freq', count: 5, gap: 60, days: 5 },
    { artist: 'A', title: 'Less', count: 3, gap: 62, days: 3 },
  ]);
}

// новые артисты: только первое вхождение в период, true first, сортировка по count
{
  const events = [
    ev({ artist: 'New1', title: 'n1', day: '2024-01-05', entry: 'ИИ DJ' }),
    ev({ artist: 'New1', title: 'n1b', day: '2024-01-06', entry: 'Плейлист' }),
    ev({ artist: 'New2', title: 'n2', day: '2024-01-07' }),
    ev({ artist: 'New2', title: 'n2', day: '2024-01-08' }),
    ev({ artist: 'New2', title: 'n2', day: '2024-01-09' }),
    ev({ artist: 'Old', title: 'o', day: '2023-12-01' }),
    ev({ artist: 'Old', title: 'o', day: '2024-01-02' }),
    ev({ artist: 'Later', title: 'l', day: '2024-02-01' }),
  ];
  const { discoveries } = listening(events, FROM, TO);
  assert.deepEqual(discoveries, [
    { artist: 'New2', title: 'n2', day: '2024-01-07', entry: 'Поиск', count: 3 },
    { artist: 'New1', title: 'n1', day: '2024-01-05', entry: 'ИИ DJ', count: 2 },
  ]);
}

// A recent play before the period cancels the long gap. Future events cannot change past counts.
{
  const dates = ['2023-08-03','2023-12-31','2024-01-02','2024-01-06','2024-01-07'];
  const events = dates.map(day => ev({ day }));
  assert.deepEqual(listening(events, FROM, TO).returns, []);
  assert.equal(listening(events.slice(2),FROM,'2024-01-04').discoveries[0].count,1);
}
{
  const sparse=['2023-11-02','2024-01-01','2024-01-05','2024-01-08'].map(day=>ev({day}));
  assert.deepEqual(listening(sparse,FROM,TO).returns,[]);
}
console.log('Listening checks passed');
