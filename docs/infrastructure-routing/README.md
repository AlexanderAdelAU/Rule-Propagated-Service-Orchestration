# Model-defined infrastructure routing

Issue [#250](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/issues/250). **The solution became simpler as we adhered more closely to the architecture.**

Status: buffer-full admission recovery, canonical input binding and random independent arrivals are implemented on main through [PR #253](https://github.com/AlexanderAdelAU/Rule-Propagated-Service-Orchestration/pull/253) (merge `d659f064`, 18 December 2026). The earlier PR #251 is included in that history. The Windows v0.1.4 release predates these changes.

## Architectural invariant

Infrastructure outcomes extend the vocabulary of Place return values, not the routing architecture. A full-buffer refusal is an admission decision at T_in, not a business-service failure. The host emulates the Place return `BUFFER_FULL` at the bound invocation boundary; the ordinary T_out interprets it against the installed version's rules. There is no second rule selector, host-discovery mechanism, new worker, additional queue or central coordinator.

The refused packet shares `preparePacket`, `parsePayLoad`, canonical binding resolution, `processControlNode`, the standard Gateway/XOR guard evaluation and the ordinary publication path. The detached per-operation context keeps its mutable state separate from the active invocation, shares the publisher and instrumentation, and runs outside the admission queue lock. Both admitted and refused tokens use the common token-identity classification over waiting ownership.

Only the genuine Scheduler.QUEUE_FULL disposition can initiate this admission recovery. The join-partner reserve and lifetime checks remain in force. The refused token never occupies a waiting slot or enters the join store, and no business call is made.

## Model and canonical binding

Use an explicit equality guard `BUFFER_FULL` on a Gateway or XOR T_out, connected to an alternate Place's ordinary T_in. The implemented policy permits one matching alternate route per outcome, not a fork, signal, termination, join destination or implicit Otherwise fallback. The source and alternate must have compatible single-input named bindings. The original input attribute name and value travel unchanged, not a business result that the refused Place never produced. The editor rejects incompatible named inputs; application-level schema equivalence remains the model author's responsibility.

The common T_out selects routes. `InfrastructureRouting.authorize` checks the selected route against lifecycle constraints (explicit match, one alternate, deadline and attempted destinations); it does not evaluate guards or discover destinations. Without a valid route, or when alternatives are exhausted, the refusal is terminal. UDP publication reports a local send, not acknowledged delivery.

## Token memory

The optional XML header element `routingMemory` contains JSON:

```json
{
  "attemptedNodes": [
    {"place": "P1_Place", "operation": "processToken"}
  ],
  "lastOutcome": "BUFFER_FULL"
}
```

A logical Place and operation identify an unsuccessful attempt, not a physical address or business implementation. The existing rule version identifies the process. This is execution metadata, separate from the business payload, token ID, allocation pool, held IDs and deadline. Tokens never carry rules; the model's rules are installed on hosts.

An absent or empty field means a fresh episode. The host records an unsuccessful attempt before forwarding and refuses an already attempted destination. Successful business invocation clears the field (a business rejection is still an invocation result); a thrown invocation or null result does not. Ordinary process loops may therefore revisit a Node after successful invocation. Malformed memory fails closed rather than restarting an episode. The defensive limits are 32 attempts, 128 characters per name and 65,536 characters of encoded JSON, not instructions to retry.

## Observation and acceptance

BUFFER_FULL records admission refusal and REROUTED records successful local publication of the same token. Neither creates a phantom business ENTER or EXIT. The first refused arrival still records GENERATED when applicable. Monitor separates terminal FAILED from recovered admission outcomes and excludes terminal buffer-full drops from failed business-call counts.

The [live dual-barber acceptance](../dual-barber/README.md) exercises forward, reverse, absent-rule, binding and random-arrival models built, deployed and launched by the actual Process Editor. All five passed, as did the shared infrastructure regression suites, live Dining Philosophers and Windows distribution build at tested commit `044a1afe`. The host tests cover the common function entry points, token identity, original input and deadline preservation, changed installed rules, no-route and cycle prevention.

The original phase-by-phase development history is retained in Git and PR #253. In particular, the early independent selector was removed when the first compiled-model run exposed its mismatch with the actual Gateway rule representation.

## Current limits and follow-up

- BUFFER_FULL is the only active infrastructure-generated routing outcome.
- SERVICE_UNAVAILABLE, SERVICE_TIMEOUT and INVOCATION_FAILED are reserved names with typed-cause classification support, not enabled recovery routes. A timeout or generic invocation failure does not prove that remote side effects did not occur.
- No automatic retry, general host failover, delivery acknowledgement, persistent token recovery or automatic compensation.
- Refusal/reroute visualisation in Animator and comparative performance benchmarking are still outstanding. Monitor analysis is validated; no measured performance improvement is claimed.

See [Architecture.md](../../Architecture.md#architectural-invariant-for-infrastructure-outcomes).
