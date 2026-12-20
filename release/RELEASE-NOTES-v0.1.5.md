# RPSO v0.1.5 — Windows Distribution

Rule-Propagated Service Orchestration (RPSO) is a decentralised orchestration architecture in which coordination rules, derived from a Petri-net-based process model, are propagated to distributed hosts that execute the process with no central engine.

## Getting started on Windows

1. Download **RPSO-v0.1.5-Windows.zip** from **Assets** below and extract the entire ZIP into a writable folder.
2. Double-click **`START_RPSO.bat`** in the extracted folder. The **RPSO Process Editor** opens.
3. Select **File → Open → Process Definition...**. The file picker starts in the ProcessDefinitionFolder, so simply choose **`petrinet → Workflow → P1_Tutorial_Workflow.json`**.
4. Choose **Run on hosts**, leave **Machines** set to **SingleHost**, and click **Run**. The tutorial runs on this computer (`127.0.0.1`), so you don't need to enter an IP address.
5. When the run finishes, select **Replay the recorded run** to see what happened.

**Requirement:** Windows with a Java Development Kit (JDK 17 or 21 recommended).

If you see an **Ant folder** field in the Run window, leave it blank.

## What's new since v0.1.4

### Full queues and rerouting, defined in the model
- A Place's queue size is now set by the model. An operation's capacity is the sum of the T_in buffers declared by the workflow versions that currently have live tokens there. The host default of 50 applies only when no active version declares one.
- When a queue is full, the token is refused and its T_out takes the model's BUFFER_FULL route, for example to another Place that offers the same service. If the model has no such route, the token is dropped and reported.
- Tokens no longer wait in a queue after their lifetime has expired: an expired token is rejected when it reaches the front.

### Arrivals
- The Event Generator can replay an authored arrival schedule (an event triggering file), chosen in the Process Editor. Build uses the schedule's customer count and does not overwrite the file.
- Random arrivals: each customer independently picks one of the model's entry Places.

### New example: Dual Sleeping Barber
- Two barbers, each with three waiting chairs, and a BUFFER_FULL route between them. When one shop is full, the customer tries the other; if both are full, the customer leaves.
- Two recorded runs: an overload burst of 22 customers, and a steady stream of 73 customers with a busier period in the middle.
- Each example can be opened directly in the browser replay by name, for example `docs/replay/index.html?example=dual_sleeping_barber_stream`.

### Analysis and replay
- A new **Admission and overflow** section in the run analysis accounts for every customer: completed without being rerouted, completed after being rerouted, dropped (and why), lost in transit, or still open at capture. Each Place reports its peak queue against its capacity.
- Replay shows rerouted tokens travelling the BUFFER_FULL arc, and keeps a running count of refusals and drops instead of animating every refusal.
- Process Editor: **View → Transitions as Bars** shows the classic Petri-net notation.

### Fixes
- A completed join now releases its token numbers before its T_out publishes. Previously a token that came straight back to the same Place (P1 → P2 → P1 in Dining Philosophers) could be mistaken for a duplicate and dropped.
- Dining Philosophers: idle joins expire even when no further traffic arrives, and hop timestamps are attributed to the correct Place.

### Testing
- Before this release, all 34 example launchers were run on the release source. Every run was structurally correct with no tokens lost in transit. Where a recorded run is published, the results matched it apart from timing. The only queue refusals came from the Dual Sleeping Barber overload, which is designed to refuse.
- New checks cover the admission and overflow analysis and rerouted tokens in replay.

The recorded runs published with the earlier examples and the figures quoted in the documentation were made with earlier runtimes. The closed-net examples (Dining Philosophers, Rendezvous, Traffic Light) now complete more rounds in the same time than their published recordings show.

## Known limitations

- The rerouting rules are fixed in the runtime: a refused token is never sent back to a Place that has already refused it, and it is dropped after 32 attempts.
- Refusals are handled on the thread that receives tokens. Under a heavy burst a token can be lost in transit; the analysis reports this rather than hiding it.
- Version priority decides who is served next, not who is admitted. A full queue refuses a token from any version (a waiting join partner is the one exception).
- Each workflow version can number at most 100 tokens per run.

## What's included

RPSO Process Editor, orchestration hosts, Monitor, example workflows and launchers, and the project sources. For a more detailed walkthrough and other examples, see `README-FIRST.md` in the extracted folder.

Advanced multi-host runs require an explicitly selected and configured infrastructure. Business services hosted on Vercel remain remote.

**Please note:** RPSO v0.1.5 is experimental research and design software, not a production workflow engine. Use test services and test data only.
