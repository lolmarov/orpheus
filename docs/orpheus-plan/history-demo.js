// Prototype only. Synthetic events, no access to listening accounts.
function summarize(events, from, to, kind) {
  const seen = new Set();
  const unique = [];
  for (const e of events) {
    if (seen.has(e.id)) continue;
    seen.add(e.id);
    unique.push(e);
  }

  const ofKind = unique.filter(e => e.kind === kind);

  const firstSeen = new Map();
  for (const e of ofKind) {
    const prev = firstSeen.get(e.artist);
    if (prev === undefined || e.day < prev) firstSeen.set(e.artist, e.day);
  }

  const inRange = ofKind.filter(e => e.day >= from && e.day <= to);

  const res = {
    total: 0,
    count: inRange.length,
    offline: 0,
    complete: 0,
    days: 0,
    fresh: 0,
    genres: [],
    artists: [],
    titles: [],
    albums: [],
    services: [],
    entries: [],
    hours: [],
    dates: []
  };

  const daysSet = new Set();
  const freshArtists = new Set();
  const buckets = {
    genres: new Map(),
    artists: new Map(),
    titles: new Map(),
    albums: new Map(),
    services: new Map(),
    entries: new Map(),
    hours: new Map(),
    dates: new Map()
  };

  const add = (field, rawName, e) => {
    const name = field === 'genres' && (rawName === '' || rawName == null) ? 'Без жанра' : rawName;
    const map = buckets[field];
    let b = map.get(name);
    if (!b) {
      b = { name, mins: 0, count: 0 };
      map.set(name, b);
    }
    b.mins += e.mins;
    b.count += 1;
  };

  for (const e of inRange) {
    res.total += e.mins;
    if (e.offline) res.offline += e.mins;
    if (e.complete) res.complete += 1;
    daysSet.add(e.day);
    if (firstSeen.get(e.artist) >= from) freshArtists.add(e.artist);

    add('genres', e.genre, e);
    add('artists', e.artist, e);
    add('titles', e.title, e);
    add('albums', e.album, e);
    add('services', e.service, e);
    add('entries', e.entry, e);
    add('hours', e.hour, e);
    add('dates', e.day, e);
  }

  res.days = daysSet.size;
  res.fresh = freshArtists.size;

  for (const field of Object.keys(buckets)) {
    res[field] = Array.from(buckets[field].values()).sort((a, b) => b.mins - a.mins);
  }

  return res;
}

if(typeof module!=='undefined') module.exports=summarize
