package org.btsn.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

/**
 * A token's current unsuccessful routing episode, carried as JSON in its XML header.
 * This is orchestration data, never a business argument. An empty/absent field means
 * no episode. No shared or static mutable state and no token identity changes.
 *
 * Bounds are defensive limits, not an instruction to retry 32 times. T_out must
 * also respect explicit model guards, the token's existing lifetime and operation
 * compatibility. Malformed memory must not silently restart an episode.
 */
final class RoutingMemory {
    static final String HEADER = "routingMemory";
    static final int MAX_ATTEMPTS = 32;
    private static final int MAX_NAME = 128;
    private static final int MAX_JSON = 65536;

    private static final class Attempt {
        final String place, operation;
        Attempt(String place, String operation) {
            this.place = checkedName(place);
            this.operation = checkedName(operation);
        }
        boolean matches(String place, String operation) {
            return this.place.equals(place) && this.operation.equals(operation);
        }
    }

    private final List<Attempt> attempts;
    private final InfrastructureOutcome lastOutcome;

    private RoutingMemory(List<Attempt> attempts, InfrastructureOutcome lastOutcome) {
        this.attempts = List.copyOf(attempts);
        this.lastOutcome = lastOutcome;
    }

    static RoutingMemory empty() {
        return new RoutingMemory(List.of(), null);
    }

    private static String checkedName(String value) {
        if (value == null || value.trim().isEmpty() || value.length() > MAX_NAME)
            throw new IllegalArgumentException("Invalid routing-memory destination");
        return value;
    }

    static RoutingMemory read(Map<String, String> header) {
        String encoded = header.get(HEADER);
        if (encoded == null || encoded.trim().isEmpty()) return empty();
        if (encoded.length() > MAX_JSON) throw new IllegalArgumentException("Routing memory is too large");
        try {
            Object parsed = new JSONParser().parse(encoded);
            if (!(parsed instanceof JSONObject)) throw new IllegalArgumentException("Expected routing memory object");
            JSONObject json = (JSONObject) parsed;
            Object nodes = json.get("attemptedNodes");
            if (!(nodes instanceof JSONArray)) throw new IllegalArgumentException("Expected attemptedNodes array");
            JSONArray list = (JSONArray) nodes;
            if (list.size() > MAX_ATTEMPTS) throw new IllegalArgumentException("Too many routing attempts");
            List<Attempt> attempted = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof JSONObject)) throw new IllegalArgumentException("Expected routing attempt object");
                JSONObject entry = (JSONObject) item;
                Attempt next = new Attempt((String) entry.get("place"), (String) entry.get("operation"));
                for (Attempt prior : attempted)
                    if (prior.matches(next.place, next.operation)) throw new IllegalArgumentException("Repeated routing attempt");
                attempted.add(next);
            }
            Object outcome = json.get("lastOutcome");
            InfrastructureOutcome last = outcome == null ? null : InfrastructureOutcome.valueOf((String) outcome);
            if (attempted.isEmpty() != (last == null)) throw new IllegalArgumentException("Inconsistent routing memory");
            return new RoutingMemory(attempted, last);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid routing memory", e);
        }
    }

    int attemptCount() { return attempts.size(); }
    InfrastructureOutcome lastOutcome() { return lastOutcome; }

    boolean canAttempt(String place, String operation) {
        checkedName(place);
        checkedName(operation);
        if (attempts.size() >= MAX_ATTEMPTS) return false;
        for (Attempt prior : attempts)
            if (prior.matches(place, operation)) return false;
        return true;
    }

    /** Record exactly one unsuccessful attempt before selecting an explicit alternative. */
    RoutingMemory recordFailure(String place, String operation, InfrastructureOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        if (!canAttempt(place, operation)) throw new IllegalStateException("Routing episode exhausted or destination already attempted");
        List<Attempt> next = new ArrayList<>(attempts);
        next.add(new Attempt(place, operation));
        return new RoutingMemory(next, outcome);
    }

    @SuppressWarnings("unchecked")
    void writeTo(Map<String, String> header) {
        if (attempts.isEmpty()) {
            clear(header);
            return;
        }
        JSONArray nodes = new JSONArray();
        for (Attempt attempt : attempts) {
            JSONObject node = new JSONObject();
            node.put("place", attempt.place);
            node.put("operation", attempt.operation);
            nodes.add(node);
        }
        JSONObject json = new JSONObject();
        json.put("attemptedNodes", nodes);
        json.put("lastOutcome", lastOutcome.name());
        String encoded = json.toJSONString();
        if (encoded.length() > MAX_JSON) throw new IllegalStateException("Routing memory is too large");
        header.put(HEADER, encoded);
    }

    /** The XML updater leaves missing keys unchanged. Write an empty value to erase old memory. */
    static void clear(Map<String, String> header) {
        if (header.containsKey(HEADER)) header.put(HEADER, "");
    }
}
