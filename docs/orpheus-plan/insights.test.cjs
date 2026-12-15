const insights=require('./insights.js');
const assert = require('node:assert/strict');

const base = {
  id: 1, kind: 'music', title: 'T', artist: 'A', genre: 'pop',
  day: '2024-01-10', mins: 3, entry: 'Поиск', liked: false,
  visible: true, videoType: 'official',
};
const ev = (over) => ({ ...base, ...over, id: base.id++ });

// пустые события
{
  const out = insights([], '2024-01-01', '2024-01-31');
  assert.deepEqual(out, { clips: [], trend: [], returns: [], forgotten: [], dj: { newTracks: 0, liked: 0, back: 0 } });
}

// clips: официальные и видимые, группировка, сортировка
{
  const events = [
    ev({ kind: 'clip', title: 'C1', artist: 'X', mins: 4 }),
    ev({ kind: 'clip', title: 'C1', artist: 'X', mins: 2 }),
    ev({ kind: 'clip', title: 'C2', artist: 'Y', mins: 5 }),
    ev({ kind: 'clip', title: 'C3', artist: 'Z', mins: 1, videoType: 'canvas' }),
    ev({ kind: 'clip', title: 'C4', artist: 'W', mins: 1, visible: false }),
    ev({ kind: 'clip', title: 'C5', artist: 'V', mins: 1, day: '2024-02-01' }),
    ev({ kind: 'music', title: 'C1', artist: 'X', mins: 1, videoType: 'official' }),
  ];
  const { clips } = insights(events, '2024-01-01', '2024-01-31');
  assert.deepEqual(clips, [
    { title: 'C1', artist: 'X', count: 2, mins: 6 },
    { title: 'C2', artist: 'Y', count: 1, mins: 5 },
  ]);
}

// trend: доли, жанр unknown в знаменателе
{
  const events = [
    ev({ genre: 'pop', mins: 30 }),
    ev({ genre: 'rock', mins: 10 }),
    ev({ genre: 'unknown', mins: 10 }),
  ];
  const prev = [
    ev({ genre: 'pop', mins: 10, day: '2023-12-20' }),
    ev({ genre: 'rock', mins: 30, day: '2023-12-21' }),
  ];
  const { trend } = insights([...prev, ...events], '2024-01-01', '2024-01-31');
  const pop = trend.find((t) => t.genre === 'pop');
  const rock = trend.find((t) => t.genre === 'rock');
  assert.equal(trend.some((t) => t.genre === 'unknown'), false);
  assert.equal(pop.now, 60);
  assert.equal(pop.prev, 25);
  assert.equal(rock.now, 20);
  assert.equal(rock.prev, 75);
  assert.equal(trend[0].genre, 'rock');
}

// trend: без предыдущей истории — пусто
{
  const events = [ev({ genre: 'pop', mins: 10 })];
  assert.deepEqual(insights(events, '2024-01-01', '2024-01-31').trend, []);
}

// Один запуск после паузы не считается возвратом
{
  const events = [
    ev({ title: 'R', day: '2023-11-01' }),
    ev({ title: 'R', day: '2023-11-10' }),
    ev({ title: 'R', day: '2024-01-10' }),
    ev({ title: 'Far', day: '2023-06-01' }),
    ev({ title: 'Far', day: '2024-01-20' }),
    ev({ title: 'Short', day: '2023-12-20' }),
    ev({ title: 'Short', day: '2024-01-10' }),
  ];
  const { returns } = insights(events, '2024-01-01', '2024-01-31');
  assert.deepEqual(returns, []);
}

// forgotten: лайк до from, >=3 прослушиваний, >=60 дней, нет в периоде
{
  const events = [
    ev({ title: 'F', day: '2023-09-01', liked: true }),
    ev({ title: 'F', day: '2023-09-02' }),
    ev({ title: 'F', day: '2023-09-03' }),
    ev({ title: 'F2', day: '2023-09-01' }),
    ev({ title: 'F2', day: '2023-09-02' }),
    ev({ title: 'F2', day: '2023-09-03' }),
    ev({ title: 'Recent', day: '2023-12-20', liked: true }),
    ev({ title: 'Recent', day: '2023-12-21' }),
    ev({ title: 'Recent', day: '2023-12-22' }),
    ev({ title: 'Back', day: '2023-09-01', liked: true }),
    ev({ title: 'Back', day: '2023-09-02' }),
    ev({ title: 'Back', day: '2023-09-03' }),
    ev({ title: 'Back', day: '2024-01-10' }),
    ev({ title: 'LikelyLater', day: '2023-09-01' }),
    ev({ title: 'LikelyLater', day: '2023-09-02' }),
    ev({ title: 'LikelyLater', liked: true, day: '2024-01-15' }),
  ];
  const { forgotten } = insights(events, '2024-01-01', '2024-01-31');
  assert.deepEqual(forgotten, [{ artist: 'A', title: 'F', last: '2023-09-03', count: 3 }]);
}

// dj: новые, лайки в периоде, возвраты в другой день
{
  const events = [
    ev({ title: 'N', entry: 'ИИ DJ', day: '2024-01-05', liked: true }),
    ev({ title: 'N', entry: 'ИИ DJ', day: '2024-01-06', liked:true }),
    ev({ title: 'N', entry: 'Плейлист', day: '2024-01-07' }),
    ev({ title: 'L', entry: 'ИИ DJ', day: '2024-01-08', liked: true }),
    ev({ title: 'Same', entry: 'ИИ DJ', day: '2024-01-09' }),
    ev({ title: 'Same', entry: 'Плейлист', day: '2024-01-09' }),
    ev({ title: 'Old', entry: 'ИИ DJ', day: '2023-12-01' }),
    ev({ title: 'Old', entry: 'ИИ DJ', day: '2024-01-10' }),
    ev({ title: 'OutOfPeriod', entry: 'ИИ DJ', day: '2024-02-01', liked: true }),
    ev({ title:'Prior', entry:'Поиск', day:'2023-12-01'}),
    ev({ title:'Prior',entry:'ИИ DJ',day:'2024-01-02'}),
    ev({ title: 'Future', entry: 'ИИ DJ', day: '2024-03-01' }),
  ];
  const { dj } = insights(events, '2024-01-01', '2024-01-31');
  assert.deepEqual(dj, { newTracks: 3, liked: 2, back: 1 });
}

// не мутирует вход
{
  const events = [
    ev({ title: 'Z', day: '2024-01-10' }),
    ev({ title: 'A', day: '2024-01-01' }),
  ];
  const snapshot = JSON.stringify(events);
  insights(events, '2024-01-01', '2024-01-31');
  assert.equal(JSON.stringify(events), snapshot);
}

// границы периода включительно, равные даты — порядок ввода
{
  const events = [
    ev({ title: 'End', day: '2024-01-31' }),
    ev({ title: 'Start', day: '2024-01-01', entry:'ИИ DJ' }),
    ev({ title: 'After', day: '2024-02-01' }),
    ev({ title: 'Before', day: '2023-12-31' }),
  ];

  const out = insights(events, '2024-01-01', '2024-01-31');
  assert.deepEqual(out.trend, [{genre:'pop',now:100,prev:100}]);
  assert.deepEqual({...out,trend:[]}, { clips: [], trend: [], returns: [], forgotten: [], dj: { newTracks: 1, liked: 0, back: 0 } });
}

console.log('ok');
