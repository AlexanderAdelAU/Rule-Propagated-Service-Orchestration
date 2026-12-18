"""Independent end-to-end token conservation and refusal/reroute check."""
import csv
import pathlib
import re
import sys
from collections import defaultdict, Counter

out = pathlib.Path(sys.argv[1])
mode = sys.argv[2]
first = "P2_Place" if mode == "reverse" else "P1_Place"
other = "P1_Place" if mode == "reverse" else "P2_Place"
hosts = ("P1_Place", "P2_Place")
launcher = (out/"launcher.log").read_text(errors="replace")
sent, pending = {}, None
for line in launcher.splitlines():
    m = re.search(r"Building XML payload with sequenceID=(\d+)", line)
    if m: pending = int(m.group(1))
    m = re.search(r"Added eventGeneratorTimestamp=(\d+)", line)
    if m and pending is not None:
        assert pending not in sent, f"duplicate generated ID {pending}"
        sent[pending] = int(m.group(1))
        pending = None
assert len(sent) == 22 and all(i % 100 == 0 for i in sent), f"expected 22 independent roots: {sent}"
choices = {int(i): p for i,p in re.findall(r"RANDOM ARRIVAL (\d+) -> (P[12]_Place)",launcher)}
if mode=="random":
    assert set(choices)==set(sent) and set(choices.values())==set(hosts), f"random choices must cover both hosts: {choices}"
    print("Initial customer choices:", dict(Counter(choices.values())))
rows = defaultdict(list)
with (out/"events.tsv").open() as f:
    for r in csv.DictReader(f, delimiter="\t"):
        rows[int(r["token"])].append(r)

errors = []
def require(ok, why):
    if not ok: errors.append(why)

completed, failed, doubled = set(), set(), set()
routes, refusals, executions = Counter(), Counter(), Counter()
for token in sorted(sent):
    if mode=="random":
        first = choices[token]
        other = hosts[1] if first==hosts[0] else hosts[0]
    events = rows[token]
    typ = lambda k: [r for r in events if r["event"] == k]
    births, enters, drops = typ("GENERATED"), typ("ENTER"), typ("FAILED")
    full, reroutes = typ("BUFFER_FULL"), typ("REROUTED")
    ends = [r for r in events if r["event"] == "TERMINATE" or r["to"] == "TERMINATE"]
    require(len(births)==1 and births[0]["to"]==first, f"{token}: missing/duplicate/wrong generation")
    require(len(enters)<=1 and len(ends)+len(drops)==1, f"{token}: duplicate/missing/contradictory lifecycle")
    require(len(full)<=2 and len(reroutes)<=1, f"{token}: overflow loop or duplicate reroute")
    require(not any(r["event"] in ("FORK","FORK_CONSUMED","JOIN_CONSUMED") for r in events), f"{token}: fork/join created")
    for r in full: refusals[r["to"]] += 1
    for r in reroutes:
        routes[(r["from"],r["to"])] += 1
        require(r["from"]==first and r["to"]==other, f"{token}: unexpected route {r}")
        require(any(f["to"]==r["from"] for f in full), f"{token}: reroute without refusal")
    for r in enters:
        executions[r["to"]] += 1
        require(int(r["timestamp"])<=sent[token]+60000, f"{token}: entered after lifetime")
        require(not any(f["to"]==r["to"] for f in full), f"{token}: refused Place actually executed")
        require(r["to"]==(other if reroutes else first), f"{token}: entered wrong Place")
    if ends:
        completed.add(token)
        require(len(enters)==1 and int(ends[0]["timestamp"])>=int(enters[0]["timestamp"]), f"{token}: completion without execution")
    if drops:
        failed.add(token)
        require(not enters and "queue was full" in drops[0]["detail"], f"{token}: unexpected failure {drops[0]}")
        if reroutes:
            doubled.add(token)
            require(len(full)==2 and {r["to"] for r in full}==set(hosts), f"{token}: both refusals not captured")
            require("EXHAUSTED" in drops[0]["detail"], f"{token}: no explicit exhausted-memory failure")
        else:
            require(mode=="no-rule" and "NO_EXPLICIT_GUARD" in drops[0]["detail"], f"{token}: dropped without trying alternate")
    require(not (ends and drops), f"{token}: terminal contradiction")

require(not (set(rows)-set(sent)), "unexpected token IDs")
require(len(completed|failed)==len(sent), "token conservation failed")
require(sorted(sent)[0] in completed and sorted(sent)[-1] in completed, "idle/recovery arrivals not completed")
require(bool(failed), "overload did not cause terminal failure")
for host in hosts:
    log = (out/(host+".out.txt")).read_text(errors="replace")
    active = False
    starts = ends = 0
    for phase, at in re.findall(r"HAIRCUT (START|END) (\d+)",log):
        if phase=="START":
            require(not active, host+": concurrent business calls")
            active=True; starts+=1
        else:
            require(active, host+": unmatched completion")
            active=False; ends+=1
    require(not active and starts==ends==executions[host], f"{host}: call counts {starts}/{ends}, ENTER {executions[host]}")
    queue = [int(v) for v in re.findall(r"costKeyTokenMap size after: (\d+)",log)]
    maximum = max(queue,default=0)
    print(host,"max queue",maximum,"calls",starts,"refusals",refusals[host])
    # The host log includes administrative/collection tokens (floor 1).
    # Business events above establish that the unused barber did no work.
    if mode=="no-rule" and host==other:
        require(maximum<=1 and refusals[host]==0,f"{host}: unexpected queue occupancy {maximum}")
    else:
        require(maximum==3,f"{host}: wrong saturation {maximum}")
if mode=="no-rule":
    require(not routes and executions[other]==0, "missing rule nevertheless used alternate")
else:
    if mode=="random":
        require(sum(routes.values())>0 and all(executions[h]>0 for h in hosts), "no random overflow or missing barber executions")
    else:
        require(routes[(first,other)]>0 and executions[other]>0, "no alternate service completed a haircut")
    require(bool(doubled), "never observed both barbers full / memory exhaustion")
    if mode=="binding":
        log = (out/"P1_Place.out.txt").read_text(errors="replace")
        require(bool(re.search(r"ROUTING: Token \d+ -> 'token'[^\n]*to P2_Place",log)),
                "original token input binding not observed on overflow publication")
        require("EDITOR OVERFLOW BINDING:" in (out/"editor.log").read_text(errors="replace"),
                "editor binding validation evidence missing")
print("Mode:",mode,"Sent:",len(sent),"Completed:",len(completed),"Failed:",len(failed))
print("Refusals:",dict(refusals),"Reroutes:",dict(routes),"Both full:",len(doubled),"Executions:",dict(executions))
report=(out/"analysis.log").read_text(errors="replace")
require("Structural result:         [OK]" in report,"Monitor structural analysis not OK")
require("Temporal result: [OK]" in report,"Monitor temporal analysis not OK")
require("BUFFER_FULL:" in report,"Monitor did not report BUFFER_FULL")
if mode!="no-rule": require("REROUTED:" in report,"Monitor did not report REROUTED")
for err in errors: print("VIOLATION:",err)
assert not errors, "Dual barber acceptance failed"
print("PASS: model-defined routing, bounded queues, token conservation, no loop, accurate execution/Monitor counts")
