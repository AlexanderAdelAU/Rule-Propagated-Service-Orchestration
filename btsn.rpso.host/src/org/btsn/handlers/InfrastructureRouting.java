package org.btsn.handlers;

import java.util.List;
import java.util.Objects;

/**
 * Token-lifecycle constraints on routes already selected by the ordinary T_out.
 * No rule lookup, guard matching, destination search or business invocation.
 * The initial reserved-outcome policy admits a single explicit alternate, not
 * a fork or signal. It preserves ownership, lifetime and bounded routing memory.
 */
final class InfrastructureRouting {
    enum Status { ROUTE, EXPIRED, EXHAUSTED, NO_EXPLICIT_GUARD, AMBIGUOUS, UNSUPPORTED_DESTINATION }

    static final class Decision {
        final Status status;
        final int index;
        final RoutingMemory memory;
        Decision(Status status, int index, RoutingMemory memory) {
            this.status = status;
            this.index = index;
            this.memory = memory;
        }
        boolean routes() { return status == Status.ROUTE; }
    }

    private static Decision stop(Status status, RoutingMemory memory) {
        return new Decision(status, -1, memory);
    }

    /** Validate a route already selected by the standard T_out. No guard
     * interpretation or destination search belongs in this class.
     */
    static Decision authorize(RoutingMemory memory, InfrastructureOutcome outcome, String source, String operation,
                           long now, long notAfter, List<String> places, List<String> operations, List<Integer> selected) {
        Objects.requireNonNull(memory);
        Objects.requireNonNull(outcome);
        if (places.size() != operations.size()) throw new IllegalArgumentException("Mismatched T_out route collections");
        if (now > notAfter) return stop(Status.EXPIRED, memory);
        if (!memory.canAttempt(source, operation)) return stop(Status.EXHAUSTED, memory);
        RoutingMemory attempted = memory.recordFailure(source, operation, outcome);
        if (selected.isEmpty()) return stop(Status.NO_EXPLICIT_GUARD, attempted);
        if (selected.size() != 1) return stop(Status.AMBIGUOUS, attempted);
        int match = selected.get(0);
        if (match < 0 || match >= places.size()) throw new IllegalArgumentException("Invalid selected route");
        String destination = places.get(match), targetOperation = operations.get(match);
        if (destination == null || targetOperation == null || "null".equals(destination) || "null".equals(targetOperation)
                || "TERMINATE".equals(destination) || "SIGNAL".equals(destination))
            return stop(Status.UNSUPPORTED_DESTINATION, attempted);
        if (!attempted.canAttempt(destination, targetOperation)) return stop(Status.EXHAUSTED, attempted);
        return new Decision(Status.ROUTE, match, attempted);
    }
}
