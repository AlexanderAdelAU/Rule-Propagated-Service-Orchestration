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
assert.equal(R.segs.filter(s=>s.infrastructure).length,13);
assert.equal(R.segs.filter(s=>s.phase===PH.REFUSED).length,26);
for (const e of events.filter(e=>e.type==="FAILED")) {
  const segs=R.segs.filter(s=>s.tok===e.token);
  assert.ok(segs.some(s=>s.phase===PH.EXPIRED),e.token+" final failure not shown");
  assert.ok(!segs.some(s=>s.phase===PH.AT_PLACE||s.phase===PH.TO_PLACE||s.phase===PH.BUFFERED),e.token+" fictitious visit or queue");
}
assert.equal(workflowTimings(events,T).rows.length,22);
`, context);
// Ensure every catalogue entry still loads, parses and builds a nonempty replay.
for(const e of examples.examples){
 const c={assert,model:JSON.parse(read(e.model)),run:read(e.run)};
 vm.createContext(c);
 vm.runInContext(read("docs/replay/replay.js") + "\nconst T=buildTopology(model,null); const E=parseEvents(run,T); assert.ok(E.length); assert.ok(buildTimeline(E,T).segs.length);",c);
}
console.log("PASS: Dual Sleeping Barber real event replay and existing catalogue");
