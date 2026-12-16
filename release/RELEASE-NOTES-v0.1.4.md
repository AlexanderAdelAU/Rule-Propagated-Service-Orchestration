# RPSO v0.1.4 — Windows Distribution

Rule-Propagated Service Orchestration (RPSO) is a decentralised orchestration architecture in which coordination rules, derived from a Petri-net-based process model, are propagated to distributed hosts that execute the process with no central engine.

## Getting started on Windows

1. Download **RPSO-v0.1.4-Windows.zip** from **Assets** below and extract the entire ZIP into a writable folder.
2. Double-click **`START_RPSO.bat`** in the extracted folder. The **RPSO Process Editor** opens.
3. Select **File → Open → Process Definition...**. The file picker starts in the ProcessDefinitionFolder, so simply choose **`petrinet → Workflow → P1_Tutorial_Workflow.json`**.
4. Choose **Run on hosts**, leave **Machines** set to **SingleHost**, and click **Run**. The tutorial runs on this computer (`127.0.0.1`), so you don't need to enter an IP address.
5. When the run finishes, select **Replay the recorded run** to see what happened.

**Requirement:** Windows with a Java Development Kit (JDK 17 or 21 recommended).

If you see an **Ant folder** field in the Run window, leave it blank.

## What's new since v0.1.3

### Token numbering
- Every live token now has a unique number across the whole system. When a fork creates children, each child gets its own share of the workflow's numbers, so children of nested forks can no longer reuse a number.
- A token's number always stays inside its own workflow's block of 100. A branch that has no numbers left fails before any child is published, instead of spilling into another workflow's numbers.

### Join queues
- In v0.1.3, a full queue still admitted a token whose join partner was already waiting, with no upper limit. Each waiting workflow may now overflow by one token at a time, and a place's overflow is capped at its queue size, so a queue never holds more than twice its configured size.

### Testing
- New runtime checks cover forks inside forks, numbers at the edge of a workflow's block, and join-queue overflow.
- Dining Philosophers now also runs as a real five-host integration check on every pull request.

### Documentation
- Architecture: a Place sees only what arrives on its arcs. Data needed later is fed forward with a fork and a join, not through shared workflow context.
- Dining Philosophers: each philosopher is shown as a Node with join and fork roles, and the cutlery forks are kept separate from the fork role.
- The README, site and citation use the all-versions DOI, so they always resolve to the latest release.

The recorded runs published with the examples and the figures quoted in the documentation were made with an earlier runtime.

## What's included

RPSO Process Editor, orchestration hosts, Monitor, example workflows and launchers, and the project sources. For a more detailed walkthrough and other examples, see `README-FIRST.md` in the extracted folder.

Advanced multi-host runs require an explicitly selected and configured infrastructure. Business services hosted on Vercel remain remote.

**Please note:** RPSO v0.1.4 is experimental research and design software, not a production workflow engine. Use test services and test data only.
