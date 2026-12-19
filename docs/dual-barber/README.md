# Dual Barber — live acceptance

**Status: passed and merged into main on 18 December 2026.** [PR #253](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/pull/253) includes the validated work from PR #251. Tested commit `044a1afae92b851fd1a2d287bb0c7a32726d9bf0`; merge `d659f064`. These changes postdate Windows release v0.1.4.

## Run or replay the permanent example

**[Watch the recorded Dual Sleeping Barber run](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/?model=../../btsn.common/ProcessDefinitionFolder/petrinet/Workflow/Dual_Sleeping_Barber.json&run=../../btsn.common/AnalysisFolder/PetriNet/Analysis_Dual_Sleeping_Barber.txt)** · [Process model](../../btsn.common/ProcessDefinitionFolder/petrinet/Workflow/Dual_Sleeping_Barber.json) · [Deployment](../../btsn.common/ServiceDeploymentFolder/petrinet/Dual_Sleeping_Barber.json) · [Recorded analysis](../../btsn.common/AnalysisFolder/PetriNet/Analysis_Dual_Sleeping_Barber.txt)

The editor-generated random-arrival model from the successful test is now a permanent example named `Dual_Sleeping_Barber` (only the file/deployment reference was renamed, to keep the acceptance test independently generated). The browser and desktop Animator use the original Monitor marking events, not a simulation. Refusals and discards are counted, not animated: each T_in shows a running "N refused" count and each T_out a running "N discarded" count, and both stay visible. A refused or rerouted customer is not drawn moving; a customer the other barber takes appears in that barber's queue when its arrival is recorded. The published run finishes with 9 completions, 26 refusals (13 at each barber) and 13 discards (7 at Barber 1, 6 at Barber 2); temporary refusals and fork/join consumption are not discards. Rewinding recomputes the counts from the recording.

To run locally, use current source (not v0.1.4). Open the model in Process Editor; it is already bound to the ordinary HaircutService and deployed to P1 and P2. Select the Event Generator: Token Data File Name is (none), Event Triggering File Name is Dual_Sleeping_Barber_Overload.csv (already selected), and Random arrivals is enabled. Build reuses that authored file without overwriting it; the regular Rate and token count do not apply. The generated launcher and recorded overload schedule are included:

- [Build and Run launcher](../../btsn.petrinet.ProjectLoader/Dual_Sleeping_Barber_BuildAndRun.xml)
- [Deployment profile](../../btsn.services/deployments/models/Dual_Sleeping_BarberDeployment.json)
- [Overload schedule](../../btsn.common.eventgenerators/EventTriggeringFile/Workloads/Dual_Sleeping_Barber_Overload.csv)

The model's declared T_in buffer overrides the host default, so no template changes are needed. Open the saved model, Build, Run on hosts, and replay the collected analysis. The authored CSV supplies all 22 arrivals. Alternatively, from the repository root in PowerShell, use the launcher with a fixed random seed:

```powershell
ant -f btsn.petrinet.ProjectLoader/Dual_Sleeping_Barber_BuildAndRun.xml "-Darrival.seed=42"
```

This runs the shared Build and Run phases and the 22-customer overload schedule (one customer, 20-customer burst, recovery customer). The seed fixes initial selection, not concurrent scheduling, so exact queue outcomes can differ between runs. Stop the host JVMs after collection before running `ant -f btsn.petrinet.ProjectLoader/Dual_Sleeping_Barber_BuildAndRun.xml analyse`. The shared host default remains 50; no manual adjustment is needed.

## Model and workload

The actual Swing Process Editor creates two independent Nodes (T_in → Place → T_out), binds the same ordinary HaircutService to P1/P2, sets each T_in buffer to three waiting tokens, and uses standard Gateway T_out transitions. Success leads to termination; an explicit BUFFER_FULL equality guard leads to the other barber's T_in. The editor validates, deploys, saves, reopens and generates the normal Build and Run launcher. No hand-authored process, rule or deployment fixtures are used.

Both hosts run in separate JVMs with Monitor using the normal launcher. The original recorded run used an isolated administrative queue floor of one. The current runtime uses the model's declared three-slot buffers in place of the host default, and the live regression exercises the unchanged default of 50. A two-second haircut is ordinary business code with no orchestration logic. Each run issues 22 independent customers: an isolated arrival, a burst of 20, and a recovery arrival. The overload is deliberate, not a prediction of typical customer rejection rates.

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

The analysis report states these outcomes in infrastructure terms, because the analysis serves every model. A customer who gives up after both barbers refused appears as `Dropped: refused at every place the model routes it to`. The barbershop meaning, that the customer left, comes from this model, not from the report. The report's **ADMISSION AND OVERFLOW** section gives each barber's first arrivals, customers rerouted in, refusals, reroutes out, drops, haircuts and peak queue, with every customer counted once. A customer rerouted to a barber who never recorded the arrival is reported as lost in transit, and the structural result becomes `[CHECK]`.

## Steady stream run

The overload run above sends one burst, which fills both barbers at the same moment, so a rerouted customer usually finds the other barber full too. Real traffic is a stream: short clumps at one barber while the other has room. The steady-stream run uses the same model and host settings, with `Workloads/Dual_Sleeping_Barber_Stream.csv`: 73 customers at random times, about 0.9 per second for 30 s, 1.5 per second for 15 s, then 0.9 per second (the two barbers together serve about one customer per second).

| Phase | Customers | Served by first barber | Served after reroute | Shed |
|---|---:|---:|---:|---:|
| Steady (0–30 s) | 40 | 30 | 5 | 5 |
| Busy (30–45 s) | 21 | 10 | 4 | 7 |
| Steady (45–65 s) | 12 | 11 | 0 | 1 |
| Total | 73 | 51 | 9 | 13 |

All 73 are accounted for and the structural result is OK; each barber served 30, and each queue peaked at its capacity of 3. The recording is `btsn.common/AnalysisFolder/PetriNet/Analysis_Dual_Sleeping_Barber_Stream.txt`; replay it with **Load Analysis…** or in the browser replay. To run it, choose `Dual_Sleeping_Barber_Stream.csv` as the Event Triggering File in the editor, then Build and Run on hosts. Which barber each customer chooses is random, so a new run gives similar but not identical counts; the recorded run used `arrival.seed=42`.

There is no central dispatcher. Each host admits or refuses on its own, and the model's BUFFER_FULL arcs decide where a refused customer goes, so losing one barber does not stop the other. A dispatcher that sees both queues before sending a customer would shed fewer customers than "choose at random, then try the other"; this design trades that for having no central component.

## How the tests verify architecture

Verification compares actual generator identities and timestamps, Monitor event records and business service start/end logs. Each customer has exactly one terminal outcome, at most one reroute and at most two refusals. A refused Place never executes that customer. The no-rule case cannot send to the alternate. Actual queue saturation, conservation, identity and Monitor counts are checked. CI retains raw logs, generated model and launcher, and an editor-rendered diagram as run artifacts subject to retention.

Host-level regressions verify common packet preparation, parser and control dispatcher entry, canonical input preservation, unchanged token ownership and lifetime, model rule changes and cycle prevention. All seven shared infrastructure suites, the live Dining Philosophers regression and Windows distribution build also passed at the tested commit.

## Architectural reasoning

The first live test exposed that a separate infrastructure selector interpreted a compiled Gateway guard incorrectly. The correction removed the selector and emulated a standard Place result at the bound invocation boundary. The normal T_out evaluates the ordinary propagated rules. Post-selection lifecycle checks preserve explicit-only routing, a single alternate, token lifetime and unsuccessful-attempt memory.

**We extend the vocabulary of return values, not the routing architecture.** Redundancy belongs to the process model. The business service does not know about its alternate.

See [infrastructure routing](../infrastructure-routing/README.md) and [Architecture.md](../../Architecture.md#architectural-invariant-for-infrastructure-outcomes).

Remaining work: comparative performance benchmarking, broader business-schema compatibility and the other reserved invocation outcomes. This is a live research acceptance test, not a production resilience or delivery guarantee.
