# Sleeping Barber — live architectural probe

One Node: **T_in (Edge) → P1 (HaircutService) → T_out (Edge)**, followed by termination.
Independent customer workflows arrive from the existing event generator. There is no join,
fork, resource-management service, or barber-specific orchestration logic. The business
operation only takes two seconds and returns true.

The input queue is the existing host runtime queue, configured to three waiting slots.
The CI run copies the ordinary host template and sets maxQueue=3 there; the default host
configuration and all orchestration source files are unchanged. One local host JVM plus
Monitor communicate over the actual transport.

Open `petrinet/Workflow/Sleeping_Barber.json` in Process Editor. To run locally with
three waiting places, copy the host template folders (ServiceLoaderQueries, resources,
PayLoad), set maxQueue=3 in the copy, and pass its absolute path:

```sh
ant -f btsn.petrinet.ProjectLoader/Sleeping_Barber_BuildAndRun.xml -Dhost.address=127.0.0.1 -Dhost.template.dir=/path/to/copied/template
```

## Two reproducible scenarios

27 independent tokens: one at 0ms, 12 at 1000ms, one at 12000ms, 12 at 13000ms,
one at 25000ms. This produces two overload bursts and three isolated arrivals.
The service takes two seconds. The long-lifetime case (60s) tests saturation,
recovery after idle periods, one active service call and conservation.
The short-lifetime case (3s) additionally tests whether queued customers expire
before entering the Place. A call started before its deadline is allowed to finish.
The test is not a proof of all possible race interleavings or strict FIFO.

The verifier reads actual generator identities and timestamps, host queue and
service invocation logs, and the consolidated Monitor database. Every sent token
must have exactly one terminal outcome (completed, rejected, or expired).
It also checks maximum queue size, the isolated arrivals, and no overlapping
business calls. Missing or contradictory evidence fails rather than counts as
success. A red result warrants analysis of the existing contract before changing
anything. This branch is research only.
