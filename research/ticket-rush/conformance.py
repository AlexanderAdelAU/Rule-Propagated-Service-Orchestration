"""
Replays a recorded ticket-rush run as a firing sequence of the Petri net checked in ticket_rush_check.py.

Each recorded event is mapped to one net transition, in time order:
  release(s, k)  Seat Release's EXIT sending seat s to Box Office k       Unreleased -> Supply k
                 (a seat placed by an initial marking starts in its supply instead)
  admit(b, k)    Admission's EXIT sending buyer b to Box Office k
  claim(b, s, k) a seat consumed at Box Office k (JOIN_CONSUMED), paired with the buyer that entered just before
  pay(b, s)      the pair's TERMINATE with arc true                       Held -> Sold
  lapse(b, s)    the pair's TERMINATE with arc false (abandoned)          Held -> Supply + Lapsed
  no_seat(b)     the buyer's EXIT with arc TIMEOUT_ROUTE                  Queue -> SoldOut

For every step it checks the transition is enabled in the current marking, and after every step that
  seats:  Unreleased + Supply + Held + Sold = N   (each seat in exactly one position)
  buyers: Waiting + Queue + Held + Sold + SoldOut + Lapsed = B
A run that passes is a valid firing sequence of the net, so its final marking is reachable in the net.

Usage: python3 conformance.py analysis.txt [more analyses...]
"""
import sys
from collections import defaultdict
from seat_audit import events

OFFICES = {'P2_Place': 'A', 'P3_Place': 'B'}
SOLD_OUT = 'P4_Place'
RELEASE = 'P5_Place'


def replay(path):
    ev = events(path)
    seats = sorted({e['token'] for e in ev if e['type'] == 'GENERATED' and e['tr'] == 'SEATS'})
    buyers = sorted({e['token'] for e in ev if e['type'] == 'GENERATED' and e['tr'] == 'BUYERS'})
    # Marking: seat -> ('unreleased',) | ('supply', k) | ('held', b) | ('sold', b);  buyer -> state.
    seat_at = {}
    for e in ev:
        if e['token'] in seats and e['type'] == 'GENERATED':
            seat_at[e['token']] = ('supply', OFFICES[e['place']]) if e['place'] in OFFICES else ('unreleased',)
    buyer_at = {b: ('waiting',) for b in buyers}
    carrier = {s: s for s in seats}         # recorded token -> seat it carries (a returned seat has a new number)
    pair_seat = {}                           # buyer -> seat held

    steps, problems = [], []

    def check_invariants(step):
        n = len(seats)
        pos = defaultdict(int)
        for s, where in seat_at.items():
            pos[where[0]] += 1
        if pos['unreleased'] + pos['supply'] + pos['held'] + pos['sold'] != n:
            problems.append(f'after {step}: seats invariant broken {dict(pos)}')
        held_by = defaultdict(int)
        for s, where in seat_at.items():
            if where[0] in ('held', 'sold'):
                held_by[where[1]] += 1
        for b, c in held_by.items():
            if c > 1:
                problems.append(f'after {step}: buyer {b} has {c} seats')
        if len(buyer_at) != len(buyers):
            problems.append(f'after {step}: buyers invariant broken')

    def fire(name, ok, why, apply):
        if not ok:
            problems.append(f'{name} fired but is not enabled: {why}')
            return
        apply()
        steps.append(name)
        check_invariants(name)

    # The buyer entering a Box Office just before each seat is consumed (a place handles one token at a time).
    for e in ev:
        t, tok, place, typ = e['t'], e['token'], e['place'], e['type']
        if typ == 'EXIT' and place == RELEASE and e['to'] in OFFICES and tok in seats:
            k = OFFICES[e['to']]
            fire(f'release({tok},{k})', seat_at[tok] == ('unreleased',), seat_at[tok],
                 lambda s=tok, k=k: seat_at.__setitem__(s, ('supply', k)))
        elif typ == 'EXIT' and place == 'P1_Place' and e['to'] in OFFICES and tok in buyers:
            k = OFFICES[e['to']]
            fire(f'admit({tok},{k})', buyer_at[tok] == ('waiting',), buyer_at[tok],
                 lambda: buyer_at.__setitem__(tok, ('queue', k)))
        elif typ == 'JOIN_CONSUMED' and place in OFFICES:
            k = OFFICES[place]
            s = carrier.get(tok)
            leads = [x for x in ev if x['type'] == 'ENTER' and x['place'] == place and x['t'] <= t]
            b = leads[-1]['token'] if leads else None
            ok = s is not None and b in buyer_at and buyer_at[b] == ('queue', k) and seat_at[s] == ('supply', k)
            def claim(b=b, s=s):
                buyer_at[b] = ('held',)
                seat_at[s] = ('held', b)
                pair_seat[b] = s
            fire(f'claim({b},{s},{k})', ok, (b, s, buyer_at.get(b), seat_at.get(s)), claim)
        elif typ == 'TERMINATE' and place in OFFICES and tok in buyers:
            s = pair_seat.get(tok)
            k = OFFICES[place]
            if e['arc'] == 'true':
                def pay(b=tok, s=s):
                    buyer_at[b] = ('sold',)
                    seat_at[s] = ('sold', b)
                fire(f'pay({tok},{s})', s is not None and seat_at[s] == ('held', tok), seat_at.get(s), pay)
            elif e['arc'] == 'false':
                # The fork child sent back to this Box Office carries the seat from now on.
                child = [c for c in {x['token'] for x in ev if tok < x['token'] < tok + 100}
                         if any(x['token'] == c and x['type'] == 'EXIT' and x['to'] == place for x in ev)]
                def lapse(b=tok, s=s, k=k, child=child):
                    buyer_at[b] = ('lapsed',)
                    seat_at[s] = ('supply', k)
                    for c in child:
                        carrier[c] = s
                fire(f'lapse({tok},{s})', s is not None and seat_at[s] == ('held', tok) and len(child) == 1,
                     (seat_at.get(s), child), lapse)
        elif typ == 'EXIT' and e['arc'] == 'TIMEOUT_ROUTE' and tok in buyers:
            fire(f'no_seat({tok})', buyer_at[tok][0] == 'queue', buyer_at[tok],
                 lambda b=tok: buyer_at.__setitem__(b, ('soldout',)))

    unresolved = [b for b, st in buyer_at.items() if st[0] not in ('sold', 'soldout', 'lapsed')]
    stuck = [s for s, st in seat_at.items() if st[0] in ('held', 'unreleased')]
    if unresolved:
        problems.append(f'buyers without an outcome at the end: {unresolved}')
    if stuck:
        problems.append(f'seats still held at the end: {stuck}')

    print(f'\n=== {path} ===')
    print(f'{len(steps)} transitions replayed: ' + ' '.join(steps))
    final_seats = ', '.join(f'{s}:{w[0]}' + (f'({w[1]})' if w[0] == 'supply' else '') for s, w in seat_at.items())
    counts = defaultdict(int)
    for st in buyer_at.values():
        counts[st[0]] += 1
    print(f'final marking: seats {final_seats}; buyers {dict(counts)}')
    if problems:
        print('DOES NOT CONFORM:')
        for p in problems:
            print('  -', p)
        return False
    print('CONFORMS: every step was enabled in the net, both invariants held after every step, '
          'and the run ends in a reachable, fully resolved marking.')
    return True


if __name__ == '__main__':
    results = [replay(p) for p in sys.argv[1:]]
    sys.exit(0 if all(results) else 1)
