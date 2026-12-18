package org.btsn.handlers;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure T_out decision for a host-generated outcome. Receives the same indexed
 * destinations and guard values that normal T_out routing uses. Does not invoke
 * a Place, publish, mutate a ServiceThread, allocate a token, or change its lifetime.
 *
 * Deliberately opt-in: only a single explicit matching guard is supported in this
 * first phase. No fallback to Otherwise or automatic forks. Compatibility, version
 * and destination eligibility must also be validated by the eventual caller.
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

    private static String unquote(String guard) {
        if (guard == null) return "";
        if (guard.length() >= 2 && guard.charAt(0) == '"' && guard.charAt(guard.length()-1) == '"')
            return guard.substring(1,guard.length()-1);
        return guard;
    }

    static Decision select(RoutingMemory memory, InfrastructureOutcome outcome, String source, String operation,
                           long now, long notAfter, List<String> places, List<String> operations, Map<Integer,String> guards) {
        Objects.requireNonNull(memory);
        Objects.requireNonNull(outcome);
        if (places.size() != operations.size()) throw new IllegalArgumentException("Mismatched T_out route collections");
        if (now > notAfter) return stop(Status.EXPIRED, memory);
        if (!memory.canAttempt(source, operation)) return stop(Status.EXHAUSTED, memory);
        RoutingMemory attempted = memory.recordFailure(source, operation, outcome);
        int match = -1;
        for (int i = 0; i < places.size(); i++) {
            if (!outcome.name().equals(unquote(guards.get(i)))) continue;
            if (match != -1) return stop(Status.AMBIGUOUS, attempted);
            match = i;
        }
        if (match == -1) return stop(Status.NO_EXPLICIT_GUARD, attempted);
        String destination = places.get(match), targetOperation = operations.get(match);
        if (destination == null || targetOperation == null || "null".equals(destination) || "null".equals(targetOperation)
                || "TERMINATE".equals(destination) || "SIGNAL".equals(destination))
            return stop(Status.UNSUPPORTED_DESTINATION, attempted);
        if (!attempted.canAttempt(destination, targetOperation)) return stop(Status.EXHAUSTED, attempted);
        return new Decision(Status.ROUTE, match, attempted);
    }
}
