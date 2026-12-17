package org.btsn.handlers;

import java.lang.reflect.Modifier;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.btsn.utils.XPathHelperCommon;

/**
 * Host runtime regressions. Run in btsn.rpso.host (the reactor reads ServiceLoaderQueries/loaderSettings.xml) with
 * the host's PayLoad/payload.xml as argument.
 *
 * - Operations on one host keep their per-token state apart (one ServiceThread per operation, run concurrently).
 * - A full queue still admits a token whose workflow already has part of a join waiting at the place.
 * - The completed-join priority applies to the hop after a join only, not to every later hop.
 * - A token's payload does not grow by one callingService element per hop.
 * - Chunked transfer never cuts a multi-byte character.
 * - Packets a place cannot read are dropped and reported, and never stop it receiving.
 * - A remembered rule query answers exactly as jDREW does (second argument: a Service.ruleml to query).
 * - A completed join's numbers stop counting as waiting before its T_out publishes, so a child that comes
 *   straight back is admitted; a different token under a number still waiting is still dropped.
 */
public final class HostRuntimeCheck {
    private static int checks;
    private static String template;
    private static final XPathHelperCommon XPH = new XPathHelperCommon();

    public static void main(String[] args) throws Exception {
        template = Files.readString(Path.of(args[0]));
        try {
            perOperationState();
            queueFullAdmitsJoinPartners();
            completedJoinIsCleared();
            callingServiceDoesNotGrow();
            chunksKeepCharactersWhole();
            unreadablePacketsDoNotStopTheReactor();
            if (args.length > 1) rememberedQueriesMatchJdrew(Files.readString(Path.of(args[1])));
            ruleNamesStayInTheirFolder();
            runtimeSemanticsReview();
            completedJoinReleasesItsNumbers();
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
        System.out.println("PASS: " + checks + " host runtime checks");
        System.exit(0);   // the reactor's receive threads would keep the JVM running
    }

    static void perOperationState() throws Exception {
        for (String field : new String[] { "nextServiceMap", "argValPriorityMap", "incomingXMLPayLoad",
                "outgoingXMLPayLoad", "joinContributions", "joinExpectedCounts" }) {
            int modifiers = ServiceThread.class.getDeclaredField(field).getModifiers();
            check(!Modifier.isStatic(modifiers), "ServiceThread." + field + " belongs to one operation, not the host");
        }
    }

    static void queueFullAdmitsJoinPartners() throws Exception {
        Scheduler scheduler = new Scheduler();
        String child = packet(1030002, "{}", false);
        check(scheduler.prioritiseToken(0, child, sid -> false).get(0) == Scheduler.QUEUE_FULL,
              "full queue, no join waiting for the workflow: dropped");
        List<Integer> asked = new ArrayList<>();
        long admitted = scheduler.prioritiseToken(0, child, sid -> { asked.add(sid); return sid - sid % 100 == 1030000; }).get(0);
        check(admitted >= 0, "full queue, part of the workflow's join already waiting: admitted");
        check(asked.contains(1030002), "the check is asked about the arriving token itself");
        check(scheduler.prioritiseToken(5, child, sid -> false).get(0) >= 0, "queue with room: admitted");
        check(scheduler.prioritiseToken(5, "<payload/>", sid -> false).isEmpty(), "unreadable packet: no priority");
    }

    static void completedJoinIsCleared() throws Exception {
        String arrived = packet(1030001, "{}", true);
        TreeMap<String, String> monitor = XPH.findMultipleXMLItems(arrived, "//monitorData/*");
        ServiceThread.clearCompletedJoin(monitor);
        String published = XPH.modifyMultipleXMLItems(arrived, "//monitorData/*", monitor);
        check(published.contains("<completedJoin>false</completedJoin>"), "flag cleared before the token moves on");
        check(!published.contains("<completedJoin>true</completedJoin>"), "no later hop sees the old flag");

        String plain = packet(1030001, "{}", false);
        TreeMap<String, String> none = XPH.findMultipleXMLItems(plain, "//monitorData/*");
        ServiceThread.clearCompletedJoin(none);
        check(!none.containsKey("completedJoin"), "a token that never joined gains no flag");
    }

    static void callingServiceDoesNotGrow() throws Exception {
        String payload = packet(1030000, "{}", false);
        for (int hop = 1; hop <= 6; hop++) {
            TreeMap<String, String> monitor = XPH.findMultipleXMLItems(payload, "//monitorData/*");
            ServiceThread.stampCallingService(monitor, "P" + hop + "_Place");
            payload = XPH.modifyMultipleXMLItems(payload, "//monitorData/*", monitor);
        }
        check(payload.split("<callingService>", -1).length - 1 == 1, "one callingService element after six hops");
        check(payload.contains("<callingService>P6_Place</callingService>"), "it names the last place");
    }

    static void chunksKeepCharactersWhole() throws Exception {
        String[] alphabet = { "a", "<", "é", "ü", "€", "中", "😀", "𝄞" };
        Random random = new Random(7);
        for (int round = 0; round < 300; round++) {
            StringBuilder text = new StringBuilder();
            int length = random.nextInt(5000);
            for (int i = 0; i < length; i++) text.append(alphabet[random.nextInt(alphabet.length)]);
            int max = 4 + random.nextInt(8000);
            List<String> pieces = EventPublisher.splitUtf8(text.toString(), max);
            check(String.join("", pieces).equals(text.toString()), "pieces join back to the text (round " + round + ")");
            for (String piece : pieces) {
                check(piece.getBytes(StandardCharsets.UTF_8).length <= max, "no piece over the limit");
                check(!piece.contains("�"), "no replacement characters");
                check(piece.isEmpty() || !Character.isLowSurrogate(piece.charAt(0)), "no piece starts inside a surrogate pair");
            }
        }
        String euros = "€".repeat(20000);
        check(String.join("", EventPublisher.splitUtf8(euros, 7892)).equals(euros), "three-byte characters at every boundary");
    }

    static void unreadablePacketsDoNotStopTheReactor() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        List<String> drops = new ArrayList<>();
        reactor.setDropHandler((id, place, reason) -> drops.add(id + " " + reason));

        String noLifetime = packet(1040000, "{}", false).replaceAll("<notAfter>\\d+</notAfter>", "<notAfter></notAfter>");
        reactor.putScheduledToken(noLifetime);
        check(reactor.getQueueSize() == 0, "a token with no lifetime is not queued");
        check(drops.size() == 1 && drops.get(0).startsWith("1040000 dropped"), "and is reported as dropped: " + drops);

        // More unreadable packets than the reactor has receive threads (poolSize in loaderSettings.xml), then a token.
        try (DatagramSocket sender = new DatagramSocket()) {
            InetAddress here = InetAddress.getLoopbackAddress();
            for (int i = 0; i < 12; i++) {
                byte[] junk = (i % 2 == 0 ? "not a token " + i : noLifetime).getBytes(StandardCharsets.UTF_8);
                sender.send(new DatagramPacket(junk, junk.length, here, port));
            }
            Thread.sleep(500);
            byte[] token = packet(1050000, "{}", false).getBytes(StandardCharsets.UTF_8);
            sender.send(new DatagramPacket(token, token.length, here, port));
        }
        ExecutorService wait = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        Future<TreeMap<Long, String>> next = wait.submit(reactor::getScheduledToken);
        Map<Long, String> got = next.get(10, TimeUnit.SECONDS);
        check(got.values().iterator().next().contains("<sequenceId>1050000</sequenceId>"),
              "after twelve unreadable packets the place still receives the next token");
        reactor.shutdown();
    }

    static void rememberedQueriesMatchJdrew(String ruleBase) {
        org.btsn.utils.OOjdrewAPI live = new org.btsn.utils.OOjdrewAPI();
        CachedRuleBase cached = new CachedRuleBase();
        live.parseKnowledgeBase(ruleBase, false);
        cached.parseKnowledgeBase(ruleBase, false);
        List<String> queries = new ArrayList<>(List.of(
            "<Query><Atom><Rel>Version</Rel><Var>v</Var></Atom></Query>",
            "<Query><Atom><Rel>canonicalBinding</Rel><Var>op</Var><Var>ret</Var><Var>in</Var></Atom></Query>",
            "<Query><Atom><Rel>activeService</Rel><Var>s</Var><Var>op</Var><Var>channelId</Var><Var>port</Var></Atom></Query>",
            "<Query><Atom><Rel>boundChannel</Rel><Var>c</Var><Var>address</Var></Atom></Query>",
            "<Query><Atom><Rel>serviceName</Rel><Var>s</Var><Var>op</Var><Var>a</Var><Var>in</Var><Var>c</Var><Var>p</Var></Atom></Query>",
            "<Query><Atom><Rel>publishes</Rel><Var>s</Var><Var>c</Var><Var>op</Var><Var>ch</Var><Var>l</Var><Var>p</Var><Var>d</Var></Atom></Query>",
            "<Query><Atom><Rel>NodeType</Rel><Var>nodeType</Var></Atom></Query>",
            "<Query><Atom><Rel>noSuchRelation</Rel><Var>x</Var></Atom></Query>",
            "<Query><Atom><Rel>broken"));
        // Queries with constants taken from the rule base, as the host builds them.
        live.issueRuleMLQuery(queries.get(2));
        if (live.rowsReturned > 0) {
            Map<String, Object> first = new TreeMap<>();
            for (int i = 0; i < live.rowsReturned; i++) first.put(String.valueOf(live.rowData[i][0]), live.rowData[i][1]);
            queries.add("<Query><Atom><Rel>activeService</Rel><Ind>" + first.get("?s") + "</Ind><Ind>" + first.get("?op")
                + "</Ind><Var>channelId</Var><Var>port</Var></Atom></Query>");
            queries.add("<Query><Atom><Rel>boundChannel</Rel><Ind>" + first.get("?channelId") + "</Ind><Var>address</Var></Atom></Query>");
        }
        int solutions = 0;
        for (int round = 0; round < 3; round++) {
            for (String q : queries) {
                live.issueRuleMLQuery(q);
                cached.issueRuleMLQuery(q);
                while (true) {
                    check(live.rowsReturned == cached.rowsReturned && live.hasNext == cached.hasNext, "same solution shape: " + q);
                    for (int i = 0; i < live.rowsReturned; i++)
                        check(String.valueOf(live.rowData[i][0]).equals(String.valueOf(cached.rowData[i][0]))
                            && String.valueOf(live.rowData[i][1]).equals(String.valueOf(cached.rowData[i][1])), "same bindings: " + q);
                    solutions++;
                    if (!live.hasNext) break;
                    live.nextSolution();
                    cached.nextSolution();
                }
                check(throwsNoSuchElement(cached), "no solution past the last: " + q);
            }
        }
        check(solutions > queries.size() * 3, "the queries have several solutions between them (" + solutions + ")");
        check(cached.rememberedQueries() == queries.size(), "each query collected once: " + cached.rememberedQueries());
        cached.parseKnowledgeBase(ruleBase, false);
        check(cached.rememberedQueries() == 0, "a new parse forgets the answers");
    }

    static void ruleNamesStayInTheirFolder() {
        for (String ok : new String[] { "P4_Place", "processToken", "v001", "RadiologyService", "org.btsn.places.Triage", "Loan-Check 2" })
            check(RuleHandler.isSafeName(ok), "accepted: " + ok);
        for (String bad : new String[] { null, "", " ", "..", "../../etc", "a/b", "a\\b", "C:x", "v001/../..", "x\u0000y", "p\nq" })
            check(!RuleHandler.isSafeName(bad), "refused: " + bad);
    }

    /**
     * Review-only assertions: run all three probes before reporting a failure.
     * The queue probe tests the claimed one-extra-per-waiting-join bound, not
     * whether overflow should be permitted as an architectural policy.
     */
    static void runtimeSemanticsReview() throws Exception {
        List<String> violations = new ArrayList<>();
        TransitionHandler.ForkNumbers first = TransitionHandler.forkNumbers(1060000, "", 2);
        TransitionHandler.ForkNumbers nested = TransitionHandler.forkNumbers(first.ids[0], first.held[0], first.available[0], 2);
        java.util.Set<Integer> live = new java.util.HashSet<>();
        live.add(first.ids[1]); // sibling remains in flight elsewhere
        for (int id : nested.ids) {
            if (!live.add(id)) violations.add("nested fork duplicates live token " + id
                + " (sibling still in flight)");
        }
        // A fork at the edge of a family must either allocate within that family
        // or reject explicitly. It must not issue a number in the next family.
        try {
            TransitionHandler.ForkNumbers edge = TransitionHandler.forkNumbers(1060099, "", 2);
            for (int id : edge.ids) {
                if (id - id % 100 != 1060000)
                    violations.add("fork crossed workflow family boundary: " + id);
            }
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            System.out.println("Boundary fork explicitly rejected: " + rejected.getMessage());
        }

        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        try {
            // Model one waiting join. This is deliberately a controlled listener
            // fixture, not a claim that a real ServiceThread join has executed.
            reactor.setTokenNumberListener(new EventReactor.TokenNumberListener() {
                public Map<Integer, String> waitingAtJoins() { return Map.of(1070001, "waiting"); }
                public void renamed(int oldId, int newId, String place) {}
                public void repeated(int tokenId, String place) {}
                public boolean joinWaitingFor(int tokenId) {
                    return tokenId - tokenId % 100 == 1070000;
                }
            });
            // A small queue makes this deterministic without changing settings on disk.
            java.lang.reflect.Field capacity = EventReactor.class.getDeclaredField("MAXQUEUE");
            capacity.setAccessible(true);
            capacity.setInt(reactor, 2);
            reactor.putScheduledToken(packet(1080001, "{}", false));
            reactor.putScheduledToken(packet(1080101, "{}", false));
            check(reactor.getQueueSize() == 2, "review fixture fills two queue positions");
            reactor.putScheduledToken(packet(1070002, "{}", false));
            check(reactor.getQueueSize() == 3, "one join partner can use the overflow reservation");
            reactor.putScheduledToken(packet(1070003, "{}", false).replace("<attributeName>0</attributeName>", "<attributeName>1</attributeName>"));
            reactor.putScheduledToken(packet(1070004, "{}", false).replace("<attributeName>0</attributeName>", "<attributeName>2</attributeName>"));
            if (reactor.getQueueSize() > 3)
                violations.add("one waiting join: capacity 2, allowed at most 3, actual "
                    + reactor.getQueueSize());
        } finally {
            reactor.shutdown();
        }
        // The ownership mask must survive the same XML write/read used by routing.
        TreeMap<String, String> headers = new TreeMap<>();
        headers.put(ServiceThread.ALLOCATION_POOL, first.available[0]);
        String routed = XPH.modifyMultipleXMLItems(packet(first.ids[0], "{}", false), "//header/*", headers);
        check(first.available[0].equals(XPH.findMultipleXMLItems(routed, "//header/*").get(ServiceThread.ALLOCATION_POOL)),
            "allocation pool travels in the token header");
        for (String violation : violations) System.err.println("RUNTIME REVIEW: " + violation);
        check(violations.isEmpty(), "runtime semantics review: " + violations);
    }

    /**
     * The race seen in the live Dining Philosophers check: a join completes at a place, its T_out sends a child, and
     * the child comes back (a new origin, a managed number) before the T_out has finished. The completed join's
     * numbers must no longer count as waiting, or the returning child is dropped as a conflicting token.
     */
    @SuppressWarnings("unchecked")
    static void completedJoinReleasesItsNumbers() throws Exception {
        java.lang.reflect.Field unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        ServiceThread place = (ServiceThread) unsafe.getClass().getMethod("allocateInstance", Class.class)
            .invoke(unsafe, ServiceThread.class);
        java.util.concurrent.ConcurrentHashMap<Integer, java.util.concurrent.ConcurrentHashMap<Integer, String>> waiting =
            new java.util.concurrent.ConcurrentHashMap<>();
        java.util.concurrent.ConcurrentHashMap<Integer, java.util.Set<String>> missing = new java.util.concurrent.ConcurrentHashMap<>();
        for (String[] f : new String[][] { { "waitingAtJoin", "" }, { "missingJoinInputs", "" } }) {
            java.lang.reflect.Field field = ServiceThread.class.getDeclaredField(f[0]);
            field.setAccessible(true);
            field.set(place, f[0].equals("waitingAtJoin") ? waiting : missing);
        }

        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        List<String> drops = new ArrayList<>();
        try {
            reactor.setDropHandler((tokenId, at, reason) -> drops.add(tokenId + " " + reason));
            reactor.setTokenNumberListener(new EventReactor.TokenNumberListener() {   // as ServiceThread wires it
                public Map<Integer, String> waitingAtJoins() {
                    Map<Integer, String> all = new java.util.HashMap<>();
                    for (Map<Integer, String> join : waiting.values()) all.putAll(join);
                    return all;
                }
                public void renamed(int oldId, int newId, String at) {}
                public void repeated(int tokenId, String at) {}
                public boolean joinWaitingFor(int tokenId) { return false; }
            });

            // P1 has joined 1090001 + 1090002; its T_out is still publishing when 1090001 comes back.
            waiting.put(1090000, new java.util.concurrent.ConcurrentHashMap<>(Map.of(1090001, "origin-a", 1090002, "origin-b")));
            missing.put(1090000, java.util.Set.of());
            reactor.putScheduledToken(managed(packet(1090001, "{}", false), "origin-c"));
            check(drops.size() == 1 && drops.get(0).contains("conflicting managed token number 1090001"),
                  "before the release, the returning child is taken for a conflicting token: " + drops);
            int queued = reactor.getQueueSize();

            place.releaseCompletedJoin(1090000);
            check(!waiting.containsKey(1090000) && !missing.containsKey(1090000), "the completed join no longer counts as waiting");
            reactor.putScheduledToken(managed(packet(1090001, "{}", false), "origin-c"));
            check(drops.size() == 1, "after the release, the returning child is not dropped: " + drops);
            check(reactor.getQueueSize() == queued + 1, "after the release, the returning child is queued");

            // The defence still holds for a join that has not completed.
            waiting.put(1095000, new java.util.concurrent.ConcurrentHashMap<>(Map.of(1095001, "origin-d")));
            reactor.putScheduledToken(managed(packet(1095001, "{}", false), "origin-e"));
            check(drops.size() == 2 && drops.get(1).contains("conflicting managed token number 1095001"),
                  "a different token under a number still waiting is still dropped: " + drops);
        } finally {
            reactor.shutdown();
        }
    }

    /** A packet carrying an origin stamp and a managed (allocation-pool) number, as a fork child does. */
    static String managed(String packet, String origin) {
        return packet.replaceFirst("<sequenceId>", "<" + TokenNumbers.ORIGIN + ">" + origin + "</" + TokenNumbers.ORIGIN + "><"
            + ServiceThread.ALLOCATION_POOL + ">1</" + ServiceThread.ALLOCATION_POOL + "><sequenceId>");
    }

    static boolean throwsNoSuchElement(org.btsn.utils.OOjdrewAPI engine) {
        try { engine.nextSolution(); return false; } catch (java.util.NoSuchElementException e) { return true; }
    }

    static String packet(int id, String data, boolean completedJoin) {
        String p = template.replace("<sequenceId>0</sequenceId>", "<sequenceId>" + id + "</sequenceId>");
        p = p.replace("<serviceName>null</serviceName>", "<serviceName>P4_Place</serviceName>");
        p = p.replace("<attributeValue>0</attributeValue>", "<attributeValue>" + data.replace("\"", "&quot;") + "</attributeValue>");
        if (completedJoin) p = p.replace("<lostEvents>0</lostEvents>", "<lostEvents>0</lostEvents><completedJoin>true</completedJoin>");
        return p.replace("<notAfter>0</notAfter>", "<notAfter>" + (System.currentTimeMillis() + 600_000) + "</notAfter>");
    }

    static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
        checks++;
    }
}
