# Design note: the ticket rush

Status: version 1 implemented on `feature/ticket-rush` (see "Version 1: what is implemented"); not merged.

## The problem

- Allocate scarce, individually identifiable resources (seats) to many concurrent buyers arriving at several independent sites (Box Offices), so that:
  - no seat is ever allocated twice;
  - every buyer gets an answer within a bounded time;
  - no shared database or central coordinator is needed.

## Why it flows from the architecture

| The problem needs | RPSO already has | In the Dining Philosophers |
|---|---|---|
| a seat with an identity | a token: every RPSO token carries a unique number | a fork |
| allocation without a lock | possession: a token is in one place at a time | a fork held at one philosopher's join |
| buy = buyer + seat together | the join role: consumes both inputs at once | "needs both forks" = join |
| hand the seat on (sold, or back to supply) | an addressed T_out | release to neighbours = fork role |
| a hold that lapses | the token's own deadline, `notAfter` | none |
| several Box Offices | each host holds its own seat tokens | each philosopher is a Node |
| the initial stock | an initial token generator | TABLE |

- **Deadlines are already part of the token:** τ = (id, data, version, notAfter), with `notAfter` as bounded waiting (`TokenInfo`). A lapsing hold and a "sold out" answer use what every token already carries; the timeout route gives that deadline a destination instead of a drop.
- **The pool join restores standard Petri-net semantics:** in a plain Petri net a place holds many tokens and a transition may consume any of them. RPSO's join deliberately pairs tokens of one workflow family, which is right inside one process. A seat supply is a place holding many seat tokens.
- **Closed to open:** the philosophers are a closed system (the same forks circulate among the same diners). The ticket rush is the open version: claims arrive from outside and meet a standing stock.
- **One line:** in RPSO, resource allocation is not built on top. A resource is a token, holding it is ownership, acquiring it is a join, and a hold's expiry is the token's own deadline.

## Goal

- A case study everyone knows: N seats, many more buyers, several Box Office hosts, no central lock.
- Claims to demonstrate:
  - **Safety:** no seat is ever sold twice.
  - **Progress:** every buyer gets a ticket or a "sold out" answer, and every seat ends up sold or back in a supply.
- Showcase line: correct by construction, visible in execution.

## Why RPSO (the attribution)

- **Follows from the architecture:**
  - The model is what runs: coordination exists only as rules derived from the model, so there is no hand-written coordination code for a proof to miss.
  - Small, fixed set of control roles: the generic host's token handling can be verified once and every model inherits it.
  - Ownership by possession: whoever holds seat 17's token holds seat 17; each fact has exactly one writer.
  - Runs are recorded in the model's terms: every seat can be audited by token number.
- **Does not come from RPSO:**
  - The invariant (supply + held + sold = N): Petri-net theory; it holds for any faithful implementation of the model.
  - Leases and timeouts: standard techniques.
  - Timeout routes and the pool join: extensions added here; once added, they inherit the transfer property like every other role.
- **The claim rests on three obligations:**
  - each control role defined as a Petri-net pattern;
  - rule generation shown to preserve the model;
  - the generic host shown to conserve tokens.
- **Wording until the obligations are met:** "RPSO is designed so that properties proved on the model hold in the running distributed system." Not "categorically".

## What the runtime does today

- **`notAfter`** is an absolute time (epoch ms) set by the token generator (`token.expire`).
- **Queue:** `Scheduler` marks a token past `notAfter` as `EXPIRED`; `EventReactor` drops it and reports the drop.
- **Join:** a waiting join expires only when another token arrives and the join map is scanned (lazy). Expired contributions are recorded as FAILED ("expired ... while waiting at the join").
- **Join pairing:** the join key is the token number rounded down to 100, so a join pairs tokens of one workflow family only.
- **One value per input name:** a second token with the same input name in the same family is ignored (`putIfAbsent`), with no report.
- **Dormant "Expired" control role:** `ServiceThread` dispatches node type `Expired` to `processExpiredType`, which records an exit and routes on with value "null". No model or editor uses it.
- **`FeedFwdNode`** exists in the dispatch, for feed-forward, and is not named in Architecture.md.

## The model

- **SEATS generator:** the initial supply, one token per seat (seat IDs 1..N), split across Box Office hosts.
- **BUYERS generator:** buyer requests at a chosen rate.
- **Admission:** an XOR gateway spreads buyers across Box Offices (not inclusive: it must never copy a buyer).
- **Purchase Node per Box Office:**
  - T_in, pool join: pairs one request with one seat.
  - Place: records "seat s held for buyer b", keyed by token number.
  - T_out: edge to Pay, which turns the hold into a sale.
- **Timeout routes:**
  - Buyer request not paired before its `notAfter`: route to SoldOut, which answers the buyer.
  - Hold not paid before its lease deadline: route the seat back to its supply.
- **Count process,** launched by a signal when the batch is settled:
  - fork to every Box Office; each returns the seat IDs it holds in supply and has sold;
  - join and compare with the full seat list: missing = lost, duplicated = dual-write fault.
  - Runs when tickets issued + sold-out answers = buyers, or at the last lease deadline at the latest.

## Feature 1: timeout routes (`notAfter` gets a destination)

- An arc from a T_in marked "on timeout" (dashed, clock symbol in the editor), compiled into the rules like a guarded route.
- No timeout arc: the current behaviour stays (drop and report).
- **Expiry stays lazy for now** (decided): a waiting token is checked when another token arrives. Consequence: the last tokens of a run take their timeout route only when something else arrives; the Count falls back to the last lease deadline in that case. An active sweep can be added later.
- **A timed-out join sends one token** carrying the inputs that did arrive plus the names of the missing ones.
- **Recording:** a TIMEOUT event per token, so the analysis counts timeouts as outcomes, not losses.
- **Retry guard:** a timeout route back to the same Node needs a retry count or a fresh lifetime rule.
- Implementation: build on the dormant `Expired` dispatch (decided).

## Feature 2: pool join

- A T_in control role that pairs tokens across workflow families, first in, first out per input name.
- Seats in a supply do not expire; requests keep their `notAfter` (timeout route = sold out).
- The paired token continues as the buyer's workflow and records the seat's token number as held.
- Pairing sets a fresh `notAfter` on the held seat: the lease.
- Second tokens with the same input name queue instead of being ignored.

## Feature 3: resource-path check (model level)

- Mark resource tokens in the model (the seat generator, or the arcs they use).
- Check that every role on a resource path is one in, one out: edge, XOR, merge, join, pool join.
- Reject a fork, or an inclusive gateway, on a resource path: either would copy a seat.
- This makes the place invariant (supply + held + sold = N) hold for every model that passes.

## Feature 4: seat audit (analysis)

- Per seat: the trace from supply to its final position, with exactly one final position.
- Lost seat: named, with the last place and hop where it was seen.
- Reconciliation: every "sold" row in a Box Office database matches exactly one token trace ending at Sold.

## Leases and clocks

- `notAfter` is set on one host's clock and checked on another's, so clock drift already matters today.
- **Assumption (decided):** hosts are internet-connected and kept in time by NTP, so drift is small (typically milliseconds). The margin stays in the design and in the TLA+ bound, but can be small; the clock-alignment analysis checks the assumption in each run.
- Re-issuing a seat that looks lost is safe only after its lease deadline plus a margin larger than the drift.
- The clock-alignment analysis measures the drift in each run, so a run can show the margin held.

## Proof plan

- **Model:** place invariant supply + held + sold = N, proved per seat (seats do not interact); confirmed in Workcraft on the exported seat net.
- **Done (model check):** `research/ticket-rush/ticket_rush_check.py` (run: `python3 research/ticket-rush/ticket_rush_check.py`, about 3.5 min; needs sympy).
  - Place invariants hold: seats (Unreleased + Supply + Held + Sold = N) and buyers (Waiting + Queue + Held + Sold + SoldOut + Lapsed = B).
  - Exhaustive check, seats released to either of 2 Box Offices, 3 seats, 4 buyers, timeouts firing at any moment: 121,386 states, safety holds in all; 2,432 end states, none unresolved, no deadlock.
  - Inclusive admission (copies a buyer): one buyer gets two seats in 3 steps.
  - Naive re-issue: the seats invariant is broken; a double sale is reached in 7 steps.
- **Protocol:** TLA+ specification of Box Offices, holders and buyers over a network that loses, delays, reorders and duplicates messages, with leases and a drift bound; TLC checks NoDoubleSale for a small case.
  - Run it twice: margin > drift passes; margin < drift gives the overselling trace.
- **Implementation:** trace checking of each recorded run against the model, fault-injection runs (drop, duplicate, delay, kill a host, skew clocks), and the seat audit.
- **Obligations behind the attribution:** each control role defined as a Petri-net pattern; rule generation shown to preserve the model; the generic host shown to conserve tokens.

## Known weak spots (to state openly)

- A Place's database write and its token send are not atomic (dual write). Remedies: writes keyed by token number, and the outbox pattern for resource-handling services.
- A seat token lost in transit is only recovered through the lease; the Count names it after the run.
- A global count is exact only when no seat is in transit: when the batch is settled or the last lease has passed.

## Build order

1. TLA+ specification of the lease protocol (no runtime change; settles the timing rules).
2. Timeout routes, with the active sweep and TIMEOUT recording.
3. Pool join.
4. Resource-path check in the editor and the rule checks.
5. Seat audit and the Count process.
6. Ticket-rush model, launcher, recorded runs and the article.

## Decisions

- The pool join is a setting on the existing JoinNode (`"pool": "<resource input>"`), not a new role: input naming, input counts and the editor keep working.
- A timeout route is a T_in setting (`"timeout_target": "<place id>"`) for version 1; a drawn arc comes with editor support.
- Pool joins get an active wake-up at each waiting token's `notAfter` (see below); ordinary joins stay lazy.
- Version 1 has no re-issue of lost seats: safety stays absolute; lost seats are named by the audit.
- Join expiry stays lazy for now.
- Hosts are NTP-synchronised; a small drift margin is enough, checked per run.
- Timeout routes build on the dormant `Expired` role.

## Version 1: what is implemented

- **Rule generation (`RuleDeployer`):**
  - `"pool"` on a JoinNode T_in → fact `PoolJoin(resourceInput)`.
  - `"timeout_target"` on a T_in → `meetsCondition(target, operation, TIMEOUT_ROUTE, "")`.
- **Host (`ServiceThread`, `EventReactor`):**
  - Pool join: a first-in, first-out queue per input, across workflows; the oldest of each input are paired.
  - A repeat delivery of a waiting token number is discarded and reported.
  - The resource input (seats) never expires while it waits.
  - The pair continues as the buyer's token and holds the seat's number; it lives as long as the longer-lived of the two, so a returned seat cannot expire on the way back.
  - Timeout routes are kept apart from normal routes and from fork targets; only a timed-out token takes them.
  - A timed-out token keeps its input name (`request`) and gets 30 s to deliver its answer.
  - Wake-up: at a waiting token's `notAfter` a wake-up is queued into the place's own queue, so expiry runs on the place's own thread. Needed because lazy expiry left buyers at a Box Office whose seats were gone with no answer.
  - A returned seat is labelled with the pool's resource input (`seat`), not the first input name.
- **Recording:** a pool-join arrival is BUFFERED; a pairing records ENTER for the buyer and JOIN_CONSUMED for the seat; a timeout is an EXIT with arc `TIMEOUT_ROUTE`.
- **Editor:** keeps `pool` and `timeout_target` when it loads and saves a model (no drawing support yet). Its join check knows pool joins: arcs fill inputs by the name the feeding place returns (several arcs may fill one input), every input must be fed, and the pool input must exist.
- **Model and launcher:** `petrinet/Workflow/Ticket_Rush`, `btsn.petrinet.ProjectLoader/Ticket_Rush_BuildAndRun.xml`.
  - Two processes meet at the pool joins: seat release and buyers.
  - Seat release: SEATS generator (v001; 2 seats at the start, 1 more after 1.5 s) → Seat Release (P5, random A or B) → the Box Office's supply. Each seat is its own workflow.
  - Buyers: BUYERS generator (v002; 8 buyers, one every 250 ms, lifetime 8 s) → Admission (P1, random A or B) → the Box Office.
  - Box Office service: true = sold; false = abandoned: the seat returns to its supply and the buyer lapses. Sold Out (P4) answers timed-out buyers.
- **Audit:** `research/ticket-rush/seat_audit.py` follows each seat through pairings and returns, and checks every seat ends exactly once, none is sold twice, and every buyer has exactly one outcome.

## Version 1: results

- Runs 1–3 used an initial marking for the seats; runs 4–5 the seat-release process. All audits passed and all runs conform:

| Run | Sold | Lapsed | Sold out | Seats in supply | Lost |
|---|---|---|---|---|---|
| 1 | 3 | 2 | 3 | 0 | 0 |
| 2 | 3 | 1 | 4 | 0 | 0 |
| 3 | 2 | 5 | 1 | 1 | 0 |
| 4 | 3 | 2 | 3 | 0 | 0 |
| 5 | 2 | 3 | 3 | 1 | 0 |

- Run 1: Box Office B's single seat was abandoned twice and resold until it sold.
- Run 3: the sold-out buyer was at Box Office B after its seat had sold, told 8.02 s after arriving (lifetime plus the wake-up margin), while A still held a seat: admission sends each buyer to one office.
- **Conformance with the Petri net:** `research/ticket-rush/conformance.py` replays each run as a firing sequence of the net (admit, claim, pay, lapse, no seat in time). All runs conform: every step enabled, both invariants held after every step, final marking fully resolved (21, 20, 23, 24 and 24 transitions). A copy of run 1 with one abandonment record removed is rejected.
- **Regression:** all 7 CI check jobs pass; Dining Philosophers (identical to the baseline run), P1 Tutorial, Extra Fork Child, Rendezvous, Loan Compensation (signals) and Emergency Department run as before. The new code only acts when a model has a pool join or a timeout route.

## Version 1: known limits

- Hold and payment are one step (simulated); a true hold with a lease is version 2.
- Admission sends each buyer to one Box Office; no rebalancing of buyers or seats.
- Timeout routes are taken only at pool joins; on other T_ins they are generated but unused.
- A timeout is recorded with the place's T_out as its transition; it leaves from the T_in.
- The "consumed by" link is not kept in the consolidated Monitor tables, so the audit infers it from event order at the place (exact, because a place handles one token at a time). Moving the audit into the Java analyser needs that link kept.
- No drawing support in the editor for pool joins or timeout routes.

## Open questions for Alex

- Should a timed-out ordinary join send one token with the partial inputs, or each waiting token on its own?
- How to mark resource tokens: on the generator or on the arcs?
- Lease length and drift margin: per model, or per generator?
- Should the "ignored second token at a join" be reported now, independently of this work?
