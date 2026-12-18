# Dual Barber live acceptance

Research-only branch from PR #251 head a919be8ff1a1be4356d99438ebe2246c2b31ecb4. Do not merge this branch or PR #251 until the acceptance criteria are satisfied and the user approves.

The actual Swing Process Editor creates the two Nodes, binds the same ordinary HaircutService to P1/P2, sets both T_in buffers to 3, uses standard Gateway T_out success and BUFFER_FULL equality guards, validates, deploys to separate hosts, saves and reopens, and creates the normal Build and Run launcher. No hand-authored process/rule/deployment fixtures.

Three independent runs: forward (customers initially select P1), reverse (customers initially select P2), no-rule (same two nodes but P1's outgoing BUFFER_FULL arc omitted). Each uses a controlled burst of 20 independent arrivals between two isolated arrivals. This intentionally tests the distributed admission and routing feature before adding a random-selection Event Generator mode; the present generator interprets multiple arcs as an initial marking, not choice. A controlled single-entry stream in each run avoids that semantic mismatch and keeps the buffer capacity under a single version. No random-choice claim.

Both live host JVMs and Monitor run through the normal launcher; the host template's queue floor is set to 1 only in the isolated checkout. No service implementation contains orchestration or knows about the other barber. Verification uses the generator's actual identities and timestamps, Monitor events and actual service start/end logs. Require exactly one terminal result per customer; at most one reroute and two refusals per customer; no forks; no business invocation at a refused place; queue saturation exactly 3 per active barber; some successful alternate-service haircuts and some exhausted alternatives; no-route case must never send to the alternate; Monitor structural and temporal checks and infrastructure counts. Raw evidence and editor-rendered diagram retained as CI artifacts.

The remaining three infrastructure outcomes and random Event Generator selection are separate outstanding work.
