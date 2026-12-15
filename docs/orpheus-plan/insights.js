function insights(events, from, to) {
  const DAY = 86400000;
  const parse = (s) => {
    const [y, m, d] = String(s).split('-').map(Number);
    return Date.UTC(y, m - 1, d);
  };
  const fromT = parse(from);
  const toT = parse(to);
  if (!events || toT < fromT) return { clips: [], trend: [], returns: [], forgotten: [], dj: { newTracks: 0, liked: 0, back: 0 } };

  const source = typeof module === 'undefined' ? listening : require('./listening.js');
  const {music,clips:views,returns}=source(events,from,to);
  const hist=music.concat(views).filter(e=>e.day<=to).map(e=>({e,t:Date.parse(e.day)})).sort((a,b)=>a.t-b.t);
  const isMusic = (e) => e.kind === 'music';

  // ---- clips ----
  const clipMap = new Map();
  for (const { e, t } of hist) {
    if (e.kind === 'clip' && e.visible === true && e.videoType === 'official' && t >= fromT && t <= toT) {
      const k = e.artist + '\u0000' + e.title;
      let g = clipMap.get(k);
      if (!g) clipMap.set(k, (g = { title: e.title, artist: e.artist, count: 0, mins: 0 }));
      g.count += 1;
      g.mins += e.mins;
    }
  }
  const clips = [...clipMap.values()].sort((a, b) => b.count - a.count || b.mins - a.mins);

  // ---- periods ----
  const span = toT - fromT + DAY;
  const annual = from.endsWith('-01-01') && to.slice(0,4) === from.slice(0,4) && span > 31 * DAY;
  const prevYear = Number(from.slice(0, 4)) - 1;
  const prevStart = annual ? parse(prevYear+'-01-01') : fromT - span;
  const prevEnd = annual ? parse(prevYear+to.slice(4)) : fromT - DAY;

  const minsIn = (s, en) => {
    let total = 0;
    const by = new Map();
    for (const { e, t } of hist) {
      if (!isMusic(e) || t < s || t > en) continue;
      const m = Number(e.mins);
      if (!(m > 0)) continue;
      total += m;
      by.set(e.genre, (by.get(e.genre) || 0) + m);
    }
    return { total, by };
  };
  const nowP = minsIn(fromT, toT);
  const prevP = minsIn(prevStart, prevEnd);
  let trend = [];
  if (prevP.total > 0 && nowP.total > 0) {
    const genres = new Set([...nowP.by.keys(), ...prevP.by.keys()]);
    for (const g of genres) {
      if (g == null || g === '' || g === 'unknown') continue;
      const now = ((nowP.by.get(g) || 0) / nowP.total) * 100 || 0;
      const prev = ((prevP.by.get(g) || 0) / prevP.total) * 100;
      trend.push({ genre: g, now, prev, d: Math.abs(now - prev) });
    }
    trend.sort((a, b) => b.d - a.d);
    trend = trend.map(({ genre, now, prev }) => ({ genre, now, prev }));
  }

  // ---- forgotten ----
  const stats = new Map();
  for (const { e, t } of hist) {
    if (!isMusic(e)) continue;
    const k = e.artist + '\u0000' + e.title;
    let s = stats.get(k);
    if (!s) stats.set(k, (s = { artist: e.artist, title: e.title, before: 0, liked: false, last: null, inPeriod: false }));
    if (t < fromT) {
      s.before += 1;
      if (s.last === null || t > s.last) s.last = t;
    } else {
      s.inPeriod = true;
    }
    if (e.liked === true && t < fromT) s.liked = true;
  }
  const forgotten = [];
  for (const s of stats.values()) {
    if (!s.liked || s.before < 3 || s.inPeriod || s.last === null) continue;
    if (toT - s.last < 60 * DAY) continue;
    const last = new Date(s.last).toISOString().slice(0, 10);
    forgotten.push({ artist: s.artist, title: s.title, last, count: s.before });
  }
  forgotten.sort((a, b) => b.count - a.count);

  // ---- dj ----
  const seen = new Set();
  const entryDays = new Map();
  for (const { e, t } of hist) {
    if (!isMusic(e)) continue;
    {
      const k = e.artist + '\u0000' + e.title;
      if (!seen.has(k)) {
        seen.add(k);
        if (e.entry === 'ИИ DJ' && t >= fromT && t <= toT) entryDays.set(k, new Set());
      }
    }
  }
  const liked = new Set();
  for (const { e, t } of hist) {
    if (!isMusic(e) || t < fromT || t > toT) continue;
    const k = e.artist + '\u0000' + e.title;
    const days = entryDays.get(k);
    if (!days) continue;
    days.add(t);
    if (e.liked === true) liked.add(k);
  }
  let back = 0;
  for (const days of entryDays.values()) if (days.size >= 2) back += 1;
  const dj = { newTracks: entryDays.size, liked: liked.size, back };

  return { clips, trend, returns, forgotten, dj };
}

if(typeof module!=='undefined')module.exports=insights;
