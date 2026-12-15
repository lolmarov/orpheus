// Offline simulator only. Synthetic scores on already verified catalogue metadata.
function selectDJ(rows, opts) {
  const o = {
    strict: false,
    release: "",
    mode: 0,
    seen: [],
    denied: [],
    limit: rows.length,
    ...(opts || {}),
  };
  const den = new Set(o.denied || []);
  const sn = new Set(o.seen || []);
  const isPos = (v) => Number.isInteger(v) && v > 0;
  const picked = [];
  const skipped = [];

  const pool = [];
  for (const r of rows) {
    if (r.playable !== true) { skipped.push({ id: r.id, reason: "unavailable" }); continue; }
    if (sn.has(r.key)) { skipped.push({ id: r.id, reason: "played" }); continue; }
    if (den.has(r.id)) { skipped.push({ id: r.id, reason: "rejected" }); continue; }
    if (o.strict) {
      if (r.release !== o.release || !r.release || !o.release ||
          r.kind !== "original" || !isPos(r.disc) || !isPos(r.pos)) {
        skipped.push({ id: r.id, reason: "unconfirmed" }); continue;
      }
    }
    pool.push(r);
  }

  const seenKeys = new Set();
  const passed = [];
  for (const r of pool) {
    if (seenKeys.has(r.key)) { skipped.push({ id: r.id, reason: "duplicate" }); continue; }
    seenKeys.add(r.key);
    passed.push(r);
  }

  const lim = (Number.isInteger(o.limit) && o.limit >= 0) ? o.limit : 0;
  let avail = passed.slice();
  const pats = ["ffnffnffnf", "fnnfxnfnfx", "nnxnnfxnnx"];
  const code = { f: "familiar", n: "near", x: "far" };

  if (o.strict) {
    // Eligibility is independent of order. An unknown signal carries no negative weight.
    const score = r => (r.pop ?? .5) * .55 + (r.focus ?? .5) * .30 + r.affinity * .15;
    const eligible = o.full ? passed : passed.filter(r => !(r.background && !r.liked && (r.pop ?? .5) < .7));
    eligible.sort((a,b) => o.full ? a.disc - b.disc || a.pos - b.pos : score(b) - score(a));
    picked.push(...eligible.slice(0,lim));
  } else {
    const pat = o.mode >= 0 && o.mode <= 2 ? pats[o.mode] : null;
    const last2 = () => [picked[picked.length - 1], picked[picked.length - 2]];
    while (avail.length && picked.length < lim) {
      const recent = new Set(last2().filter(Boolean).map(r=>r.artist));
      const fresh = avail.filter(r=>!recent.has(r.artist));
      const cands = fresh.length ? fresh : avail;
      let best = null;
      if (o.mode === 3) {
        const score = (r) => 0.6 * (r.pop ?? .5) + 0.4 * r.affinity;
        for (const r of cands) if (best === null || score(r) > score(best)) best = r;
      } else {
        const b = code[pat[picked.length % 10]];
        const inB = cands.filter((r) => r.bucket === b);
        const src = inB.length ? inB : cands;
        for (const r of src) if (best === null || r.affinity > best.affinity) best = r;
      }
      picked.push(best);
      avail = avail.filter((r) => r !== best);
    }
  }

  const pset = new Set(picked);
  for (const r of passed) {
    if (!pset.has(r)) skipped.push({ id: r.id, reason: o.strict && !o.full && r.background && !r.liked && (r.pop ?? .5) < .7 ? "background" : "reserve" });
  }

  return { picked, skipped };
}
if (typeof module !== 'undefined') module.exports = selectDJ;
