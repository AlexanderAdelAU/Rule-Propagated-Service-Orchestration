// Regression: the published example uses the actual recorded outcomes and no fabricated visits.
const fs = require("node:fs"), vm = require("node:vm"), assert = require("node:assert/strict");
const root = require("node:path").resolve(__dirname, "../..");
const read = p => fs.readFileSync(require("node:path").join(root,p),"utf8");
const examples = JSON.parse(read("docs/replay/examples.json"));
const ex = examples.examples.find(x => x.id === "dual_sleeping_barber");
assert.ok(ex);
const context = {assert, model:JSON.parse(read(ex.model)), run:read(ex.run)};
vm.createContext(context);
vm.runInContext(read("docs/replay/replay.js") + `
const T = buildTopology(model, {P1:"P1",P2:"P2"});
const events = parseEvents(run,T), R = buildTimeline(events,T);
const count = type => events.filter(e=>e.type===type).length;
for (const [type,n] of Object.entries({GENERATED:22,BUFFERED:9,ENTER:9,TERMINATE:9,BUFFER_FULL:26,REROUTED:13,FAILED:13})) assert.equal(count(type),n,type);
assert.equal(R.cutoff,0);
// Every reroute travels the model's BUFFER_FULL arc, long enough to see; refusals and discards are counted, not drawn.
const reroutes=R.segs.filter(s=>s.reroute);
assert.equal(reroutes.length,13,"reroutes drawn");
for (const s of reroutes) {
  assert.ok(T.arcs.has(s.from+"->"+s.to)&&T.isTOut(T.byId.get(s.from)),s.tok+" reroute off the arc");
  assert.ok(s.e-s.s>=MIN_VISIBLE_STEP,s.tok+" reroute too short to see: "+(s.e-s.s)+" ms");
}
for (const e of events.filter(e=>e.type==="FAILED"))
  assert.ok(R.segs.filter(s=>s.tok===e.token).every(s=>s.reroute),e.token+" discarded customer drawn other than on its arc");
// A customer served after a reroute is drawn only from its recorded arrival at the barber who took it.
for (const e of events.filter(e=>e.type==="REROUTED")) {
  const served=events.find(x=>x.token===e.token&&x.type==="BUFFERED");
  if (served) assert.ok(R.segs.filter(s=>s.tok===e.token).every(s=>s.s>=served.t),e.token+" drawn before its arrival");
}
assert.equal(workflowTimings(events,T).rows.length,22);
const final = discardedCountsAt(R,R.end);
assert.equal([...final.values()].reduce((a,b)=>a+b,0),13);
assert.equal(final.size,2);
assert.deepEqual([...final.values()].sort((a,b)=>a-b),[6,7]);
// Admission is refused at T_in, but the final unsuccessful routing decision is recorded at T_out.
assert.deepEqual([...final.entries()].sort(([a],[b])=>a.localeCompare(b)),[["T_out_P1",7],["T_out_P2",6]]);
assert.ok([...final.keys()].every(id=>T.isTOut(T.byId.get(id))));
assert.equal(discardedCountsAt(R,R.start).size,0,"rewind clears discards");
assert.deepEqual([...refusalCountsAt(R,R.end).entries()].sort(([a],[b])=>a.localeCompare(b)),[["T_in_P1",13],["T_in_P2",13]]);
assert.deepEqual([...refusalCountsAt(R,(R.start+R.end)/2).entries()].sort(([a],[b])=>a.localeCompare(b)),[["T_in_P1",13],["T_in_P2",13]]);
assert.equal(refusalCountsAt(R,R.start).size,0,"rewind clears refusals");
for (const id of ["T_in_P1","T_out_P1","End_1","T_in_P2","T_out_P2","End_2"]) {
  const e=T.byId.get(id);
  if(e) assert.ok(outcomeMarkerY(e)-7>e.y+e.height+14,"marker must clear caption");
}
const f=events.find(e=>e.type==="FAILED");
const before=discardedCountsAtRecordedTime(R,f.t-1);
assert.equal(before.size,0,"refusals do not count as terminal failures");
const extra=buildTimeline([...events,{...f, t:f.t+1}],T);
assert.equal(extra.discards.length,13,"duplicate failure must not count twice");
const noFailure=buildTimeline(events.filter(e=>e.type!=="FAILED"),T);
assert.equal(noFailure.discards.length,0,"refusals/reroutes alone do not discard");
`, context);
// Ensure every catalogue entry still loads, parses and builds a nonempty replay.
for(const e of examples.examples){
 const c={assert,model:JSON.parse(read(e.model)),run:read(e.run)};
 vm.createContext(c);
 vm.runInContext(read("docs/replay/replay.js") + "\nconst T=buildTopology(model,null); const E=parseEvents(run,T); assert.ok(E.length); assert.ok(buildTimeline(E,T).segs.length);",c);
}
console.log("PASS: Dual Sleeping Barber real event replay and existing catalogue");
