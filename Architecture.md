# How RPSO is implemented

[Reference.md](Reference.md#architecture-coordination-and-business-meaning) explains the
architecture's ideas: Places bound to services, transitions as rules, tokens as messages.
This page shows the machinery underneath: which programs run, what they send each other,
where the rules live, and what happens, step by step, when you run a process.

## Terms

The architecture separates **what is modelled**, **where it is deployed**, and
**what executes it**. In the process model, a **Node** is the logical orchestration
unit **T_in → Place → T_out**. A Node is not a program or a network address.
Deployment assigns that logical unit's service operation to a **host target**
(`P1`, `P2`, …), where a generic orchestration host executes its behaviour.

The current editor, configuration and Java launcher also use the word *node*
for a host target (for example, `ServiceLoader -node P1`). That is an existing
implementation name, **not** a second definition of the logical Node. A host
target may execute logical Nodes belonging to multiple processes or versions.

```mermaid
flowchart TB
    subgraph MODEL["1 · PROCESS MODEL"]
        direction TB
        subgraph LOGICAL["Logical Node: Triage"]
            direction LR
            TIN["T_in<br/>control role: edge"] --> PL(("Place<br/>Triage")) --> TOUT["T_out<br/>control role: gateway"]
        end
    end
    subgraph DEPLOY["2 · DEPLOYMENT"]
        TARGET["Host target P1<br/>channel, address and ports"]
    end
    subgraph MACHINE["3 · EXECUTION: machine 192.168.1.82"]
        direction TB
        subgraph HOST["Orchestration host P1 (generic program)"]
            OT["Orchestration thread<br/>T_in → P → T_out"]
        end
        H2["Orchestration host P2 (another host target)"]
    end
    PS["Place Service: business code<br/>Java in-process or REST,<br/>possibly on another machine"]
    LOGICAL -- "assigned to (Deploy)" --> TARGET
    TARGET -- "runs as (Build and Run)" --> HOST
    OT -- "invokes" --> PS
    style H2 stroke-dasharray: 5 4
```

| Layer | Term | Meaning |
|---|---|---|
| **Process model** | **Node (logical)** | The orchestration unit **T_in → Place → T_out**: the Place and its associated incoming and outgoing transition behaviour. It is a conceptual grouping within the process model, not a separate running program |
| | **Place** | A Petri-net Place, representing a processing step bound to a Place Service operation; for example Triage |
| | **Transition** | The T_in behaviour collects inputs; T_out determines propagation. These are transitions in the Petri-net sense, each given an explicit control role, not separately deployed services; grouping them with a Place does not require exclusive ownership of a transition |
| | **Control role** | What a transition does: edge, gateway, fork, join, merge, terminate or signal. In a plain Petri net these behaviours emerge from the structure of the net; RPSO defines them on the transition. A plain net's choice is a conflict: several transitions compete for one token and which fires is non-deterministic. RPSO has no such conflict: each token is addressed to its next service, and at a gateway the route is chosen by the data the service returns. The editor currently calls this the transition's **Node Type**, a legacy UI name distinct from the logical Node |
| **Deployment** | **Host target** (also called *node* in existing configuration) | The runtime destination `P1`, `P2`, … to which a logical Node's service operation is assigned. The infrastructure definition supplies its channel, network address and ports |
| **Execution** | **Machine** | A physical or virtual computer. One machine can run several orchestration hosts |
| | **Orchestration host** (*RPSO host* in the README) | A running instance of the same generic program, identified by its host target. It executes installed rules, handles tokens and invokes Place Services; it contains no process-specific business logic of its own |
| | **Orchestration thread** | A `ServiceThread` within the host that performs T_in → P → T_out for one operation, using the rules installed on that host |
| | **Place Service** | The actual business implementation, called as a Java class in-process or through a REST endpoint in any language, potentially on another machine |
| | **Service Host** | Where a REST Place Service runs: any machine or cloud platform. It needs no RPSO software; a Java Place Service instead runs inside the orchestration host |

Read the diagram from top to bottom: **the logical Node** defines what must happen;
**Deploy** assigns its service operation to a host target; **Build and Run**
starts the generic orchestration host on the selected machine. The orchestration
thread implements the Node's T_in → P → T_out behaviour and invokes the bound
Place Service. The operation's **canonical binding** defines its named inputs
and returned attribute at the Place/Place Service interface.

This is not necessarily a one-to-one mapping. In the concurrent healthcare run,
host target `P4` handles Radiology for both the patient workflow and federated
requests, distinguished by version and operation. A machine can run hosts for
multiple targets (the tutorials run all six on one), and a REST Place Service can
run on a different machine. The logical Node remains a process-model concept
regardless of where it executes.

## The programs in a run

A run is a handful of ordinary Java programs exchanging UDP messages. Nothing in it is a
central engine: once the rules are installed, the orchestration hosts pass tokens directly
to each other.

```mermaid
flowchart TB
    ED["ProcessEditor: draws the process, writes the launcher, replays the report"]
    L["Launcher (Ant): runs the phases"]
    G["Event generator: deploys a version's rules, then fires its tokens"]
    subgraph Hosts["Orchestration hosts: one per host target, on any machine"]
        direction LR
        P1["P1"] --> P2["P2"] & P3["P3"]
        P2 & P3 --> P4["P4"]
    end
    M["Monitor: collects the records; analysis and charts"]
    ED -- "writes" --> L -- "starts" --> G
    G -- "rule messages to every host (control plane),<br/>then tokens to the first Place" --> Hosts
    Hosts -. "records, collected after the run" .-> M
```

| Program | Where the code is | What it does |
|---|---|---|
| Orchestration host | `btsn.rpso.host` (`ServiceLoader -node Pn`) | One per host target (`-node` is the existing launcher argument). Receives rules and tokens, invokes bound Place Services, routes results and records events |
| Deployment tooling | `btsn.common/src/org/btsn/rulecontroller` | `TopologyBindingGenerator` writes each operation's inputs and result; `RuleDeployer` compiles the process into a rule fragment for each Place and sends each host its fragment |
| Event generator | `btsn.common.eventgenerators` (`GenericPetriNetTokenGenerator`) | Deploys a version (through `RuleDeployer`), then fires that version's tokens on a schedule |
| Monitor | `btsn.common.Monitor` (`MonitorService`, `derby/Analysis`) | Gathers every host's records after the run; the analysis and charts read them |
| Launcher | `btsn.services/build/workflows/process-runtime.xml` | Starts the hosts and Monitor, then runs the phases below; `HostLaunch` does the per-host steps |
| Editor | `btsn.workflowEditor` | Saves the process as JSON, writes the launcher (Create Build and Run), runs it (Run on hosts) and replays the report |

Every orchestration host runs the same program. Its deployed rules, operation bindings
and Place Services determine whether it executes a credit check, an underwriting
join, or some other logical Node's behaviour.

## Inside an orchestration host

The orchestration host identified by host target `Pn` serves the business-operation
identity `Pn_Place` and two operational Places: `Pn_InitializationService`
and `Pn_CollectorService`, used in the initialisation and collection processes.
It can also serve process versions that use the same target. For each operation,
the host starts an orchestration thread (`ServiceThread`) on a token socket and a
`RuleHandler` on a rule socket. A Java Place Service is loaded into the host
and called in-process; a REST Place Service runs wherever its endpoint is served.

```mermaid
flowchart TB
    subgraph Host["ORCHESTRATION HOST for target Pn"]
        direction TB
        RH["RuleHandler<br/>rule socket: receives rules"]
        RF[("RuleFolder.vNNN/operation/<br/>Service.ruleml")]
        ER["EventReactor<br/>token socket: receives tokens,<br/>unzips, reassembles chunks"]
        SC["Scheduler<br/>drop expired tokens,<br/>order the queue"]
        ST["Orchestration thread: ServiceThread<br/>(one per operation)<br/>T_in: buffer, join inputs<br/>P: call the Place Service<br/>T_out: route by the rules"]
        SH["ServiceHelper"]
        JS["Place Service<br/>Java class"]
        EP["EventPublisher<br/>zip, split, send"]
        DB[("Derby database<br/>ServiceAnalysisDataBase")]
    end
    RH --> RF
    RH -. "acknowledgement" .-> ACK["deployment tooling"]
    ER --> SC --> ST
    ST <--> SH
    SH -- "reflection" --> JS
    SH -- "REST (HTTP POST)" --> RS["Place Service<br/>REST endpoint, any language,<br/>any machine"]
    ST -- "queries" --> RF
    ST --> EP --> NEXT["next orchestration host"]
    ST -- "records events" --> DB
```

- **Receiving a token.** `EventReactor` listens on the operation's token socket. It
  decompresses each message (GZIP) and reassembles messages that were split into chunks.
- **Queueing.** `Scheduler` drops a token whose lifetime (`notAfter`) has passed, and reports it.
  At a full queue, admission refuses an arriving token unless the existing join-partner reserve
  permits it. A genuine full-buffer refusal can enter the common control path as the reserved
  return value `BUFFER_FULL`; an explicit compatible T_out guard may reroute it, otherwise the
  refusal is terminal. The refused token is not queued and does not invoke the Place Service.
  The queue
  is the T_in's buffer, shared by every version installed at the operation. Each version's rules
  carry the buffer its model sets on that T_in (`QueueLimit`). A version's buffer counts while it
  holds a lease on the operation: each of its tokens arriving there extends the lease to that
  token's `notAfter`, so the buffer lapses once every token of the version there has passed its
  lifetime, and the version's next token renews it. The active versions' declared buffers are
  added to give the shared queue capacity. The host's default (`maxQueue` in `loaderSettings.xml`)
  is a fallback only if no active version declares a positive buffer, not a minimum. A version with
  no declared buffer adds nothing to an explicit shared capacity. A reduction does not evict tokens
  already admitted; it constrains subsequent admissions. The existing join reserve allows a join
  to admit its missing partners up to twice the current capacity. Otherwise
  it orders the queue by token number, so lower versions are served first: the static priority
  between versions. A token that has just left a completed join is served ahead of the others at
  the next operation only, so a workflow that has synchronised is not held behind new arrivals.
- **T_in.** The orchestration thread buffers the token. At a join it holds the inputs, keyed by
  workflow and version, until every input named by the operation's canonical binding has
  arrived. A token leaves the queue when the orchestration thread takes it; a join input then
  waits in the T_in's join store, where the queue can still see its number, so a different token
  under that number is not admitted. When the join completes, its inputs go to the Place and its
  numbers stop counting as waiting before the T_out publishes, so a child that comes straight
  back is admitted.
- **P.** `ServiceHelper` calls the Place Service: the class the catalogue names, by Java
  reflection, or the deployment's REST endpoint through `RestAdapter`.
- **T_out.** `TransitionHandler` takes the transition's control role from the rules (edge,
  gateway, fork, join, terminate, signal) and asks the rule engine where the result goes. The answer names the
  next service and operation, its channel and port, and the guard value each route needs.
  `EventPublisher` sends the token on, compressed, and split into chunks if it is large.
- **Recording.** `PetriNetInstrumentationHelper` writes every event (GENERATED, BUFFERED,
  ENTER, EXIT, FORK, FORK_CONSUMED, JOIN_CONSUMED, TERMINATE, FAILED, BUFFER_FULL, REROUTED) to the host's own
  Derby database, on the host's own clock. A signal transition records TERMINATE; the
  process it launches starts with GENERATED. BUFFERED is timed when the token joined the operation's queue,
  and ENTER when the orchestration thread took it from the queue, so a token waiting in the queue is
  recorded as waiting at the T_in, and the analysis can check the queue's order.
- **Rules.** `RuleHandler` listens on the operation's rule socket; see below.

The rule engine is OO jDREW, evaluating RuleML: facts and Horn rules, queried by the host
for each token.

## From the drawing to installed rules

```mermaid
sequenceDiagram
    autonumber
    participant ED as Editor
    participant L as Launcher
    participant D as Event generator<br/>(RuleDeployer)
    participant H as Orchestration host Pn
    ED->>ED: Save process (JSON) and deployment
    ED->>L: Create Build and Run writes the launcher
    L->>L: GenerateDeploymentRules: where each service runs<br/>(activeService, boundChannel facts)
    L->>L: TopologyBindingGenerator: each operation's inputs and result<br/>(canonical bindings)
    L->>D: deploy version vNNN
    D->>D: compile one fragment per Place:<br/>control role, routes, guards, signals
    D->>H: rule message (fragment for Pn's operation)
    H->>H: write the fragment, rebuild Service.ruleml<br/>for that version and operation
    H-->>D: commitment (version, count)
    D->>D: wait until every host has committed
    D->>H: then fire vNNN's tokens
```

1. **Definitions.** The editor saves three things: the process
   (`ProcessDefinitionFolder/…/X.json`: Places, transitions, arcs, guards), the deployment
   (`ServiceDeploymentFolder`: which host target runs each service operation) and,
   separately, the infrastructure (`InfrastructureDefinitionFolder`: each host target's
   channel, address and base ports).
2. **Deployment facts.** `GenerateDeploymentRules` turns the deployment and machines into
   `RuleBase/Generated/InfrastructureDeployment.ruleml.xml`: facts such as
   `activeService(P2_Place, processToken, ip0, 4002)` and `boundChannel(ip0, 192.168.1.82)`.
   Every host holds them, so any host can find any other.
3. **Bindings.** `TopologyBindingGenerator` writes each service's canonical bindings
   (`ServiceAttributeBindings`): an operation's named inputs and returned attribute. Joins
   are ready when every named input has arrived.
4. **Fragments.** `RuleDeployer` compiles the process into one fragment per Place and sends
   each to its host as a rule message (XML: version, commitment count, target service and
   operation, and the fragment).
5. **Installation.** The host's `RuleHandler` saves the fragment under
   `RuleFolder.vNNN/<operation>/` and rebuilds that operation's `Service.ruleml`: the core
   rules (`RuleBase/CoreRuleBase.ruleml.xml`), the deployment facts, the service's canonical
   bindings and the fragment. Versions are kept in separate folders, so a new version never
   changes an old one.
6. **Commitment barrier.** The host replies with a commitment. `RuleDeployer` retries until
   every host the version uses has committed; only then are that version's tokens fired. A
   host also drops any token whose version it has not registered.

### What a fragment looks like

This is the fragment the loan process installs on P4, the underwriting Place (shown as one
fact per line):

```xml
<Atom><Rel>NodeType</Rel><Ind>GatewayNode</Ind></Atom>
<Atom><Rel>meetsCondition</Rel><Ind>P5_Place</Ind><Ind>processToken</Ind><Ind>GATEWAY_NODE</Ind><Ind>approved</Ind></Atom>
<Atom><Rel>meetsCondition</Rel><Ind>P5_Place</Ind><Ind>processToken</Ind><Ind>GATEWAY_NODE</Ind><Ind>conditional</Ind></Atom>
<Atom><Rel>meetsCondition</Rel><Ind>TERMINATE</Ind><Ind>TERMINATE</Ind><Ind>GATEWAY_NODE</Ind><Ind>declined</Ind></Atom>
<Atom><Rel>meetsCondition</Rel><Ind>SIGNAL</Ind><Ind>Signal_LoanAbandoned</Ind><Ind>GATEWAY_NODE</Ind><Ind>abandoned</Ind></Atom>
<Atom><Rel>signalLaunch</Rel><Ind>Signal_LoanAbandoned</Ind><Ind>Loan Abandoned</Ind><Ind>v002</Ind>
      <Ind>P2_Place</Ind><Ind>withdrawEnquiry</Ind><Ind>LOAN_ABANDONED</Ind><Ind>20000</Ind>
      <Ind>financial/Workflow/Loan_Compensation_Workflow</Ind></Atom>
```

Read it as: P4's T_out has the control role gateway (`NodeType` in the rules). "approved" and "conditional" go to P5's
`processToken`, "declined" ends the workflow, and "abandoned" ends it at the signal transition
"Loan Abandoned", which launches Loan Compensation (v002) at P2's `withdrawEnquiry`.

One rule in `CoreRuleBase.ruleml.xml` joins a fragment's `meetsCondition` facts to the
deployment facts. For each route, it gives the next service and operation, the channel
and port to send to, and the guard value. The host asks that one question after each
service call, and compares the guard values with the routing value the service returned.

## A token through an orchestration host

Once a version's rules are installed, admitted tokens follow the common execution path through
each orchestration host, whatever the Place Service does. The sequence below shows normal
admission and invocation; a buffer-full refusal uses the same framework functions with an
emulated invocation result, as described immediately afterwards:

```mermaid
sequenceDiagram
    autonumber
    participant PREV as Previous orchestration host(s)<br/>or event generator
    participant Q as EventReactor + Scheduler<br/>(host Pn)
    participant T as Orchestration thread<br/>(ServiceThread)
    participant S as Place Service<br/>(Java class in host,<br/>or REST endpoint)
    participant R as Local rules<br/>(Service.ruleml)
    participant DB as Local Derby database
    participant NEXT as Next orchestration host(s)
    Note over T,S: Logical Node: T_in → Place → T_out
    PREV->>Q: token (UDP, compressed)
    Q->>Q: drop if its lifetime has passed,<br/>else queue by token number (version priority)
    Q->>T: next token
    Note over T: T_in
    T->>T: buffer it. At a join, hold the inputs<br/>until every one named by the binding has arrived
    T-->>DB: record BUFFERED (timed at queueing), ENTER (timed at dequeue)
    Note over T,S: P
    T->>S: call the operation with its bound inputs
    S-->>T: result (returned attribute and decision value)
    Note over T,R: T_out
    T->>R: control role and routes for this decision value
    R-->>T: next service, operation, channel and port
    T-->>DB: record EXIT, FORK or TERMINATE
    T->>NEXT: token(s): one per route, none at a terminate
    Note over NEXT: the next logical Node repeats T_in → P → T_out
```

- **Queue (1–3).** Tokens arrive over UDP. The scheduler drops a token whose lifetime has passed and
  serves the rest lowest token number first, so an earlier version has priority over a later one.
  A token arriving straight from a completed join goes ahead of the rest at that hop.
- **T_in (4–5).** The orchestration thread buffers the token. At a join it holds the inputs until every
  input named by the operation's canonical binding has arrived for that workflow and version.
- **P (6–7).** The Place Service is called with the bound inputs and returns its result: the attribute it
  owns and, at a gateway, the decision value.
- **T_out (8–11).** The thread asks the host's own rule base, not a central engine, what the control role
  and routes are for that decision value, and sends the token on: one token per route at a fork, none at
  a terminate. Each step is recorded in the host's own database, on its own clock; the replay and the
  analysis are built from those records.

### Architectural invariant for infrastructure outcomes

An infrastructure outcome extends the vocabulary of Place return values, not
the routing architecture. The admission decision still belongs to T_in.
A refused arrival cannot occupy a queue slot, claim completed join inputs or
fabricate a business execution. In an independent per-token context, it must
use the same packet preparation, installed-version and canonical-binding
resolution, control dispatcher, guard interpretation and publication functions
as an admitted arrival. At the bound Place invocation boundary the host can
substitute a standard service result instead of calling the business code.
T_out evaluates that value by the same rules used for ordinary returns; it
does not select a route according to the origin of the result.

For the implemented single-alternate policy, explicit model guards and
token-carried unsuccessful-attempt memory constrain propagation; no
destination may be discovered or invented by the host. The original business
data, its input attribute name and token ownership are retained. The refused
Place has not produced its declared return attribute. The bound invocation
identifies the attribute actually available to publish through common publication.
The editor checks that admission-overflow arcs connect compatible single-input
bindings rather than silently converting data. No new binding language is introduced, and no new waiting queue or worker is
created for refused tokens. Observation must distinguish a refused admission,
a successful reroute, a failed business call and an actual Place execution.
Performance measurements must reflect real executions and must not count
a bypass as a service call.

This invariant is enforced on `main` and covered by the live dual-barber and host runtime
regressions. The currently active infrastructure-generated outcome is `BUFFER_FULL`.
`SERVICE_UNAVAILABLE`, `SERVICE_TIMEOUT` and `INVOCATION_FAILED` are reserved names with
classification support, not active recovery routes. General host recovery, automatic retries
and performance benchmarking remain outstanding.
See [infrastructure routing](docs/infrastructure-routing/README.md) and
[dual-barber acceptance](docs/dual-barber/README.md).

### Long-lived workflows: lifetime and compensation

RPSO treats a long-running workflow as a saga. Each Place commits its own work when it is
called. No lock or transaction spans hosts, and no coordinator decides a global commit.

- **The lifetime bounds it.** Every token carries `notAfter`, set from `token.expire`. A token
  whose lifetime has passed is dropped wherever it is waiting (in a T_in queue, at a join, or
  while being refused) and reported as failed: `expired: its lifetime (token.expire) ran out`.
  Expiry triggers no route and no compensation. It is the infrastructure's safety net, not a
  business outcome.
- **The model undoes work.** When a workflow must give up after its steps have had effects, the
  model says so: a gateway returns a value such as "abandoned", and that route ends at a signal
  transition that launches a compensation workflow. In the example above, Loan Abandoned launches
  Loan Compensation (v002) at P2's `withdrawEnquiry`. The run analysis checks the compensation
  balance: every effect opened is settled or undone exactly once.
- **Giving up is a business decision.** A model whose steps have side effects should give up
  through its own route, for example when a Place finds a step unavailable or overdue, before
  the token's lifetime runs out. Expiry then remains the exception.

If a workflow does expire, the steps it has already completed are not undone automatically.
Where the model pairs an effect with its undo, the compensation balance reports them as
"Left behind", so the gap is visible but not repaired.

A lifetime can be as long as the process needs: `notAfter` is an absolute time, and nothing in
the queueing or capacity rules limits it. For workflows that last days or weeks, the tokens
waiting at a host must survive a restart of that host. Today the T_in queue and the inputs
held at a join are kept in memory, so a restart loses them. The planned remedy is local to
each host: record a token in the host's own store when it is admitted, remove it when it is
handed to the Place or joined, and reload what remains on start-up. No central store is
involved, and neither the model nor the token format changes.

A workflow's history is obtained the same way performance data is collected. Each host records
its own Nodes' events in its own database as they happen: arrivals, firings, the value on each
outgoing arc, service calls, failures and expiries. After a run, a generated collector process
(`common/Collectors/Hosts_Collector`, run under v999) sends a token to each host's collector
service, which returns that host's records to the Monitor. The history process
(`common/Collectors/Workflow_History`) uses the same pattern for one workflow, during a run or
after it: a token asks each host's collector (`collectWorkflowHistory`) for its records about
that workflow and its fork children, and the Monitor (`writeWorkflowHistory`) assembles them in
time order, with how each token ended. A compensation workflow launched by a signal shares its
source's offset in another version (v001 1000800, v002 2000800) and is included by naming its
version: `ant -f <launcher> history -Dhistory.workflow=1000800 -Dhistory.versions=v001,v002`.
History is read-only: it reports and never routes. No central store holds workflow state; each
host keeps its own, and a token gathers it.

## A token on the wire

A token is an XML message. The business data travels as JSON inside it:

```xml
<payload>
  <header>
    <sequenceId>1000301</sequenceId>          <!-- token number: version, workflow and fork child -->
    <ruleBaseVersion>v001</ruleBaseVersion>   <!-- whose rules handle it -->
  </header>
  <service>
    <serviceName>P4_Place</serviceName>       <!-- where it is going -->
    <operation>processToken</operation>
  </service>
  <joinAttribute>
    <attributeName>creditCheckResults</attributeName>  <!-- which input of the operation it fills -->
    <attributeValue>{ "creditCheckResults": { ... } }</attributeValue>
    <notAfter>1793584871749</notAfter>        <!-- end of its lifetime -->
  </joinAttribute>
  <monitorData>...</monitorData>              <!-- timings for observation only -->
</payload>
```

A token's number tells the host its version and its workflow. Version v001 numbers
from 1,000,000 and v002 from 2,000,000. Workflows are numbered 100 apart, so a version holds
10,000 workflows in a run: 1000300 is the fourth workflow of v001, and 1000301 and 1000302 are the
children of its fork. A join waits for the children of one workflow in one version.

The header also carries execution metadata such as token ownership and optional
`routingMemory`. The latter records unsuccessful logical Place/operation attempts in the
current recovery episode and the last infrastructure outcome. It is cleared after a successful
business invocation; neither business code nor a token carries the installed rules.

### What a Place can see: no shared workflow context

The business data a token carries is the result of the Place it has just left. Each Place's
result replaces the token's value; earlier results are not accumulated on the token. There is
no shared workflow context either: no store from which a later Place can read what an earlier
Place produced, and no central engine holding one. **A Place sees only what arrives on its
arcs.**

To use earlier data later, feed it forward: a T_out with the fork role sends a copy of the
token down a side arc to a T_in with the join role further on. That join waits until the
complementary data, the main path's token, has also arrived, and then hands the Place both
inputs together.

```mermaid
flowchart LR
    P1(("P1")) --> F["T_out<br/>role: fork"]
    F --> P2(("P2")) --> J["T_in<br/>role: join"]
    F -- "fed forward" --> J
    J --> P3(("P3"))
```

Here P3 receives P1's result and P2's result. `Extra_Fork_Child_Workflow` in
`btsn.common/ProcessDefinitionFolder/petrinet/Workflow` has this shape. A merge is
different: it passes on whichever token arrives and combines nothing. In the healthcare
model, Treatment's T_in is a merge, so Treatment receives either Triage's result (simple
cases, sent straight on by Triage's gateway) or Diagnosis's result, each as a token of its
own; the two are never combined.

Every data dependency is therefore an arc in the model. It can be seen in the drawing,
followed in a replay, and checked, and the hosts share no state: this is what lets a
process run with no central engine.

## A run, phase by phase

`process-runtime.xml` runs every launcher, whether written by hand or by the editor:

| Step | What happens |
|---|---|
| Prepare | Copy the definitions into the launcher's own folder (`btsn.services/target/launchers/<launcher>/btsn.common`), generate the deployment facts and bindings, build the host and service packages |
| Start | Start each host listed in `hosts=` in its own folder (`…/<launcher>/Pn`, with its own rules and database) and Monitor. Hosts for other machines are started there from their packages |
| Phase 1: initialise | Each host's initialisation Place (`Pn_InitializationService`) clears its database. This is itself a small process, version v999 |
| Phase 2: run | Deploy each generator's version behind the commitment barrier, then fire all generators together. A process started by a signal transition is deployed but fires nothing itself |
| Drain | Wait until nothing has moved for a few seconds, or until every token's lifetime has run out |
| Phase 3: collect | Each host's collection Place (`Pn_CollectorService`) sends its records to Monitor (again a v999 process). The run waits until Monitor has a receipt from every host for every version |
| Analyse | `PetriNetAnalyzer` reconstructs each workflow from the records. The editor's Run window runs it when a run finishes (through the launcher's `analyse` target) and replays the report |

An Event Generator can issue independent arrivals into one Place, set an initial marking
once, or (when explicitly configured for Random arrivals) choose one of several ordinary
T_in destinations uniformly for each independent root. The editor persists that choice;
Build and Run passes the deployed operation identities to the existing generator, which
resolves their addresses before firing. It does not create a fork, a load-aware dispatcher
or a second version. Existing initial markings are unchanged.

Initialisation and collection are processes like any other: they are drawn, deployed and
run on the same hosts. Monitor sits outside the business process: no business token
passes through it.

## Observation

- **Recorded where it happens.** Each host writes its own events to its own database.
  Nothing is sent to Monitor while the process runs.
- **Gathered afterwards.** The collectors send the records to Monitor, which merges them
  into its own database (tables such as `CONSOLIDATED_TRANSITION_FIRINGS` and
  `CONSOLIDATED_MARKING_EVOLUTION`).
- **Reconstructed, not assumed.** `PetriNetAnalyzer` rebuilds each workflow per version:
  its root, its fork children, which child continued after each join, and how it ended.
  Only then does it count completions or measure times. A BUFFER_FULL admission and its
  REROUTED publication are separate observations, not a fabricated Place ENTER or EXIT.
  The Monitor analysis supports these events; their dedicated visual replay is still pending.
- **Clocks.** Each host stamps events with its own clock. The analysis bounds the
  differences between machines from causal order (a token cannot arrive before it was
  sent), and the replay and cross-machine timings use those bounds.

## Ports

Each **host target** (`Pn`, called *node* in the infrastructure configuration) has
a channel (`ip0`, `ip1`, …, each bound to a machine's address) and base ports,
one per operation slot. From these:

| Socket | Port | Example: P2 on `ip0`, base port 4002 |
|---|---|---|
| Tokens for an operation | 10000 + 1000 × channel number + base port | 14002 |
| Rules for an operation | 20000 + 1000 × channel number + base port | 24002 |
| Commitments, received by the deployment tooling | 35000 + version number | 35001 for v001 |
| Shutdown, per host | 39000 + version number | 39001 |

All messages are UDP datagrams. Tokens are compressed, and one too large for a datagram is
split into chunks and reassembled on arrival. There is no retransmission: a lost message is reported
by the analysis as an incomplete workflow, not repaired.

## Where to go next

- [Tutorial.md](Tutorial.md): draw, run and replay a first process.
- [Reference.md](Reference.md): every editor step, launcher and analysis tool in detail.
- [ServiceTutorial.md](ServiceTutorial.md): write a service in Java or behind a REST endpoint.
