# Infrastructure-generated routing outcomes — phase 1

Issue #250. **The solution became simpler as we adhered more closely to the architecture.**

This branch establishes the token-carried memory and the four proposed infrastructure outcome names. It does NOT activate failure routing. Existing admission, invocation, routing rules and terminal failure behaviour are unchanged.

## Token memory

An optional XML header element, `routingMemory`, contains JSON:

```json
{
  "attemptedNodes": [
    {"place": "P1_Place", "operation": "processToken"}
  ],
  "lastOutcome": "BUFFER_FULL"
}
```

The model's logical Place and operation identify an attempt, not a physical IP or the shared service implementation. The existing rule version identifies the process. This memory is independent of business data, sequenceId, allocationPool, heldIds and notAfter. No global state. Absent/empty is a fresh episode. On successful business invocation, clear the field by writing empty text (the XML updater deliberately retains missing keys). A returned business outcome, even a business rejection, ends the infrastructure failure episode; a thrown invocation or null result does not. Normal process loops can therefore revisit the same Node.

The provisional defensive bound is 32 attempted destinations, with 128-character names and a 64 KiB JSON cap. It is not a retry policy. Future T_out handling must fail closed on invalid memory or exhausted alternatives and respect the existing token lifetime. Duplicate attempts cannot grow the memory. The current implementation includes a strict codec and immutable per-token state; no runtime path creates an episode yet.

## Outcome names

- BUFFER_FULL
- SERVICE_UNAVAILABLE
- SERVICE_TIMEOUT
- INVOCATION_FAILED

These names are defined but not yet emitted or offered as editor guards. Classify transport failures by typed adapter evidence, not arbitrary exception strings. Timeout or invocation failure can mean execution occurred; no automatic retry of side effects. Keep ordinary guards and no new arc or node types.

## Next stage (not implemented)

At T_in admission refusal the busy operation must not be blocked by overflow work or have its mutable ServiceThread state overwritten. Use a separate immutable routing context with the existing versioned rules and a shared T_out route-selection/publication path. No call to the Place, no new identity, preserve original input attribute and deadline. Only an explicitly modelled outcome guard opts in; no implicit Otherwise/fork/automatic retry. Initially restrict to single-input redundant destinations, one eligible alternate per outcome, compatible contracts; joins and fan-out require separate design. Terminal failure remains the default if there is no valid route or if all alternatives have been attempted.

Instrumentation must represent the original admission/invocation outcome and the same-token T_out reroute, distinguish final FAILED from recovery, avoid synthetic ENTER for buffer rejection, preserve GENERATED for the first refused arrival, and keep timing/marking analysis consistent. Then expose reserved outcome choices in the editor, validate ordinary arcs and test actual editor-generated two-barber model. Do not merge unfinished routing behaviour into main.

## Regression coverage

HostRuntimeCheck exercises the existing XML header update/read path, separate business payload and deadline, preserved identity/ownership, per-operation distinction, two-hop cycle prevention, bounded and malformed memory, and reset through the service completion hook. Existing tests and live Dining Philosophers are still required.


## Phase 2a: T_out selection and outcome classification

The pure `InfrastructureRouting.select` decision consumes the ordinary T_out indexed destination/guard collections and token memory. It records the unsuccessful source attempt, permits only a single explicit matching guard, refuses already attempted destinations and expired tokens, and never falls back to Otherwise or forks. It returns the destination index and updated memory without any network, service or shared-state side effects. No explicit guard means retain terminal rejection. The initial selection scope is alternate service destinations only; recovery termination/signals and multi-path policies are deferred. A compatible destination and current version must still be verified by the actual publication path.

Invocation outcome classification now uses typed transport causes (connection errors, connection timeout, response timeout), with generic errors classified as INVOCATION_FAILED. These are observations, not guarantees that an operation did not execute. No automatic retry or new Java-service time limit is introduced. Adapters that do not preserve typed causes remain generic failures.

The previous regression's test fixture embedded an unescaped ampersand in XML. The corrected fixture uses the actual XML updater to encode business data, and retains that special character for round-trip testing.

Still not wired into live failure handling: concurrent full-buffer admission, service failure publication, reserved editor guards, instrumentation and analysis. Verify this decision foundation before wiring it to the shared T_out execution path. No change to main.


## Phase 2b: independent admission refusal handoff

The previous phase passed all seven infrastructure suites (7,465 host runtime checks and 500,136 fork/join numbering checks), the Windows distribution build, and live Dining Philosophers (five expiries; structural and temporal OK).

EventReactor now separates the synchronized admission operation from an optional BUFFER_FULL handoff. Only the existing Scheduler.QUEUE_FULL result can produce that handoff; it captures the original immutable XML packet, buffer occupancy/capacity and admission timestamp. The currently executing token has already been removed from the queue. The handoff runs outside the queue monitor and never inserts the refused token into a waiting slot. No extra queue is introduced. No handler, an unhandled refusal, invalid/expired token or a handler failure retains terminal drop behaviour. Only a confirmed forwarded disposition suppresses the lost-event increment. Queued or join-held conflicting token numbers cannot use this path. Existing join-reserve and admission rules are not changed.

This is an internal handoff seam, not a deployed alternate routing path. No production ServiceThread handler is installed yet. It must use the correct versioned T_out rules and shared publication mechanism, verify compatible input bindings, prevent token identity conflicts, and record the infrastructure outcome and routing attempt without pretending the Place executed. Explicit rule required; no Otherwise or implicit fallback. The handler must check the original lifetime immediately before publication. The test uses a real EventReactor, deliberate concurrency and the actual pure guard selector, with a test disposition rather than a network publication. A live two-barber run remains outstanding.


## Phase 3a: live buffer refusal routing (experimental)

Phase 2b corrected concurrency test passed all seven suites, 7,481 host checks, 500,136 fork/join numbering checks, Windows build and five-host Dining Philosophers with structural and temporal OK.

The production ServiceThread now installs the reactor's buffer-refusal handler. A lazily created detached T_out context per operation has its own per-token maps, versioned rule engine and route collections, shares the existing EventPublisher and instrumentation, and starts no worker, queue, business invoker or join. It uses the same rule loading, publishes query, normal canonical attribute-name mapping and publication code as the normal T_out. The active invocation never sees the refused packet. Context use is serialised independently of the admission lock.

Only an explicit equality guard for BUFFER_FULL in the refused token's installed version can select a destination. Existing GatewayNode and XorNode single-input paths are the initial supported scope. The original data, token ID, ownership and notAfter are retained; memory records the unsuccessful source and prevents cycling. No explicit matching rule, incompatible/unsupported source shape, exhausted alternatives, invalid context or unsuccessful publication returns a terminal drop. UDP publication success means local send, not acknowledged receipt. No new discovery or retry policy. Editor guard validation accepts the reserved value without requiring it from the business service, and rejects duplicate/non-equality/non-service routes. The existing contract and normal binding machinery still apply; verify compatibility on the editor-generated model before accepting the feature.

BUFFER_FULL and REROUTED are separate instrumentation records; neither synthesises a successful Place ENTER or EXIT. First-refused arrivals record the original generator timestamp. Canonical analysis counts the new observations and includes them in cross-host clock constraints. Terminal FAILED remains separate. Further work: verify the consolidated collector and animator handle the new types correctly; exact failed-call timing counts and explicit bypass path validation, other three live invocation outcomes, UI guard choice, random generator choice and actual dual-barber Editor/Build and Run acceptance. This is a draft branch and must not be merged before that validation.
