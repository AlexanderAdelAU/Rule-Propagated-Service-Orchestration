"""Check exact participants, not only completion counts."""
import collections
import pathlib
import re
import sys
out = pathlib.Path(sys.argv[1])
text = (out/"P6_Place.out.txt").read_text(errors="replace")
base = 1060000
def joins(log, family):
    result = []
    for line in log.splitlines():
        if "complete - participating forks:" in line:
            ids = [int(s) for s in re.findall(r"fork=(\d+)", line)]
            if any(i-i%100 == family for i in ids):
                result.append(tuple(sorted(ids)))
    return result
expected = [(base+1,base+3), (base+2,base+4)]
actual = joins(text,base)
arrival = [int(s) for s in re.findall(r"Incoming Sequence ID = (106000[1234])\b",text)]
assert arrival == [base+1,base+4,base+2,base+3], f"fixture not executed in intended order: {arrival}"
print("Controlled expected:", expected)
print("Controlled actual:  ", actual)
# For the natural run derive the sibling groups from the real P2/P3 fork logs.
natural = []
for n in [2,3]:
    log = (out/f"P{n}_Place.out.txt").read_text(errors="replace")
    ids = sorted(set(int(s) for s in re.findall(r"FORK: Routing child token (\d+)",log)))
    assert len(ids)==2, f"P{n} did not emit exactly two children: {ids}"
    natural.append(tuple(ids))
assert len(set(i for pair in natural for i in pair)) == 4, "natural run duplicated child numbers"
family = natural[0][0] - natural[0][0]%100
actual_natural = joins(text,family)
print("Natural expected:", natural)
print("Natural actual:  ", actual_natural)
errors = []
if collections.Counter(actual)!=collections.Counter(expected):
    errors.append("controlled overlapping barrier joined the wrong siblings or lost a group")
if collections.Counter(actual_natural)!=collections.Counter(natural):
    errors.append("natural overlapping barrier joined the wrong siblings or lost a group")
if errors:
    raise AssertionError("; ".join(errors))
print("PASS: two independent barriers at the same operation completed with their exact sibling identities")
