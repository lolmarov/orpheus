// listening.js — prototype. Pure function; does not mutate input events.
function listening(events, from, to) {
  const DAY = 86400000;
  const parse = (s) => {
    const [y, m, d] = String(s).split('-').map(Number);
    return Date.UTC(y, m - 1, d);
  };
  const fromT = parse(from);
  const toT = parse(to);
  const empty = { music: [], clips: [], returns: [], discoveries: [] };
  if (!Array.isArray(events) || toT < fromT) return empty;

  // dedupe by event id, keep first occurrence
  const seen = new Set();
  const uniq = [];
  for (const e of events) {
    if (!e) continue;
    if (e.id != null) {
      if (seen.has(e.id)) continue;
      seen.add(e.id);
    }
    uniq.push(e);
  }

  const isOfficial = (e) => e.kind === 'clip' && e.visible === true && e.videoType === 'official';


  // ---- music: every source music event + visible official clips as music, whole history ----
  const music = [];
  for (const e of uniq) {
    if (e.kind === 'music') music.push({ ...e });
    else if (isOfficial(e)) music.push({ ...e, kind: 'music' });
  }
  music.sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0));

  // ---- clips: visible official clips within period ----
  const clips = uniq
    .filter((e) => isOfficial(e) && e.day >= from && e.day <= to)
    .map((e) => ({ ...e }))
    .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0));

  // ---- returns ----
  const key = (e) => e.artist + '\u0000' + e.title;
  const perTrack = new Map();
  const lastBefore = new Map();
  for (const e of music) {
    const k = key(e);
    if (e.day < from) {
      lastBefore.set(k, e.day);
      continue;
    }
    if (e.day > to) continue;
    let arr = perTrack.get(k);
    if (!arr) perTrack.set(k, (arr = []));
    arr.push(e);
  }

  const returns = [];
  for (const [k, arr] of perTrack) {
    // arr is sorted by day; days compared as ISO strings are chronological
    const lb = lastBefore.get(k);
    // Judge frequency within a week, even when the displayed period is a year.
    const [artist, title] = k.split('\u0000');
    let best;
    for (let i=0; i<arr.length; i++) {
      const prior = i ? arr[i-1].day : lb;
      if (!prior) continue;
      const start = parse(arr[i].day);
      const gap = (start - parse(prior)) / DAY;
      if (gap < 30) continue;
      const dates = new Set();
      let j=i;
      while (j<arr.length && parse(arr[j].day) < start + 7*DAY) dates.add(arr[j++].day);
      if (j-i < 3 || dates.size < 2) continue;
      if (!best || j-i >= best.count) best={artist,title,count:j-i,gap,days:dates.size};
    }
    if (best) returns.push(best);
  }
  returns.sort((a, b) => b.count - a.count || b.days - a.days || b.gap - a.gap);

  // ---- discoveries ----
  const first = new Map();
  for (const { artist, day, title, entry } of music) {
    if (day > to) break;
    if (!first.has(artist)) first.set(artist, { artist, title, day, entry, count: 0 });
    first.get(artist).count++;
  }
  const discoveries = [...first.values()].filter(e => e.day >= from)
    .sort((a,b) => b.count-a.count || a.artist.localeCompare(b.artist));
  return { music, clips, returns, discoveries };
}

if (typeof module !== 'undefined') module.exports = listening;
