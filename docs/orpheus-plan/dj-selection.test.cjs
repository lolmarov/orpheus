const selectDJ = require('./dj-selection.js')
const assert = require("node:assert");
const mk = (over = {}) => Object.freeze({
  id: over.id ?? "id", title: "t", artist: over.artist ?? "a", key: over.key ?? String(over.id),
  release: over.release ?? "R", kind: over.kind ?? "original", playable: true,
  affinity: over.affinity ?? 0, pop: over.pop ?? .5, bucket: over.bucket ?? "familiar",
  disc: over.disc ?? 1, pos: over.pos ?? 1, ...over,
});
const snap = (r) => JSON.stringify(r);
const base = { strict: false, full:true, release: "R", mode: 0, seen: [], denied: [], limit: 100 };

// reasons + priority
{
  const rows = [
    mk({ id: 1, key: "u", playable: false }),
    mk({ id: 2, key: "p", playable: false }),
    mk({ id: 3, key: "d" }),
    mk({ id: 4, key: "s" }),
    mk({ id: 5, key: "ok" }),
    mk({ id: 6, key: "ok" }),
  ];
  const before = rows.map(snap);
  const r = selectDJ(rows, { ...base, strict: true, release: "R", seen: ["p", "s"], denied: [3, 2, 1] });
  assert.deepStrictEqual(r.skipped.map((x) => [x.id, x.reason]), [
    [1, "unavailable"], [2, "unavailable"], [3, "rejected"], [4, "played"],
    [6, "duplicate"],
  ]);
  assert.deepStrictEqual(r.picked.map((x) => x.id), [5]);
  assert.deepStrictEqual(rows.map(snap), before);
}
// strict: fields, sorted by disc,pos, ignores mode/taste, limit
{
  const rows = [
    mk({ id: 1, disc: 2, pos: 1, affinity: 0.1, bucket: "far" }),
    mk({ id: 2, disc: 1, pos: 9, affinity: 0.9, bucket: "near" }),
    mk({ id: 3, disc: 1, pos: 2, kind: "cover" }),
    mk({ id: 4, disc: 1, pos: 2, release: "X" }),
    mk({ id: 5, disc: 1, pos: 2, affinity: 0.3 }),
    mk({ id: 6, disc: 0, pos: 1 }),
    mk({ id: 7, disc: 1, pos: 2.5 }),
  ];
  const snapRows = rows.map(snap);
  const r = selectDJ(rows, { ...base, strict: true, mode: 3, limit: 2 });
  assert.deepStrictEqual(r.picked.map((x) => x.id), [5, 2]);
  assert.deepStrictEqual(r.skipped.map((x) => x.reason), ["unconfirmed", "unconfirmed", "unconfirmed", "unconfirmed", "reserve"]);
  assert.deepStrictEqual(rows.map(snap), snapRows);
  const empty = selectDJ(rows, { ...base, strict: true, release: "" });
  assert.strictEqual(empty.picked.length, 0);
  assert.ok(empty.skipped.every((x) => x.reason === "unconfirmed"));
}
// free mode patterns follow slot index
for (const [mode, pat] of [[0, "ffnffnffnf"], [1, "fnnfxnfnfx"], [2, "nnxnnfxnnx"]]) {
  const rows = [];
  const bucketOrder = ["f", "n", "x"];
  for (let b = 0; b < 3; b++) for (let i = 0; i < 7; i++)
    rows.push(mk({ id: bucketOrder[b] + i, key: bucketOrder[b] + i, artist: "A" + b + i, bucket: { f: "familiar", n: "near", x: "far" }[bucketOrder[b]], affinity: 0.5 }));
  const r = selectDJ(rows, { ...base, mode, limit: 10 });
  const want = [...pat].map((c) => ({ f: "familiar", n: "near", x: "far" }[c]));
  assert.deepStrictEqual(r.picked.map((x) => x.bucket), want);
  assert.ok(r.skipped.every(x=>x.reason==="reserve"));
  assert.strictEqual(r.skipped.length, 11);
}
// fallback to global max affinity when bucket empty; ties in input order
{
  const rows = [
    mk({ id: 1, key: "a", bucket: "near", affinity: 0.4, artist: "A1" }),
    mk({ id: 2, key: "b", bucket: "near", affinity: 0.4, artist: "A2" }),
    mk({ id: 3, key: "c", bucket: "far", affinity: 0.3, artist: "A3" }),
  ];
  const r = selectDJ(rows, { ...base, mode: 0, limit: 1 });
  assert.deepStrictEqual(r.picked.map((x) => x.id), [1]);
  const r3 = selectDJ(rows, { ...base, mode: 0, limit: 3 });
  assert.deepStrictEqual(r3.picked.map((x) => x.id), [1, 2, 3]);
}
// artist avoidance vs previous two picked, window at slot before bucket
{
  const rows = [
    mk({ id: 1, key: "a", artist: "X", bucket: "familiar", affinity: 0.9 }),
    mk({ id: 2, key: "b", artist: "Y", bucket: "familiar", affinity: 0.8 }),
    mk({ id: 3, key: "c", artist: "Z", bucket: "familiar", affinity: 0.1 }),
    mk({ id: 4, key: "d", artist: "X", bucket: "familiar", affinity: 0.7 }),
  ];
  const r = selectDJ(rows, { ...base, mode: 0, limit: 2 });
  assert.deepStrictEqual(r.picked.map((x) => x.id), [1, 2]);
  const rows2 = [
    mk({ id: 1, key: "a", artist: "X", bucket: "familiar", affinity: 0.9 }),
    mk({ id: 2, key: "b", artist: "Y", bucket: "familiar", affinity: 0.8 }),
    mk({ id: 3, key: "c", artist: "Z", bucket: "familiar", affinity: 0.1 }),
  ];
  const r2 = selectDJ(rows2, { ...base, mode: 0, limit: 2 });
  assert.deepStrictEqual(r2.picked.map((x) => x.id), [1, 2]);
}
// artist filter applies for two positions and never switches slot
{
  const rows = [
    mk({ id: 1, key: "a", artist: "A", bucket: "familiar", affinity: 0.9 }),
    mk({ id: 2, key: "b", artist: "B", bucket: "familiar", affinity: 0.8 }),
    mk({ id: 3, key: "c", artist: "C", bucket: "familiar", affinity: 0.7 }),
    mk({ id: 4, key: "d", artist: "D", bucket: "far", affinity: 0.6 }),
    mk({ id: 5, key: "e", artist: "E", bucket: "near", affinity: 0.5 }),
    mk({ id: 6, key: "f", artist: "A", bucket: "familiar", affinity: 0.4 }),
  ];
  const r = selectDJ(rows, { ...base, mode: 1, limit: 3 });
  assert.deepStrictEqual(r.picked.map((x) => x.id), [1, 5, 2]);
  const r2 = selectDJ(rows, { ...base, mode: 1, limit: 4 });
  assert.strictEqual(r2.picked.length, 4);
  assert.notStrictEqual(r2.picked[2].artist, "A");
  assert.notStrictEqual(r2.picked[2].artist, "E");
}
// mode 3 scoring .6 pop + .4 affinity, ignores pattern, tie by input order
{
  const rows = [
    mk({ id: 1, key: "a", pop: 0, affinity: 1 }),
    mk({ id: 2, key: "b", pop: 1, affinity: 0 }),
    mk({ id: 3, key: "c", pop: 0.4, affinity: 0 }),
    mk({ id: 4, key: "d", pop: 0, affinity: 0.4 }),
    mk({ id: 5, key: "e", pop: 0.5, affinity: 0.5 }),
  ];
  const r = selectDJ(rows, { ...base, mode: 3, limit: 3 });
  assert.deepStrictEqual(r.picked.map((x) => x.id), [2, 5, 1]);
}
// duplicate keeps first passing row; reserve; empty; limit 0; no mutation
{
  const rows = [
    mk({ id: "a", key: "k1", playable: true }),
    mk({ id: "a2", key: "k1", playable: true }),
    mk({ id: "b", key: "k2", playable: false }),
    mk({ id: "c", key: "k3" }),
  ];
  const before = rows.map(snap);
  const r = selectDJ(rows, { ...base, strict: true, limit: 1 });
  assert.deepStrictEqual(r.picked.map((x) => x.id), ["a"]);
  assert.deepStrictEqual(r.skipped.map((x) => [x.id, x.reason]), [["b", "unavailable"], ["a2", "duplicate"], ["c", "reserve"]]);
  assert.deepStrictEqual(rows.map(snap), before);
  const z = selectDJ(rows, { ...base, limit: 0 });
  assert.deepStrictEqual(z.picked, []);
  assert.strictEqual(z.skipped.length, 4);
  const e = selectDJ([], base);
  assert.deepStrictEqual(e, { picked: [], skipped: [] });
}
{
 const rows = [mk({id:1,pos:1,background:true}),mk({id:2,pos:2,pop:.35}),mk({id:3,pos:3,pop:.9}),mk({id:4,pos:4,pop:1,release:'other'})]
 const run = full => selectDJ(rows,{...base,strict:true,full}).picked.map(r=>r.id)
 assert.deepStrictEqual(run(false),[3,2])
 assert.deepStrictEqual(run(true),[1,2,3])
}
// A hit late on disc two must survive the old first-page boundary.
{
  const rows = Array.from({length:59},(_,i)=>mk({
    id:i+1,disc:i<30?1:2,pos:i<30?i+1:i-29,
    pop:i===56?.98:.31,background:i===0
  }));
  const full = selectDJ(rows,{...base,strict:true,full:true}).picked;
  assert.strictEqual(full.length,59);
  assert.strictEqual(full[30].disc,2);
  assert.strictEqual(full[30].pos,1);
  const top = selectDJ(rows,{...base,strict:true,full:false,limit:8}).picked;
  assert.strictEqual(top[0].id,57);
  assert.ok(!top.some(r=>r.id===1));
  assert.deepStrictEqual(selectDJ([mk({id:1,background:true,liked:true,pop:null})],
    {...base,strict:true,full:false}).picked.map(r=>r.id),[1]);
}
console.log("Selector checks passed")
