"""Independent conservation check, using sent identities and collected host events."""
import csv
import pathlib
import re
import sys
from collections import defaultdict, Counter

out = pathlib.Path(sys.argv[1])
lifetime = int(sys.argv[2])
launcher = (out/"launcher.log").read_text(errors="replace")
host = (out/"P1_Place.out.txt").read_text(errors="replace")
# Generator logs the actual header's start time, which is the base for notAfter.
sent = {}
pending = None
for line in launcher.splitlines():
    m = re.search(r"Building XML payload with sequenceID=(\d+)", line)
    if m:
        pending = int(m.group(1))
    m = re.search(r"Added eventGeneratorTimestamp=(\d+)", line)
    if m and pending is not None:
        assert pending not in sent, f"duplicate generated identity {pending}"
        sent[pending] = int(m.group(1))
        pending = None
assert len(sent)==27 and all(i%100==0 for i in sent), f"expected 27 independent roots, found {sent}"
assert len(set(sent))==27
rows = defaultdict(list)
with (out/"events.tsv").open() as f:
    for row in csv.DictReader(f, delimiter="\t"):
        rows[int(row["token"])].append(row)
starts, ends, completed, rejected, expired, unknown, errors = {}, {}, set(), set(), set(), set(), []
for token in sorted(sent):
    events = rows[token]
    enter = [int(r["timestamp"]) for r in events if r["event"]=="ENTER" and r["to"]=="P1_Place"]
    terminal = [int(r["timestamp"]) for r in events if r["to"]=="TERMINATE" or r["event"]=="TERMINATE"]
    fail = [r for r in events if r["event"]=="FAILED"]
    if len(enter)>1 or len(terminal)>1 or len(fail)>1 or (terminal and fail):
        errors.append(f"{token}: duplicate or contradictory lifecycle events")
    if enter:
        starts[token]=enter[0]
        if enter[0] > sent[token]+lifetime:
            errors.append(f"{token}: entered Place {enter[0]-sent[token]-lifetime} ms AFTER lifetime")
    if terminal:
        completed.add(token)
        ends[token]=terminal[0]
        if not enter or terminal[0]<enter[0]:
            errors.append(f"{token}: termination without a preceding ENTER")
    elif fail:
        reason = fail[0]["detail"]
        if "queue was full" in reason:
            rejected.add(token)
        elif "expired" in reason:
            expired.add(token)
        else:
            unknown.add(token)
            errors.append(f"{token}: unexpected failure {reason}")
        if enter:
            errors.append(f"{token}: rejected/expired token entered Place")
    else:
        unknown.add(token)
        errors.append(f"{token}: missing terminal outcome")
unexpected = set(rows)-set(sent)
if unexpected:
    errors.append(f"unexpected token IDs in Monitor: {sorted(unexpected)}")
# Verify that the ordinary business operation itself never overlaps.
active = False
call_starts = call_ends = 0
for phase, time in re.findall(r"HAIRCUT (START|END) (\d+)", host):
    if phase=="START":
        if active: errors.append("overlapping service invocations")
        active=True
        call_starts+=1
    else:
        if not active: errors.append("service ended without starting")
        active=False
        call_ends+=1
if active or call_starts!=call_ends or call_starts!=len(completed):
    errors.append(f"service calls {call_starts}/{call_ends}, completions {len(completed)}")
queue = [int(s) for s in re.findall(r"costKeyTokenMap size after: (\d+)", host)]
if not queue or max(queue)!=3:
    errors.append(f"queue did not saturate at exactly three: {max(queue, default=-1)}")
if not rejected:
    errors.append("no queue rejection observed; saturation not tested")
# With ample lifetime, the isolated arrivals (0, 12000, 25000ms) must all execute.
ids=sorted(sent)
if lifetime==60000:
    for index in (0,13,26):
        if ids[index] not in completed:
            errors.append(f"idle/recovery arrival {ids[index]} was not served")
    if expired:
        errors.append("unexpected expiration in long-lifetime run")
if lifetime==3000 and not expired:
    errors.append("no expired waiting token accounted for in short-lifetime run")
print("Sent:", len(sent))
print("Completed:", len(completed), sorted(completed))
print("Rejected:", len(rejected), sorted(rejected))
print("Expired:", len(expired), sorted(expired))
print("Unknown:", len(unknown), sorted(unknown))
print("Maximum queue:", max(queue, default=-1))
print("Business calls started/ended:", call_starts, call_ends)
print("Monitor GENERATED recorded:", sum(any(r["event"]=="GENERATED" for r in rows[i]) for i in sent))
for err in errors:
    print("VIOLATION:", err)
assert len(completed|rejected|expired|unknown)==len(sent)
assert not errors, "Sleeping Barber probe failed; see violations above"
print("PASS: capacity, single service, per-token conservation, expiry and recovery")
