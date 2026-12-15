const assert=require('node:assert/strict');
const summarize=require('./history-demo.js');

const ev = (o) => ({
  id: 'x', day: '2024-05-01', hour: 12, mins: 3,
  kind: 'music', title: 'T', artist: 'A', album: 'Al', genre: 'Rock',
  service: 'Spotify', entry: 'E', offline: false, complete: true,
  ...o
});

// Пустой ввод — нули и пустые массивы
{
  const r = summarize([], '2024-05-01', '2024-05-31', 'music');
  assert.deepStrictEqual(r, {
    total: 0, count: 0, offline: 0, complete: 0, days: 0, fresh: 0,
    genres: [], artists: [], titles: [], albums: [], services: [],
    entries: [], hours: [], dates: []
  });
}

// Границы дат включительно, другой kind исключается
{
  const events = [
    ev({ id: 'a', day: '2024-05-01', mins: 1 }),
    ev({ id: 'b', day: '2024-05-31', mins: 2 }),
    ev({ id: 'c', day: '2024-04-30', mins: 100 }),
    ev({ id: 'd', day: '2024-06-01', mins: 100 }),
    ev({ id: 'e', day: '2024-05-15', mins: 100, kind: 'clip' })
  ];
  const r = summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.equal(r.count, 2);
  assert.equal(r.total, 3);
  assert.equal(r.days, 2);
  assert.deepStrictEqual(r.dates.map(d => d.name).sort(), ['2024-05-01', '2024-05-31']);
}

// Повтор id — первая запись побеждает
{
  const events = [
    ev({ id: 'dup', mins: 5, artist: 'First' }),
    ev({ id: 'dup', mins: 50, artist: 'Second' })
  ];
  const r = summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.equal(r.total, 5);
  assert.equal(r.count, 1);
  assert.deepStrictEqual(r.artists.map(a => a.name), ['First']);
}

// fresh: первое появление артиста за всю историю выбранного формата
{
  const events = [
    ev({ id: '1', day: '2024-01-10', artist: 'Old' }),
    ev({ id: '2', day: '2024-05-03', artist: 'Old' }),
    ev({ id: '3', day: '2024-05-04', artist: 'New' }),
    ev({ id: '4', day: '2024-05-05', artist: 'New' }),
    ev({ id: '5', day: '2024-05-06', artist: 'Other', kind: 'clip' })
  ];
  const r = summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.equal(r.fresh, 1);
  assert.equal(r.count, 3);
}

// offline — сумма минут, complete — число событий
{
  const events = [
    ev({ id: '1', mins: 4, offline: true, complete: true }),
    ev({ id: '2', mins: 6, offline: true, complete: false }),
    ev({ id: '3', mins: 10, offline: false, complete: true })
  ];
  const r = summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.equal(r.offline, 10);
  assert.equal(r.complete, 2);
  assert.equal(r.total, 20);
}

// Сортировка по убыванию mins, стабильность при равенстве, агрегация по полям
{
  const events = [
    ev({ id: '1', mins: 5, artist: 'C', title: 'T1', album: 'X', service: 'Spotify', entry: 'E1', hour: 1 }),
    ev({ id: '2', mins: 5, artist: 'A', title: 'T2', album: 'Y', service: 'YT Music', entry: 'E2', hour: 1 }),
    ev({ id: '3', mins: 9, artist: 'B', title: 'T1', album: 'X', service: 'Spotify', entry: 'E1', hour: 1 }),
    ev({ id: '4', mins: 1, artist: 'B', title: 'T2', album: 'Y', service: 'YT Music', entry: 'E2', hour: 23 })
  ];
  const r = summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.deepStrictEqual(r.artists, [
    { name: 'B', mins: 10, count: 2 },
    { name: 'C', mins: 5, count: 1 },
    { name: 'A', mins: 5, count: 1 }
  ]);
  assert.deepStrictEqual(r.titles, [
    { name: 'T1', mins: 14, count: 2 },
    { name: 'T2', mins: 6, count: 2 }
  ]);
  assert.deepStrictEqual(r.albums, [
    { name: 'X', mins: 14, count: 2 },
    { name: 'Y', mins: 6, count: 2 }
  ]);
  assert.deepStrictEqual(r.services, [
    { name: 'Spotify', mins: 14, count: 2 },
    { name: 'YT Music', mins: 6, count: 2 }
  ]);
  assert.deepStrictEqual(r.entries, [
    { name: 'E1', mins: 14, count: 2 },
    { name: 'E2', mins: 6, count: 2 }
  ]);
  assert.deepStrictEqual(r.hours, [
    { name: 1, mins: 19, count: 3 },
    { name: 23, mins: 1, count: 1 }
  ]);
  assert.deepStrictEqual(r.dates, [
    { name: '2024-05-01', mins: 20, count: 4 }
  ]);
}

// Пустой жанр группируется как «Без жанра»
{
  const events = [
    ev({ id: '1', mins: 3, genre: '', artist: 'A' }),
    ev({ id: '2', mins: 4, genre: 'Jazz', artist: 'B' }),
    ev({ id: '3', mins: 5, genre: '', artist: 'C' })
  ];
  const r = summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.deepStrictEqual(r.genres, [
    { name: 'Без жанра', mins: 8, count: 2 },
    { name: 'Jazz', mins: 4, count: 1 }
  ]);
}

// Вход не мутируется
{
  const events = [ev({ id: '1', mins: 5 }), ev({ id: '2', mins: 7 })];
  const snapshot = JSON.stringify(events);
  summarize(events, '2024-05-01', '2024-05-31', 'music');
  assert.equal(JSON.stringify(events), snapshot);
}

console.log('OK');
