# Dual Barber — live acceptance

**Status: passed and merged into main on 18 December 2026.** [PR #253](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/pull/253) includes the validated work from PR #251. Tested commit `044a1afae92b851fd1a2d287bb0c7a32726d9bf0`; merge `d659f064`. These changes postdate Windows release v0.1.4.

## Model and workload

The actual Swing Process Editor creates two independent Nodes (T_in → Place → T_out), binds the same ordinary HaircutService to P1/P2, sets each T_in buffer to three waiting tokens, and uses standard Gateway T_out transitions. Success leads to termination; an explicit BUFFER_FULL equality guard leads to the other barber's T_in. The editor validates, deploys, saves, reopens and generates the normal Build and Run launcher. No hand-authored process, rule or deployment fixtures are used.

Both hosts run in separate JVMs with Monitor using the normal launcher. The isolated test checkout sets the administrative queue floor to one so the model's three-slot business buffers determine capacity. A two-second haircut is ordinary business code with no orchestration logic. Each run issues 22 independent customers: an isolated arrival, a burst of 20, and a recovery arrival. The overload is deliberate, not a prediction of typical customer rejection rates.

## Live results

[GitHub Actions: all five scenarios](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/actions/runs/50261710935).

| Scenario | Initial choice | Purpose | Status |
|---|---|---|---|
| Forward | Barber 1 | Overflow to Barber 2 | PASS |
| Reverse | Barber 2 | Overflow to Barber 1 | PASS |
| No rule | Barber 1 | Without an explicit guard, no alternate | PASS |
| Binding | Barber 1 | Distinct business return aliases; original input preserved | PASS |
| Random | Uniform random choice per customer | Both directions in one process version | PASS |

The binding test also temporarily introduces an incompatible input and verifies editor rejection, then restores the compatible contract. The separate declared return aliases survive Deploy and reopen.

### Random arrivals

The Event Generator's explicit **Random arrivals** setting selects exactly one connected ordinary T_in per independent root, uniformly, using a fixed seed of 42 in CI for reproducibility. Normal user runs are unseeded. This is not a fork, a marking, a load-aware dispatcher or an additional version. With the option off, the existing marking semantics are unchanged. Build and Run passes the actual model's deployed operation identities; the generator resolves addresses once and uses the existing token and publication machinery.

| Measurement | Barber 1 | Barber 2 |
|---|---:|---:|
| Initial customers | 11 | 11 |
| Completed haircuts | 5 | 4 |
| Rerouted to the other barber | 6 | 7 |
| Maximum waiting queue | 3 | 3 |

Of the 22 customers, 9 completed and 13 exhausted their alternatives after both barbers refused them. There were zero unaccounted tokens, zero routing loops, no fake business invocations and no forks. Structural and temporal analysis both passed. The equal initial split is the observed seeded result, not a guarantee of random selection.

## How the tests verify architecture

Verification compares actual generator identities and timestamps, Monitor event records and business service start/end logs. Each customer has exactly one terminal outcome, at most one reroute and at most two refusals. A refused Place never executes that customer. The no-rule case cannot send to the alternate. Actual queue saturation, conservation, identity and Monitor counts are checked. CI retains raw logs, generated model and launcher, and an editor-rendered diagram as run artifacts subject to retention.

Host-level regressions verify common packet preparation, parser and control dispatcher entry, canonical input preservation, unchanged token ownership and lifetime, model rule changes and cycle prevention. All seven shared infrastructure suites, the live Dining Philosophers regression and Windows distribution build also passed at the tested commit.

## Architectural reasoning

The first live test exposed that a separate infrastructure selector interpreted a compiled Gateway guard incorrectly. The correction removed the selector and emulated a standard Place result at the bound invocation boundary. The normal T_out evaluates the ordinary propagated rules. Post-selection lifecycle checks preserve explicit-only routing, a single alternate, token lifetime and unsuccessful-attempt memory.

**We extend the vocabulary of return values, not the routing architecture.** Redundancy belongs to the process model. The business service does not know about its alternate.

See [infrastructure routing](../infrastructure-routing/README.md) and [Architecture.md](../../Architecture.md#architectural-invariant-for-infrastructure-outcomes).

Remaining work: dedicated Animator support for BUFFER_FULL/REROUTED, comparative performance benchmarking, broader business-schema compatibility and the other reserved invocation outcomes. This is a live research acceptance test, not a production resilience or delivery guarantee.
