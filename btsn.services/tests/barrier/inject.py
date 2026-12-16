"""Deterministic transport-level probe against the *live* P6 join.
The fixture represents the two nested forks of one root. Injecting their four
valid, disjoint token allocations avoids relying on OS thread scheduling.
This tests a proposed sibling barrier contract, not a claim that every Petri
net join must join siblings (resource joins, e.g. Dining Philosophers, must not).
"""
import gzip
import pathlib
import re
import socket
import sys
import time
import xml.etree.ElementTree as ET

OUT = pathlib.Path(sys.argv[1])
BASE = 1060000
HOST = OUT / "P6_Place.out.txt"
LAUNCHER = OUT / "launcher.log"
TEMPLATE = pathlib.Path("btsn.rpso.host/PayLoad/payload.xml")

def wait_for(predicate, description, seconds=180):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        result = predicate()
        if result:
            return result
        time.sleep(.1)
    raise AssertionError("Timed out: " + description)

def contents(path):
    return path.read_text(errors="replace") if path.exists() else ""

def mask(suffixes):
    return format(sum(1 << (n - 1) for n in suffixes), "x")

# Root children own odd/even suffixes; each nested fork allocates a new child
# and alternates its remaining suffixes, as in TransitionHandler.forkNumbers.
pools = {1: mask(range(5, 100, 4)), 3: mask(range(7, 100, 4)),
         2: mask(range(6, 100, 4)), 4: mask(range(8, 100, 4))}
assert sum(int(v, 16).bit_count() for v in pools.values()) == 95

def make_packet(suffix, attr, stamp):
    root = ET.parse(TEMPLATE).getroot()
    now = int(time.time() * 1000)
    fields = {"header/sequenceId": BASE+suffix, "header/ruleBaseVersion": "v001",
              "header/ruleBaseCommitment": 0, "service/serviceName": "P6_Place",
              "service/operation": "processToken", "joinAttribute/attributeName": attr,
              "joinAttribute/attributeValue": "true", "joinAttribute/notBefore": now-1000,
              "joinAttribute/notAfter": now+30000, "monitorData/callingService": "P4_Place" if attr == "left" else "P5_Place",
              "monitorData/processStartTime": stamp, "monitorData/eventArrivalTime": now,
              "monitorData/taskArrivalTime": now}
    for path, value in fields.items():
        root.find(path).text = str(value)
    header = root.find("header")
    ET.SubElement(header, "allocationPool").text = pools[suffix]
    ET.SubElement(header, "origin").text = "barrier-fixture-" + str(BASE+suffix)
    return gzip.compress(ET.tostring(root, encoding="utf-8", xml_declaration=True))

# The launcher prints this only after the version's deployment/commitment barrier.
wait_for(lambda: "Firing 1 tokens from" in contents(LAUNCHER), "v001 committed and firing")
port_match = wait_for(lambda: re.search(r"My Identity: P6_Place:processToken\s+Channel: [^\n]+, Port: (\d+)", contents(HOST)), "P6 token socket")
port = int(port_match.group(1))
stamp = int(time.time() * 1000)

# A-left, B-right, B-left, A-right. A/B are the two nested fork instances.
# Wait for the real ServiceThread to dequeue each token before the next send.
with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sender:
    for suffix, attr in [(1, "left"), (4, "right"), (2, "left"), (3, "right")]:
        packet = make_packet(suffix, attr, stamp)
        sender.sendto(packet, ("127.0.0.1", port))
        wait_for(lambda: re.search(r"Incoming Sequence ID = " + str(BASE+suffix) + r"\b", contents(HOST)),
                 f"P6 dequeued {BASE+suffix}", 12)
        print(f"Delivered and dequeued: {BASE+suffix} {attr}", flush=True)
        time.sleep(.5)
print("Controlled inputs delivered", flush=True)
