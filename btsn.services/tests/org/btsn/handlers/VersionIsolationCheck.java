package org.btsn.handlers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Version isolation at the host: every token is handled by the rules of the version that owns its number, or not at all.
 * Argument: the payload template (PayLoad/payload.xml).
 */
public final class VersionIsolationCheck {
    private static Path root;
    private static int handled;
    private static final List<String> refused = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        HostRuntimeCheck.template = Files.readString(Path.of(args[0]));
        root = Files.createTempDirectory("version-isolation");
        EventPublisher publisher = new EventPublisher();
        for (String version : List.of("v001", "v002")) { rules(version, version); ServiceLoader.setRuleVersion(version, true); }
        try {
            ServiceThread place = place(publisher);

            // The two versions share the place, and their tokens alternate: each is handled by its own rules.
            for (int token : new int[] {1000000, 2000000, 1000101, 2000101, 1999999, 2999999})
                arrive(place, token, "v00" + token / 1000000);
            check(handled == 6 && refused.isEmpty(), "tokens of both versions are handled at the place they share: " + refused);

            // A token of v001 that asks for the rules of v002, which this host holds too.
            arrive(place, 1000200, "v002");
            refusedOnly("1000200 at P4_Place: version isolation: token of v001 asks for the rules of v002");

            // A v001 generator that ran past its range, into the numbers of v002.
            arrive(place, 2000000, "v001");
            refusedOnly("2000000 at P4_Place: version isolation: token of v002 asks for the rules of v001");

            // The rules held under v001 are in fact v002's: changed on disk while the place runs, and read by a new place.
            rules("v001", "v002");
            arrive(place, 1000300, "v001");
            refusedOnly("1000300 at P4_Place: version isolation: token of v001 was given the rules of v002");
            arrive(place(publisher), 1000400, "v001");
            refusedOnly("1000400 at P4_Place: version isolation: token of v001 was given the rules of v002");
            arrive(place, 2000200, "v002");
            check(handled == 1 && refused.isEmpty(), "the other version's tokens are still handled");

            // A refused admission is routed by the version's rules too, so it is held to the same rule.
            handled = 0;
            String packet = packet(1000500, "v002");
            EventReactor.BufferDisposition routed = place.routeBufferRefusal(new EventReactor.BufferRefusal(
                packet, null, 3, 3, System.currentTimeMillis(), System.currentTimeMillis() + 60_000));
            check(!routed.forwarded && routed.failure.contains("version isolation: token of v001 asks for the rules of v002")
                && handled == 0, "a turned-away token is not rerouted by another version's rules: " + routed.failure);
        } finally {
            publisher.shutdown();
            for (String version : List.of("v001", "v002")) ServiceLoader.setRuleVersion(version, false);
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(p);
            }
        }
        System.out.println("PASS: a token is handled by its own version's rules, or refused with the reason");
    }

    /** P4_Place, noting what it handles and what it refuses instead of calling a service. */
    private static ServiceThread place(EventPublisher publisher) {
        return new ServiceThread(root.toString(), "P4_Place", "processToken", publisher, null) {
            @Override void processControlNode() { handled++; }
            @Override void instrumentTokenFailed(Integer token, String place, String reason) { refused.add(token + " at " + place + ": " + reason); }
        };
    }

    private static void arrive(ServiceThread place, int token, String version) throws Exception {
        place.preparePacket(packet(token, version));
        place.parsePayLoad();
    }

    private static String packet(int token, String version) {
        return HostRuntimeCheck.versioned(HostRuntimeCheck.packet(token, "{}", false), version)
            .replace("<operation>null</operation>", "<operation>processToken</operation>")
            .replace("<attributeName>0</attributeName>", "<attributeName>token</attributeName>");
    }

    /** The place's rules in a version's folder, naming the version they belong to. */
    private static void rules(String folder, String named) throws Exception {
        Path file = Files.createDirectories(root.resolve("RuleFolder." + folder + "/processToken")).resolve("Service.ruleml");
        long before = Files.exists(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
        Files.writeString(file, "<Assert><Rulebase mapClosure=\"universal\">" + org.btsn.utils.BuildRuleBase.versionFact(named) + atom("NodeType", "EdgeNode")
            + atom("serviceName", "P4_Place", "processToken", "processToken", "result", "token", "127.0.0.1", "4004")
            + atom("canonicalBinding", "processToken", "result", "token")
            + atom("publishes", "P5_Place", "EDGE_NODE", "processToken", "127.0.0.1", "ip0", "4005", "true") + "</Rulebase></Assert>");
        if (before > 0) Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(before + 2000));
    }

    private static String atom(String relation, String... args) {
        return "<Atom><Rel>" + relation + "</Rel><Ind>" + String.join("</Ind><Ind>", args) + "</Ind></Atom>";
    }

    private static void refusedOnly(String expected) {
        check(refused.equals(List.of(expected)), "expected only [" + expected + "] refused, but was " + refused);
        refused.clear();
        handled = 0;
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
