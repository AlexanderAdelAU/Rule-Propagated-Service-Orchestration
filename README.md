# Rule-Propagated Service Orchestration (RPSO)

[![DOI](https://zenodo.org/badge/DOI/10.5281/zenodo.24463351.svg)](https://doi.org/10.5281/zenodo.24463351)

Rule-Propagated Service Orchestration (RPSO) is a decentralised orchestration architecture in which coordination rules, derived from a Petri-net-based process model, are propagated to distributed hosts that execute the process with no central engine.

**RPSO uses Petri net concepts to orchestrate ordinary callable services as a formally defined, distributed system. The services keep their code unchanged, and RPSO's hosts can all run on one machine or be spread across a network, calling services that are local or remote.**

RPSO is an orchestration infrastructure. You draw a process, and generic hosts carry it out across machines and organisations with no central engine. Inside RPSO the workflow moves as tokens: each token carries the data the next Node needs, and the host that has just run a Node decides, by the rules installed from your model, which Node comes next and sends the token straight to the host running it. Rules are never carried in tokens: deploying a process installs its rules on each host before its first token is sent, and a token carries business data, its version and execution metadata, never rules. A Place reaches a service through an adapter, which turns the arriving token into the call and the service's answer back into a result and a route. So any service, new or existing, is called as it is, where it already runs: a REST endpoint or a method of a Java class.

**Hosts and Nodes**

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="images/rpso-node-dark.svg">
  <img src="images/rpso-node.svg" alt="One Node, as it runs. Inside an RPSO host, tokens arrive at T_in from earlier Nodes; T_in admits and queues them. The Place calls its service: a Java method inside the RPSO host, or a REST endpoint on a Service Host that has no RPSO software. T_out decides where the token goes next and sends it to one or several next Nodes' hosts.">
</picture>

*One Node, as it runs. T_in can take tokens from several Nodes, T_out can send to one or several next Nodes, and the Place calls either kind of service, unchanged.*

- **Node**: a logical step of the process, T_in → Place → T_out. Its behaviour comes from the model and is installed on a host as rules and bindings. It is not a program.
- **Host target** (`P1`, `P2`, …): where a Node is deployed. The infrastructure definition gives each target its address and ports.
- **RPSO host** (the *orchestration host* of [Architecture.md](Architecture.md#terms); *host* for short): the program that runs as a host target. It is the generic orchestration runtime, running on a physical or virtual machine independently of any particular process. Every host runs the same software, with no process-specific code, and receives only its own Nodes' rules, never the whole process.
- **Place Service**: the existing business service a Place calls, a REST endpoint or a Java method. It stays unchanged and needs no knowledge of RPSO or the process. A Java method runs inside the RPSO host. A REST service runs on its own **Service Host**, anywhere, which needs no RPSO software at all.
- **Machine**: any computer. One machine can run several RPSO hosts (the tutorials run six on one), and one host can run Nodes from several processes and versions.

How the model, its deployment and the running hosts fit together is drawn in [Architecture.md](Architecture.md#terms).

<a id="how-rpso-compares"></a>**How RPSO compares**

| | Central orchestration | Event-driven choreography | RPSO |
|---|---|---|---|
| **Where the control logic lives** | In the engine, which directs each step | Spread through the services, each reacting to events | In the Petri-net model. Deploying it installs each Node's rules on that Node's host once, before any token is sent. **Tokens carry data, a version label and execution metadata, never rules.** |
| **Network path** | Service ↔ engine ↔ service | Service → event broker → service | Host → host directly, with no engine or broker in the path |
| **Where you see the workflow** | The engine's state | Pieced together from events | The model is the definition. Every host records what it did, and Monitor collects the records afterwards for analysis and replay on the model. |
| **What services know** | They are called by the engine | The events they publish and consume | Nothing new: services stay unchanged and never see rules. The host applies the rules, and an adapter makes the call. |
| **New versions** | Handled by the engine | Handled service by service | Several versions' rules sit side by side on each host, and a token's version selects which apply. A new version's rules are installed and confirmed by every host before its first token is sent, so tokens already running finish on their own version. |

The smallest proof is a process with one step. Say an online store relies on a remote Payment Service. Bind its existing REST endpoint to a **Place** in a Petri-net-based model and connect the transitions that govern it. RPSO then orchestrates every payment through that Place: it makes the call, routes on the service's own answer and records what happened, without changing any of your existing code. That one step is already enough to see what happens when order volumes rise, calls become slow or the service fails.

Nothing changes as the process grows. Add Places for inventory and order handling and the same hosts run the whole checkout; put those Places on other machines, or in other organisations, and they run it as a distributed process ([From one service to distributed workflows](#from-one-service-to-distributed-workflows)).

## See RPSO in action

Explore recorded executions of Petri-net workflows across distributed hosts. Watch tokens propagate through the process model, observe concurrency, routing, synchronisation and service execution — all directly in your browser.

**These are recorded executions of running systems, not simulations.**

**[▶ Browse interactive execution examples](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/examples.html)**

*Getting started · Petri net patterns · Claims and inventory · Credit and lending · Healthcare*

> **Just want to run RPSO without reading all this first?** [Download the Windows release package](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/releases/download/v0.1.5/RPSO-v0.1.5-Windows.zip), extract the ZIP, and double-click `START_RPSO.bat`. The [release page](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/releases/tag/v0.1.5) has a short, five-step first-run tutorial. (Windows with JDK 17 or 21 recommended.)

## Start with one service

A minimal experiment needs an event generator, a Place bound to the remote service, its incoming and outgoing transitions, and an outcome. **You implement none of these: they are part of RPSO, drawn in the editor and run by its hosts.** All you provide is the address of your service (its endpoint) and, if the service has its own API, a short description of how to call it. The editor can fill in that description from the API's published definition, and lets you try one call before you run anything.

**[Quick step-through: run this small test yourself](guides/run-the-payment-test.md)**, without drawing or typing anything.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="images/rpso-first-use-dark.svg">
  <img src="images/rpso-first-use.svg" alt="Start with one service. Inside an RPSO test workflow, the PAYMENTS event generator sends tokens to a logical Node executed by a generic RPSO orchestration host: T_in, the Payment place and T_out, which routes each payment to Paid or Declined. The Payment place calls the existing remote Payment Service, unchanged, by REST request and response. The host records the execution, which Monitor gathers for analysis: timings, queue waits and replay.">
</picture>

*The **Payment Place is logical**, not the Payment Service itself. A generic RPSO orchestration host executes the whole Node (**T_in → Place → T_out**): it calls the unchanged service over REST, hands the response to T_out and records the run for analysis and replay. The host can run on your machine or next to the service on another one ([Run on several machines](Reference.md#7-run-on-several-machines)).*

1. **Bind the service.** Describe the existing REST operation and its inputs and result; no change to the service's business logic is required. [Follow one payment](ServiceTutorial.md#follow-one-payment-what-a-service-receives-and-returns) shows exactly what a service receives and returns.
2. **Exercise it.** Generate tokens at a chosen rate and timing: steady traffic, bursts or a long soak. To see failures, point the Place at a test copy of the service that you can slow down or make fail, and set how long the Place waits for an answer.
3. **Observe it.** Inspect service times, queue waits, routing and token flow; replay the recorded run against the same model.

**See it run.** The animation replays a recorded run of the workflow in the diagram above: a mock payment service on Vercel receives steady payments, then a burst of twelve.

![A recorded run replayed on the model: tokens leave the PAYMENTS event generator, queue at T_in during the burst, pass through the Payment place and end at Paid or Declined.](images/remote-payment-test.gif)

30 payments: 24 paid and 3 declined, each routed on the service's own answer; 3 failed at the Place with the reason recorded (two HTTP 503s, one answer slower than 2.5 s). The burst queued for up to 10.8 s; steady traffic hardly queued.
[▶ Watch the recorded run](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/?model=../../btsn.common/ProcessDefinitionFolder/payments/Workflow/Remote_Payment_Test.json&run=../../btsn.common/AnalysisFolder/Payments/Analysis_Remote_Payment_Test.txt) · [Run it yourself](guides/run-the-payment-test.md)

This is a measured test of a running service, not a replacement for dedicated load or fault-injection tools. RPSO provides the executable workflow, token schedules, execution records and replay; realistic workloads and failure conditions still need to be configured for each experiment. The same approach can expand to a complete checkout process with inventory, payment and order handling.

## From one service to distributed workflows

The payment test is a starting point. Add more Places and RPSO can coordinate a larger workflow without a central engine:

- **BPMN-style control flow.** Gateways route on a service's own answer, forks run branches in parallel and joins wait for all of them, merges take whichever path arrives, and a signal can start a compensation process that undoes earlier work.
- **Model-defined redundancy.** A full T_in buffer can produce the infrastructure return value `BUFFER_FULL`. The host applies the same T_out rules as for a business-service return, and sends the original token to an alternate Place only if an explicit guard in the process model permits it. No central coordinator or changes to the business service are needed.
- **Several versions at once.** Different versions of a process run on the same hosts at the same time, each deployed and measured separately. Where they share a service, the lower-numbered version takes priority ([Priority at a shared service](ServiceTutorial.md#priority-at-a-shared-service)).
- **Changes on the fly.** A new version of a process can be published to hosts that are already running. No host restarts, and tokens already in flight finish under the version they started with ([Change a running process](Reference.md#8-change-a-running-process)).
- **Process-driven infrastructure.** Everything RPSO does is a process, with no custom glue code. Host initialisation and record collection are themselves Petri-net processes (administrative version `v999`), deployed on the same hosts as the business workflow, and compensation and service-data requests are processes too ([A run, phase by phase](Architecture.md#a-run-phase-by-phase)).
- **Across machines and organisations.** The steps can run on different machines, or in different organisations that each run their own RPSO hosts, as in the [stroke code](StrokeCode.md), which spans an ambulance service, two hospitals and shared imaging and pathology providers.
- **Measured and replayed.** However large the process grows, every run can be measured and replayed against the same model.

[Where RPSO fits](#where-rpso-fits) compares it with workflow engines, service meshes and load-testing tools.

### Model-defined redundancy in action

Consider two barbers, each an independent Node (T_in → Place → T_out) with its own buffer and the same ordinary haircut service. The Event Generator can select either barber at random for each independent customer. If a barber's buffer is full, its host emulates a Place return of `BUFFER_FULL`; the installed T_out rules decide whether the original customer goes to the other barber. A refused Place is not called. The token remembers unsuccessful attempts so it cannot circulate indefinitely between full buffers.

**[▶ Watch Dual Sleeping Barber — recorded live execution](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/?model=../../btsn.common/ProcessDefinitionFolder/petrinet/Workflow/Dual_Sleeping_Barber.json&run=../../btsn.common/AnalysisFolder/PetriNet/Analysis_Dual_Sleeping_Barber.txt)** · [Run it yourself](docs/dual-barber/README.md)

In the [live dual-barber acceptance experiment](docs/dual-barber/README.md), both barbers received 11 initial customers, nine haircuts completed, 13 customers exhausted their alternatives and every one of the 22 tokens was accounted for. Both queues stayed within their configured capacity of three waiting tokens, and structural and temporal analysis passed. The controlled no-rule experiment confirmed that removing the guard removes the alternate route.

**Redundancy is a property of the process model, not autonomous host behaviour.** The implementation currently handles buffer-full admission refusals, not general service or host failures. The [infrastructure routing design](docs/infrastructure-routing/README.md) explains the limits and the common processing path.

## How RPSO works

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="images/rpso-at-a-glance-dark.svg">
  <img src="images/rpso-at-a-glance.svg" alt="RPSO at a glance, as a hierarchy. RPSO: Petri-net process models, executed across distributed hosts with no central engine. Process design: editor, deploy, build. Runtime orchestration: the Node (T_in, Place, T_out), executed by whichever RPSO host it is deployed to; any Node can run on any host, and tokens travel directly from host to host; BPMN-style control, versions and priority, changes on the fly, everything a process. Analysis and insights: records from every host, timings, replay of a recorded run. Service integration at the places: Java classes, REST, existing services unchanged, business functions. Data: process definitions, catalogues, rules installed on each host, execution records gathered by Monitor. Deployment: local run, host packages, remote hosts.">
</picture>

The diagram above separates process design, runtime orchestration and analysis, with service integration, data and deployment beneath. At its centre is a logical **Node (T_in → Place → T_out)**. T_in collects the required inputs, the Place is bound to a business service operation, and T_out propagates the result.

Each logical Node is assigned to a host target. A generic [orchestration host](Architecture.md#terms) uses installed rules and canonical bindings to execute the Node and invoke its bound Place Service. Tokens travel directly between hosts, so no central orchestration engine directs each step.

RPSO defines its transitions: each is given an explicit control role, and together they provide sequencing, guarded routing, concurrency, forks, joins and synchronisation without requiring business services to implement that coordination. Java services can run in-process within their orchestration host; a REST service can run anywhere its endpoint is reachable, in any language.

How does a drawing become a running system? In this four-Node example, each Node is deployed to its own host target, run by a separate orchestration host:

![A four-place Petri-net model on the left, where P1 forks to P2 and P3 before joining at P4, is deployed as local rules to four separate hosts on the right. Each host carries out T_in, invokes the bound Place Service and handles T_out. Tokens travel directly between hosts; Monitor collects their records afterward for Petri-net analysis.](images/rpso-overview.svg)

*Draw the net, deploy its rules and run it across hosts. A Place can be bound to anything from a Boolean function to a credit check or a clinical service.*

[▶ Watch a recorded run of this process](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/?model=../../btsn.common/ProcessDefinitionFolder/petrinet/Workflow/P1_P2_P3_P4_Fork_Join_Workflow.json&run=../../btsn.common/AnalysisFolder/PetriNet/Analysis_P1_P2_P3_P4_Fork_Join_Workflow.txt)

**The process drawn in the editor is the definition of the system that executes**, not merely a diagram or a simulation. Its live execution can be recorded, measured, analysed and replayed on the same Petri-net model. The same machinery applies to a single payment check, a loan application or a distributed emergency-department workflow.

![An emergency-department process in the editor: patient arrivals pass Triage, whose gateway sends them to Laboratory, Cardiology and Radiology, which join at Diagnosis before Treatment. A triage canary and federated radiology requests from another hospital also enter the process. Places are deployed to host targets P1 to P6; dashed lines show network connections.](images/emergency-department-concurrent.png)

**Reading the diagram**
- **Circles** represent Places: the logical processing steps, each bound to a service (Triage, Laboratory, …).
- **P1–P6 badges** are host targets: where each logical Node (T_in → Place → T_out) is deployed. A generic orchestration host runs as each one and executes the Node's behaviour.
- **Bars** on either side of a Place represent its T_in and T_out transition behaviour. T_in (grey) gathers inputs; T_out (yellow) propagates results. The deployed host carries out both using installed rules.
- **Letters** on the bars identify their control roles: **E** edge, **G** gateway (routes by the service's decision), **J** join (waits for every input), **M** merge (takes either input), **T** terminate, and ***S*** Signal (e.g. kick off a Compensation process).
- **View → Transitions as Bars** switches the editor to classic Petri-net notation: thin dark bars, with each role written out beneath them (for example *T_in · Join* and *Buffer = 10*), and green bars for event generators. It changes only how the model is drawn, and the editor remembers the choice.
- **EG** is an event generator, which starts the tokens for one process version.
- **Guarded arcs** leave a gateway. A route is taken when the service's decision matches the arc's guard. Laboratory, Cardiology and Radiology share the guard STANDARD_WORKFLOW, so all three receive the work-up request; DIRECT_TO_TREATMENT selects the direct route. Labels v001–v003 show which versions use an arc.
- **Dashed arcs** indicate network connections between hosts; a **2** on an arc marks a Place with two operations.

*This example shows three versions of an emergency-department process running concurrently on six hosts: the full patient workflow (v003), a triage canary (v002) and federated radiology requests from another hospital (v001). Each is deployed and measured separately. [Browse more examples by category](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/examples.html).*

[▶ Watch a recorded run of this process](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/?model=../../btsn.common/ProcessDefinitionFolder/healthcare/Workflow/Emergency_Department_With_Federated_Radiology.json&run=../../btsn.common/AnalysisFolder/Healthcare/Emergency_Department_With_Federated_Radiology.txt)

**A federated example.** [A stroke code across four organisations](StrokeCode.md): an ambulance, a receiving hospital, a stroke centre and shared imaging and pathology providers, on twelve hosts with no central engine. It was recorded across two machines, with the stroke centre's host on its own machine. A compensation process undoes the stroke centre's booking when it isn't needed, and stroke codes overtake routine patients at the shared providers.
[▶ Watch it](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/?model=../../btsn.common/ProcessDefinitionFolder/healthcare/Workflow/Stroke_Code_With_Emergency_Department.json&run=../../btsn.common/AnalysisFolder/Healthcare/Stroke_Code_With_Emergency_Department.txt)

During execution, each host records events that can later be analysed for queue
waits, service times, join waits and end-to-end workflow time. The recorded run
can then be replayed against the model. These are measurements, not guarantees
of meeting hard real-time deadlines.

## Where RPSO fits

RPSO is a research and design platform. It does not replace production workflow engines, service meshes or load-testing tools; it sits beside them and answers a different question: *what does this process do when it runs, step by step, across the machines and organisations that take part?*

| Tools | What they do | How RPSO differs |
|---|---|---|
| **Workflow engines** (Temporal, AWS Step Functions, Camunda) | Run long-lived processes reliably; a central engine or cluster keeps each process's state | No central engine: each Node's host decides locally from its installed rules, and tokens travel directly between hosts. Each organisation can run its own hosts without sharing an engine, as in the [stroke code](StrokeCode.md) |
| **Service meshes** (Istio, Linkerd, Envoy) | Manage traffic between services: routing, retries, encryption, telemetry | Works at the level of the process, not the network: forks, joins, priorities and routing on a service's own decision |
| **Load and chaos tools** (k6, Locust, JMeter, Chaos Mesh) | Generate heavy traffic and inject faults | Sends scheduled traffic *through the process*, so a slow or failing service is seen in its effect on the rest of the workflow |
| **Tracing** (OpenTelemetry, APM tools) | Record each call as it crosses services | Records each token against the Petri-net model, so a run can be replayed on the diagram and analysed for queue order, join waits and capacity |

They work together: the same service can sit behind a mesh, take raw load from k6, and be tested in the context of its process with RPSO.

For how RPSO compares with central orchestration and event-driven choreography, see [How RPSO compares](#how-rpso-compares) at the top.

RPSO already works with current practice:

- **Services in any language, hosted anywhere**, called over REST; the supplied examples include functions hosted on Vercel.
- **Regression suites** run in GitHub Actions on every change.
- **Recorded runs replay in the browser**, on [the examples page](https://alexanderadelau.github.io/Rule-Propagated-Service-Orchestration/docs/replay/examples.html).

## Questions people ask

<details>
<summary><b>Do tokens carry the rules?</b></summary>

No. Tokens carry data, a version label and execution metadata, never rules. Deploying a process compiles its Petri-net model into rules, one share per Node, and installs each share on the host that runs that Node, once, before the first token is sent. Each host keeps several versions' rules side by side; when a token arrives, its version label selects which of the host's installed rules apply. Services never see rules either: the host applies them, and an adapter calls the service unchanged ([A token through an orchestration host](Architecture.md#a-token-through-an-orchestration-host)).
</details>

<details>
<summary><b>Where is the engine?</b></summary>

There is no central engine, but the orchestration is still there: it is distributed. Deploying a process installs each Node's rules on the host that runs it. When a token arrives, that host checks its own rules to decide what the token needs, which service to call and where to send the result, and then sends the token straight to the next host. Monitor collects each host's records after the run; it takes no part while the process runs ([A token through an orchestration host](Architecture.md#a-token-through-an-orchestration-host)).
</details>

<details>
<summary><b>How does this relate to BPMN?</b></summary>

RPSO borrows BPMN's control ideas and expresses them as control roles on Petri-net transitions: an exclusive or inclusive gateway becomes a **G** transition that routes on the service's answer, taking every arc whose guard matches (arcs that share a guard run in parallel), a parallel gateway becomes a fork with a **J** join, a merge that takes whichever path arrives becomes **M**, an end event becomes **T**, and a signal that starts a compensation process becomes ***S***. The underlying Petri-net semantics give each of these an exact meaning, which is what lets a recorded run be checked and replayed against the model. One difference from a plain Petri net: there, choice is a conflict, with several transitions competing for one token and no telling which fires; RPSO has no such conflict, because each token is addressed to its next service and a gateway's route is chosen by the return value, whether produced by the service or emulated by the infrastructure. RPSO does not read or write BPMN files; processes are drawn in its own editor.
</details>

<details>
<summary><b>How do several versions run side by side?</b></summary>

Each version has its own event generator, its own rules and its own records, so you can deploy, run and measure each version separately on the same hosts. Where versions share a Place, the Place takes the lower version first from its queue. In the [priority test](ServiceTutorial.md#priority-at-a-shared-service), in-store payments (v001) waited 0.6 s on average while a burst of online payments (v002) waited 13.7 s. In-store went first all 135 times both were queued together. Publishing a new version doesn't disturb tokens already moving: they finish under the version they started with ([Change a running process](Reference.md#8-change-a-running-process)).
</details>

<details>
<summary><b>What happens when a service or a host fails?</b></summary>

On current `main`, a full buffer is a model-routable admission outcome: `BUFFER_FULL`. An explicit T_out guard may send the original token to a compatible alternate Place without calling the refused service. Without that guard, or when alternatives are exhausted, the refusal is terminal. The Monitor distinguishes a refused admission and reroute from a failed business call.

A service error, unreachable endpoint or expiry of the configured **Wait up to** time still stops the token and records the reason; automatic recovery from these invocation failures is not implemented. A token that outlives its lifetime is reported as expired. Messages between hosts are UDP with no retransmission, so a stopped host can leave workflows incomplete. RPSO does not provide automatic retry, general host failover or automatic compensation. Visual replay of the new refusal/reroute events and performance benchmarking are follow-up work.
</details>

<details>
<summary><b>Can a step be a person or an AI agent?</b></summary>

A Place calls a service, so a step can be anything that sits behind a service, including a model that makes the decision. Even then, the process model fixes where the token can go next: the agent picks one of the routes drawn from its gateway and can't add new ones. A person is harder. The Place waits for its service's answer, and the token must finish within its lifetime, so RPSO suits steps that answer within seconds or minutes, not approvals that take days. It has no task list or inbox for people.
</details>

<details>
<summary><b>Is it ready for production?</b></summary>

No. RPSO is for research and design: modelling a process, running it across real machines and services, and measuring what happens. Tokens are held in memory by the running hosts and sent without retransmission, which suits experiments but not work that must survive a restart. The point is to understand a process before, and beside, the engine that will run it in production ([Where RPSO fits](#where-rpso-fits)).
</details>

## From an idea to a measured run

Start by drawing a process in the editor, binding services to its Places,
running it on orchestration hosts and replaying the recorded execution on the
same model. [Tutorial.md](Tutorial.md) walks through three examples, each building on the one before:

1. [**A standard service**](Tutorial.md#example-1-a-standard-service) that returns true or false: one Place, a loop and ten tokens.
2. [**A claims process**](Tutorial.md#example-2-a-claims-process-with-a-remote-service) that calls a remote service over REST.
3. [**A new host target**](Tutorial.md#example-3-add-a-host-target): add P7 and move Example 1 onto it.

Two guides stand on their own, each complete from starting the editor:

- [**Test your own remote service**](guides/test-your-remote-service.md): build the payment test above in the editor, then point it at your own service.
- [**Connect an existing REST API**](guides/connect-an-existing-rest-api.md): call an API that was not written for RPSO, such as a card-payments API, as it is.

The business services do not have to exist before you start modelling. Name them
as you draw: the editor can generate starting Java code, allowing you to run the
process and replace the starting implementations with real business logic one
service at a time.

## What you need

- A JDK, version 15 or later (tested with 21).
- Apache Ant 1.10.2 or later. It comes with Eclipse, and the editor finds it there.
- The repository and its supplied runtime libraries; **NO** Maven or Python is needed. To use the editor in Eclipse, import the projects (**File → Import → Existing Projects into Workspace**). Eclipse is optional: you can also start the editor with `ant -f btsn.workflowEditor/build.xml clean jar run` and run launchers from the command line.

Then start with [Tutorial.md](Tutorial.md).

## Learn more

For detailed instructions and technical background, see [Reference.md](Reference.md).

**Using the editor**

- [The editor, step by step](Reference.md#the-editor-step-by-step)
- [Adding services while designing](Reference.md#adding-services-while-designing): catalogues, starting code and what Validate checks
- [Each step in detail](Reference.md#each-step-in-detail): design, deploy, Build and Run, results, several machines, changing a running process
- [Writing a service](ServiceTutorial.md), in Java or behind a REST endpoint in any language

**Running and observing**

- [Quick start: run, observe and replay](Reference.md#quick-start-run-observe-and-replay), from the editor or the command line
- [Run an example](Reference.md#run-an-example): every supplied launcher
- [Observe and interpret a run](Reference.md#observe-and-interpret-a-run)

**How RPSO works**

- [Model-defined infrastructure routing](docs/infrastructure-routing/README.md) and [live dual-barber acceptance](docs/dual-barber/README.md)
- [How RPSO is implemented](Architecture.md): terminology, runtime programs, hosts, rule deployment, token execution, run phases and network ports
- [Inside each host](Reference.md#inside-each-host)
- [From the architecture pattern to a running service](Reference.md#from-the-architecture-pattern-to-a-running-service): from one Place to six, and the financial and healthcare workflows
- [Architecture: coordination and business meaning](Reference.md#architecture-coordination-and-business-meaning)
- [Rule deployment and token execution](Reference.md#rule-deployment-and-token-execution)
- [Execution examples](Reference.md#execution-examples), including the [concurrent healthcare run](Reference.md#concurrent-healthcare-execution) pictured above
- [Stroke code](StrokeCode.md): a federated process across four organisations, with a compensation process and priority at shared providers

**The repository**

- [Project layout and build support](Reference.md#project-layout-and-build-support)
- [Repository artefacts](Reference.md#repository-artefacts)

## License

The licensing terms for the software and accompanying documentation follow.

**Copyright (c) 2025 Alexander Cameron**

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to use, copy, modify, merge, and distribute the Software for non-commercial purposes, subject to the following conditions: the above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

**Commons Clause Restriction:** The grant of rights under this license does not include the right to Sell the Software. "Sell" means providing the Software, or any derivative work, to third parties for a fee or other consideration, or offering a product or service whose value derives substantially from the Software's functionality. For commercial licensing enquiries, contact the author through [GitHub](https://github.com/AlexanderAdelAU).

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED.

## Author

Alexander Cameron
