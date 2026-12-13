# RPSO v0.1.3 — Windows Distribution

Rule-Propagated Service Orchestration (RPSO) is a decentralised orchestration architecture in which coordination rules, derived from a Petri-net-based process model, are propagated to distributed hosts that execute the process with no central engine.

## Getting started on Windows

1. Download **RPSO-v0.1.3-Windows.zip** from **Assets** below and extract the entire ZIP into a writable folder.
2. Double-click **`START_RPSO.bat`** in the extracted folder. The **RPSO Process Editor** opens.
3. Select **File → Open → Process Definition...**. The file picker starts in the ProcessDefinitionFolder, so simply choose **`petrinet → Workflow → P1_Tutorial_Workflow.json`**.
4. Choose **Run on hosts**, leave **Machines** set to **SingleHost**, and click **Run**. The tutorial runs on this computer (`127.0.0.1`), so you don't need to enter an IP address.
5. When the run finishes, select **Replay the recorded run** to see what happened.

**Requirement:** Windows with a Java Development Kit (JDK 17 or 21 recommended).

If you see an **Ant folder** field in the Run window, leave it blank.

## What's new since v0.1.2

### Faster hosts
- Each operation parses its rule base once per version, instead of for every token, and remembers the answers to its rule queries. Both used to cost about 10 ms each, several times per token at every place.
- On the same machine, the Dining Philosophers ring ran 303 service executions in a 20-second token lifetime, against 39–44 before; the time a token spends at each place fell from about 300–380 ms to about 45 ms.
- The recorded runs published with the examples and the figures quoted in the documentation were made with the earlier runtime.

### Runtime fixes
- Operations on the same host no longer share per-token state (payloads, routing conditions, join inputs).
- The completed-join priority now applies to the hop after a join only, not to every later hop.
- A token's payload no longer grows by one element at every hop.
- A fork at a place that is not a join numbers its children from the token that entered, keeping the held-number scheme.
- Large payloads are split for transfer without cutting multi-byte characters.
- A packet a place cannot read is dropped and reported, and can no longer stop the place receiving tokens.
- At a full queue, a token is still admitted when part of its workflow's join is already waiting there.

### Rule installation
- Rule messages of any size up to one UDP datagram are received in full; the deployer refuses larger ones with a clear error.
- A version is registered on a host before the host confirms it to the deployer.
- Rule messages whose service, operation or version names could leave the rule folder are refused, and a rule folder that cannot be created no longer stops the host.

### Documentation
- RPSO is defined in one sentence across the README, the site and the archive record.
- The documentation explains how RPSO's transitions differ from a plain Petri net's, and describes the gateway, queue and priority behaviour as the runtime implements it.

## What's included

RPSO Process Editor, orchestration hosts, Monitor, example workflows and launchers, and the project sources. For a more detailed walkthrough and other examples, see `README-FIRST.md` in the extracted folder.

Advanced multi-host runs require an explicitly selected and configured infrastructure. Business services hosted on Vercel remain remote.

**Please note:** RPSO v0.1.3 is experimental research and design software, not a production workflow engine. Use test services and test data only.
