"""
Ticket rush: exhaustive state-space check of the Petri net, and its place invariants.

Tokens carry identities (coloured net): seats 1..N, buyers 1..B. Seats start unreleased and are released
to one Box Office each by the seat-release process (as in the RPSO model).
Every interleaving is explored; timeouts may fire at any moment (no clocks), so the
safety results hold whatever the timing.

Variants:
  correct    XOR admission, no re-issue          (the design)
  inclusive  admission copies a buyer to every Box Office   (should break "one seat per buyer")
  reissue    a Box Office re-creates a seat it thinks is lost (should break "no seat sold twice")
"""
import sys
from collections import Counter, deque
import sympy as sp


def run(variant, seat_home, buyers, offices):
    seats = list(seat_home)
    init = Counter()
    for s in seats:
        init[('seat', s, 'unreleased')] += 1
    for b in buyers:
        init[('buyer', b, 'waiting')] += 1

    def key(m):
        return tuple(sorted((t, n) for t, n in m.items() if n))

    def successors(m):
        out = []
        toks = [t for t, n in m.items() if n]
        for t in toks:
            kind = t[0]
            if kind == 'seat' and t[2] == 'unreleased':
                for k in offices:
                    n = m.copy(); n[t] -= 1; n[('seat', t[1], 'supply', k)] += 1
                    out.append((f'release seat {t[1]} to office {k}', n))
            if kind == 'buyer' and t[2] == 'waiting':
                b = t[1]
                if variant == 'inclusive':
                    n = m.copy(); n[t] -= 1
                    for k in offices:
                        n[('buyer', b, 'queue', k)] += 1
                    out.append((f'admit buyer {b} to every office (copy)', n))
                else:
                    for k in offices:
                        n = m.copy(); n[t] -= 1; n[('buyer', b, 'queue', k)] += 1
                        out.append((f'admit buyer {b} to office {k}', n))
            if kind == 'buyer' and t[2] == 'queue':
                b, k = t[1], t[3]
                for s_tok in toks:
                    if s_tok[0] == 'seat' and s_tok[2] == 'supply' and s_tok[3] == k:
                        s = s_tok[1]
                        n = m.copy(); n[t] -= 1; n[s_tok] -= 1; n[('pair', b, s, 'held', k)] += 1
                        out.append((f'claim: buyer {b} + seat {s} at office {k}', n))
                n = m.copy(); n[t] -= 1; n[('buyer', b, 'soldout')] += 1
                out.append((f'timeout: buyer {b} told sold out', n))
            if kind == 'pair' and t[3] == 'held':
                b, s, k = t[1], t[2], t[4]
                n = m.copy(); n[t] -= 1; n[('pair', b, s, 'sold', k)] += 1
                out.append((f'pay: buyer {b} buys seat {s}', n))
                n = m.copy(); n[t] -= 1; n[('seat', s, 'supply', k)] += 1; n[('buyer', b, 'lapsed')] += 1
                out.append((f'timeout: hold of seat {s} by buyer {b} lapses', n))
                if variant == 'reissue':  # a Box Office re-creates a seat it thinks is lost
                    if not m[('seat', s, 'supply', k)]:
                        n = m.copy(); n[('seat', s, 'supply', k)] += 1
                        out.append((f're-issue seat {s} (presumed lost)', n))
        return out

    def check(m):
        problems = []
        sold = Counter(t[2] for t, n in m.items() for _ in range(n) if t[0] == 'pair' and t[3] == 'sold')
        for s, c in sold.items():
            if c > 1:
                problems.append(f'seat {s} sold {c} times')
        per_buyer = Counter(t[1] for t, n in m.items() for _ in range(n) if t[0] == 'pair')
        for b, c in per_buyer.items():
            if c > 1:
                problems.append(f'buyer {b} holds or bought {c} seats')
        seat_tokens = Counter()
        for t, n in m.items():
            if t[0] == 'seat':
                seat_tokens[t[1]] += n
            elif t[0] == 'pair':
                seat_tokens[t[2]] += n
        for s in seats:
            if seat_tokens[s] != 1:
                problems.append(f'seat {s} exists {seat_tokens[s]} times (should be exactly 1)')
        return problems

    start = key(init)
    parent = {start: None}
    queue = deque([init])
    edges = 0
    terminals = []
    violation = None
    oversell = None
    while queue:
        m = queue.popleft()
        k = key(m)
        p = check(m)
        if p and violation is None:
            violation = (k, p)
        if p and oversell is None and any('sold' in x and 'times' in x for x in p):
            oversell = (k, p)
        succ = successors(m)
        if not succ:
            terminals.append(m)
        for label, n in succ:
            edges += 1
            nk = key(n)
            if nk not in parent:
                parent[nk] = (k, label)
                queue.append(n)

    print(f'\n=== {variant}: {len(seats)} seats released to any of offices {offices}, {len(buyers)} buyers ===')
    print(f'reachable states: {len(parent)}   transitions explored: {edges}   end states: {len(terminals)}')
    def show(found, title):
        k, p = found
        trace = []
        while parent[k] is not None:
            k, label = parent[k]
            trace.append(label)
        print(title, '; '.join(p))
        print('shortest event sequence that reaches it:')
        for i, step in enumerate(reversed(trace), 1):
            print(f'  {i}. {step}')
    if violation:
        show(violation, 'SAFETY VIOLATED:')
        if oversell and oversell != violation:
            show(oversell, 'OVERSELL:')
        return False
    print('safety holds in every reachable state: no seat sold twice, no buyer with two seats, every seat exists exactly once')

    final_buyer = {'soldout', 'lapsed'}
    stuck = 0
    early_soldout = 0
    sold_counts = Counter()
    for m in terminals:
        ok = True
        for t, n in m.items():
            if not n:
                continue
            if t[0] == 'buyer' and t[2] not in final_buyer:
                ok = False
            if t[0] == 'pair' and t[3] != 'sold':
                ok = False
            if t[0] == 'seat' and t[2] == 'unreleased':
                ok = False
        if not ok:
            stuck += 1
        sold = sum(n for t, n in m.items() if t[0] == 'pair' and t[3] == 'sold')
        sold_counts[sold] += 1
        if any(t[0] == 'seat' and t[2] == 'supply' and n for t, n in m.items()) and any(t[0] == 'buyer' and t[2] == 'soldout' and n for t, n in m.items()):
            early_soldout += 1
    print(f'end states with a buyer or a hold left unresolved: {stuck}')
    print(f'end states by seats sold: {dict(sorted(sold_counts.items()))}')
    print(f'end states where a buyer was told "sold out" while a seat was still in supply: {early_soldout} '
          f'(possible only because timeouts can fire at any moment here; with real deadlines this is about timing, not safety)')
    return True


def invariants():
    print('\n=== Place invariants of the uncoloured net (one Box Office) ===')
    places = ['Unreleased', 'Waiting', 'Queue', 'Supply', 'Held', 'Sold', 'SoldOut', 'Lapsed']
    trans = {
        'release':    {'Unreleased': -1, 'Supply': +1},
        'admit':      {'Waiting': -1, 'Queue': +1},
        'claim':      {'Queue': -1, 'Supply': -1, 'Held': +1},
        'pay':        {'Held': -1, 'Sold': +1},
        'no seat in time': {'Queue': -1, 'SoldOut': +1},
        'hold lapses': {'Held': -1, 'Supply': +1, 'Lapsed': +1},
    }
    # A held/sold token is a (buyer, seat) pair, so it counts once for seats and once for buyers.
    named = {
        'seats:  Unreleased + Supply + Held + Sold = N': {'Unreleased': 1, 'Supply': 1, 'Held': 1, 'Sold': 1},
        'buyers: Waiting + Queue + Held + Sold + SoldOut + Lapsed = B':
            {'Waiting': 1, 'Queue': 1, 'Held': 1, 'Sold': 1, 'SoldOut': 1, 'Lapsed': 1},
    }
    def report(trans, title):
        C = sp.Matrix([[trans[t].get(p, 0) for t in trans] for p in places])
        print(f'{title}: {len(C.T.nullspace())} independent invariant(s)')
        for name, w in named.items():
            y = sp.Matrix([[w.get(p, 0) for p in places]])
            broken = [t for t, col in zip(trans, (y * C).tolist()[0]) if col != 0]
            print('   ', name, ' holds' if not broken else f' BROKEN by: {", ".join(broken)}')
    report(trans, 'design')
    bad = dict(trans)
    bad['re-issue'] = {'Supply': +1}
    report(bad, 'with naive re-issue')


if __name__ == '__main__':
    invariants()
    seat_home = {1: 'A', 2: 'A', 3: 'B'}
    buyers = [1, 2, 3, 4]
    offices = ['A', 'B']
    results = {v: run(v, seat_home, buyers, offices) for v in ['correct', 'inclusive', 'reissue']}
    print('\nSummary:', {v: ('safe' if ok else 'violation found') for v, ok in results.items()})
    sys.exit(0 if results['correct'] and not results['inclusive'] and not results['reissue'] else 1)
