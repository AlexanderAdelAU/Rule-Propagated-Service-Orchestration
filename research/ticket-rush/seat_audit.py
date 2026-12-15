"""
Seat-by-seat audit of a recorded ticket-rush run.

Reads the event lines of a run analysis (ant -f Ticket_Rush_BuildAndRun.xml analyse > analysis.txt)
and follows every seat from the supply to where it ended:

  - A seat is consumed by a pairing at a Box Office (JOIN_CONSUMED); the buyer it was paired with is the
    token that entered that place just before (a place handles one token at a time).
  - The pair either sells (TERMINATE, arc true) or is abandoned (arc false): then the fork child routed back
    to the same Box Office is the same seat, returned to the supply, and the chain continues.

Checks: every seat ends exactly once (sold, or still in its supply), no seat is sold twice, no token belongs
to two seats, every sale is one seat, and every buyer has exactly one outcome.

Usage: python3 seat_audit.py analysis.txt [--seats SEATS] [--buyers BUYERS] [--sold-out P4_Place]
"""
import argparse
import re
import sys
from collections import defaultdict

FIELD = re.compile(r'(\w+)=(\S+)')


def events(path):
    seen, out = set(), []
    for line in open(path, encoding='utf-8', errors='replace'):
        if 'EventType=' not in line or 'Time=' not in line:
            continue
        f = dict(FIELD.findall(line))
        key = (f.get('Time'), f.get('Token'), f.get('Place'), f.get('EventType'), f.get('ToPlace'), f.get('Arc'))
        if key in seen:
            continue
        seen.add(key)
        out.append({'t': int(f['Time']), 'token': int(f['Token']), 'place': f.get('Place'), 'to': f.get('ToPlace'),
                    'tr': f.get('TransitionId'), 'type': f['EventType'], 'arc': f.get('Arc')})
    out.sort(key=lambda e: (e['t'], e['token']))
    return out


def audit(path, seats_gen, buyers_gen, sold_out_place):
    ev = events(path)
    by_token = defaultdict(list)
    for e in ev:
        by_token[e['token']].append(e)

    seats = sorted({e['token'] for e in ev if e['type'] == 'GENERATED' and e['tr'] == seats_gen})
    buyers = sorted({e['token'] for e in ev if e['type'] == 'GENERATED' and e['tr'] == buyers_gen})
    problems = []

    # Who took each consumed seat: the token that entered that place most recently before it was consumed.
    consumed_by = {}
    for e in ev:
        if e['type'] != 'JOIN_CONSUMED':
            continue
        leads = [x for x in ev if x['type'] == 'ENTER' and x['place'] == e['place'] and x['t'] <= e['t']]
        if not leads:
            problems.append(f'seat token {e["token"]} consumed at {e["place"]} with no buyer entering before it')
            continue
        consumed_by[e['token']] = (leads[-1]['token'], e['place'])

    def outcome_at(lead, place):
        """sold | returned:<child> | other, for a pair led by `lead` at a Box Office."""
        terms = [x for x in by_token[lead] if x['type'] == 'TERMINATE' and x['place'] == place]
        if any(x['arc'] == 'true' for x in terms):
            return 'sold', None
        children = [c for c in by_token if lead < c < lead + 100]
        back = [c for c in children if any(x['type'] == 'EXIT' and x['to'] == place for x in by_token[c])]
        if len(back) == 1:
            return 'returned', back[0]
        if len(back) > 1:
            problems.append(f'pair {lead} at {place} handed back {len(back)} seats')
        return 'other', None

    owner = {}          # token -> seat it carries
    sold_by = {}        # seat -> buyer who bought it
    final = {}
    report = []
    for seat in seats:
        token, chain = seat, [str(seat)]
        while True:
            if token in owner:
                problems.append(f'token {token} would carry seat {seat} and seat {owner[token]}')
                final[seat] = 'conflict'
                break
            owner[token] = seat
            if token not in consumed_by:
                waiting = [x for x in by_token[token] if x['type'] == 'BUFFERED']
                final[seat] = f'in supply at {waiting[-1]["place"]}' if waiting else 'lost'
                break
            lead, place = consumed_by[token]
            kind, child = outcome_at(lead, place)
            chain.append(f'paired with buyer {lead} at {place}')
            if kind == 'sold':
                final[seat] = f'sold to buyer {lead}'
                if seat in sold_by:
                    problems.append(f'seat {seat} sold twice')
                sold_by[seat] = lead
                break
            if kind == 'returned':
                chain.append(f'abandoned, returned as {child}')
                token = child
                continue
            final[seat] = 'lost'
            break
        report.append((seat, final[seat], ' -> '.join(chain)))

    leads_sold = defaultdict(int)
    for seat, buyer in sold_by.items():
        leads_sold[buyer] += 1
    for buyer, n in leads_sold.items():
        if n > 1:
            problems.append(f'buyer {buyer} bought {n} seats')

    # Buyer outcomes.
    buyer_outcome = {}
    for b in buyers:
        outs = []
        for x in by_token[b]:
            if x['type'] == 'TERMINATE':
                if x['place'] == sold_out_place:
                    outs.append('told sold out')
                elif x['arc'] == 'true':
                    outs.append('bought a seat')
                elif x['arc'] == 'false':
                    outs.append('abandoned (lapsed)')
            if x['type'] == 'FAILED':
                outs.append('failed')
        outs = sorted(set(outs))
        buyer_outcome[b] = outs
        if len(outs) != 1:
            problems.append(f'buyer {b} has {len(outs) or "no"} outcome(s): {outs}')

    sales_recorded = sum(1 for e in ev if e['type'] == 'TERMINATE' and e['arc'] == 'true' and e['token'] in buyers
                         and e['place'] != sold_out_place)
    if sales_recorded != len(sold_by):
        problems.append(f'{sales_recorded} sales recorded but {len(sold_by)} seats traced to a sale')

    print(f'Seats: {len(seats)}   Buyers: {len(buyers)}')
    print('\nSeat by seat:')
    for seat, end, chain in report:
        print(f'  seat {seat}: {end}')
        print(f'      {chain}')
    print('\nBuyers:')
    counts = defaultdict(int)
    for b, outs in buyer_outcome.items():
        counts[outs[0] if len(outs) == 1 else 'UNRESOLVED'] += 1
        print(f'  buyer {b}: {", ".join(outs) or "no outcome"}')
    print('\nTotals: ' + ', '.join(f'{k} {v}' for k, v in sorted(counts.items())))
    in_supply = sum(1 for v in final.values() if v.startswith('in supply'))
    print(f'Seats: sold {len(sold_by)}, in supply {in_supply}, lost {sum(1 for v in final.values() if v == "lost")}'
          f'  (supply + sold = {in_supply + len(sold_by)} of {len(seats)})')
    if problems:
        print('\nAUDIT FAILED:')
        for p in problems:
            print('  -', p)
        return 1
    print('\nAUDIT PASSED: every seat ends exactly once, none sold twice, every buyer has exactly one outcome.')
    return 0


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('analysis')
    ap.add_argument('--seats', default='SEATS')
    ap.add_argument('--buyers', default='BUYERS')
    ap.add_argument('--sold-out', default='P4_Place')
    a = ap.parse_args()
    sys.exit(audit(a.analysis, a.seats, a.buyers, a.sold_out))
