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
 * - An operation's queue uses the active model buffers (QueueLimit), with the host default as fallback.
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
            queueSizedByInstalledVersions();
            completedJoinReleasesItsNumbers();
            expiredQueuedTokensNeverReachPlace();
            waitingJoinDeadlineWakesIdleOperation();
            routingMemoryTravelsWithTheToken();
            infrastructureGuardSelection();
            infrastructureFailureClassification();
            fullBufferHandoffDoesNotHoldQueueLock();
            bufferRefusalUsesVersionedRules();
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
        System.out.println("PASS: " + checks + " host runtime checks");
        System.exit(0);   // the reactor's receive threads would keep the JVM running
    }

    /** The real XML token carries independent, bounded JSON routing memory without touching business data. */
    static void routingMemoryTravelsWithTheToken() throws Exception {
        String original = managed(packet(1130001, "{}", false), "barber-origin");
        TreeMap<String,String> business = XPH.findMultipleXMLItems(original, "//joinAttribute/*");
        business.put("attributeValue", "{\"customer\":\"Alex & Co\"}");
        original = XPH.modifyMultipleXMLItems(original, "//joinAttribute/*", business);
        TreeMap<String,String> initial = XPH.findMultipleXMLItems(original, "//header/*");
        Map<String,String> originalData = XPH.findMultipleXMLItems(original, "//joinAttribute/*");
        RoutingMemory empty = RoutingMemory.read(initial);
        check(empty.attemptCount() == 0 && empty.lastOutcome() == null, "legacy token has no episode");
        RoutingMemory.clear(initial);
        check(!initial.containsKey(RoutingMemory.HEADER), "legacy header remains unchanged");
        RoutingMemory first = empty.recordFailure("P1_Place", "processToken", InfrastructureOutcome.BUFFER_FULL);
        check(empty.attemptCount() == 0 && first.attemptCount() == 1, "token memory is immutable");
        first.writeTo(initial);
        String forwarded = XPH.modifyMultipleXMLItems(original, "//header/*", initial);
        TreeMap<String,String> received = XPH.findMultipleXMLItems(forwarded, "//header/*");
        RoutingMemory memory = RoutingMemory.read(received);
        check(memory.attemptCount() == 1 && memory.lastOutcome() == InfrastructureOutcome.BUFFER_FULL, "JSON survives the actual XML envelope");
        check(!memory.canAttempt("P1_Place", "processToken") && memory.canAttempt("P2_Place", "processToken"), "avoid revisiting failed barber");
        check(memory.canAttempt("P1_Place", "otherOperation"), "operation is part of the logical destination");
        check(originalData.equals(XPH.findMultipleXMLItems(forwarded, "//joinAttribute/*")), "business input and notAfter unchanged");
        for (String key : List.of("sequenceId", "ruleBaseVersion", TokenNumbers.ORIGIN, ServiceThread.ALLOCATION_POOL))
            check(java.util.Objects.equals(initial.get(key), received.get(key)), "unchanged token identity/ownership: " + key);
        RoutingMemory second = memory.recordFailure("P2_Place", "processToken", InfrastructureOutcome.SERVICE_UNAVAILABLE);
        second.writeTo(received);
        String secondHop = XPH.modifyMultipleXMLItems(forwarded, "//header/*", received);
        TreeMap<String,String> after = XPH.findMultipleXMLItems(secondHop, "//header/*");
        RoutingMemory exhausted = RoutingMemory.read(after);
        check(exhausted.attemptCount() == 2 && exhausted.lastOutcome() == InfrastructureOutcome.SERVICE_UNAVAILABLE, "episode survives second hop");
        check(!exhausted.canAttempt("P1_Place", "processToken") && !exhausted.canAttempt("P2_Place", "processToken"), "two-barber cycle exhausted");
        boolean duplicateRejected = false;
        try { exhausted.recordFailure("P1_Place", "processToken", InfrastructureOutcome.BUFFER_FULL); }
        catch (IllegalStateException expected) { duplicateRejected = true; }
        check(duplicateRejected, "duplicate failed attempt cannot grow memory");
        check(secondHop.split("<routingMemory>", -1).length == 2, "one JSON header field after multiple hops");

        java.lang.reflect.Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        ServiceThread place = (ServiceThread) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, ServiceThread.class);
        place.headerMap = after;
        place.completeInvocation(null);
        check(RoutingMemory.read(after).attemptCount() == 2, "null invocation must not clear episode");
        place.completeInvocation(new ServiceHelper.ServiceResult("true", "String"));
        String success = XPH.modifyMultipleXMLItems(secondHop, "//header/*", after);
        RoutingMemory reset = RoutingMemory.read(XPH.findMultipleXMLItems(success, "//header/*"));
        check(reset.attemptCount() == 0 && reset.canAttempt("P1_Place", "processToken"), "success resets episode so normal loops can revisit nodes");
        check(originalData.equals(XPH.findMultipleXMLItems(success, "//joinAttribute/*")), "memory reset leaves business data and deadline intact");

        RoutingMemory bounded = RoutingMemory.empty();
        for (int i = 0; i < RoutingMemory.MAX_ATTEMPTS; i++)
            bounded = bounded.recordFailure("P" + i + "_Place", "processToken", InfrastructureOutcome.INVOCATION_FAILED);
        check(!bounded.canAttempt("another_Place", "processToken"), "routing memory has a finite bound");
        TreeMap<String,String> header = new TreeMap<>();
        bounded.writeTo(header);
        check(RoutingMemory.read(header).attemptCount() == RoutingMemory.MAX_ATTEMPTS, "bounded history round trip");
        for (String bad : List.of("not json", "[]", "{\"attemptedNodes\":[] , \"lastOutcome\":\"BUFFER_FULL\"}", "{\"attemptedNodes\":[{\"place\":\"P1\",\"operation\":\"x\"}],\"lastOutcome\":\"UNKNOWN\"}")) {
            header.put(RoutingMemory.HEADER, bad);
            boolean rejected = false;
            try { RoutingMemory.read(header); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "invalid memory never becomes a new routing episode");
        }
        check(InfrastructureOutcome.values().length == 4, "four reserved infrastructure outcomes");
    }

    /** Infrastructure outcomes select existing explicit T_out guards, never a business Otherwise or fork. */
    static void infrastructureGuardSelection() {
        long now = 1000, deadline = 2000;
        List<String> places = List.of("P2_Place", "P3_Place", "P4_Place");
        List<String> operations = List.of("processToken", "processToken", "processToken");
        List<Integer> guards = List.of(0);
        InfrastructureRouting.Decision first = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.BUFFER_FULL,
            "P1_Place", "processToken", now, deadline, places, operations, guards);
        check(first.routes() && first.index == 0 && first.memory.attemptCount() == 1, "explicit full-buffer guard routes once");
        check(!first.memory.canAttempt("P1_Place", "processToken"), "source recorded before selection");
        InfrastructureRouting.Decision second = InfrastructureRouting.authorize(first.memory, InfrastructureOutcome.BUFFER_FULL,
            "P2_Place", "processToken", now, deadline, List.of("P1_Place"), List.of("processToken"), List.of(0));
        check(!second.routes() && second.status == InfrastructureRouting.Status.EXHAUSTED && second.memory.attemptCount() == 2,
            "two-barber loop stops without returning to P1");
        InfrastructureRouting.Decision noGuard = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.SERVICE_TIMEOUT,
            "P1_Place", "processToken", now, deadline, places, operations, List.of());
        check(!noGuard.routes() && noGuard.status == InfrastructureRouting.Status.NO_EXPLICIT_GUARD, "Otherwise does not opt into infrastructure retry");
        InfrastructureRouting.Decision ambiguous = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.BUFFER_FULL,
            "P1_Place", "processToken", now, deadline, places, operations, List.of(0,1));
        check(!ambiguous.routes() && ambiguous.status == InfrastructureRouting.Status.AMBIGUOUS, "infrastructure outcome cannot fork");
        InfrastructureRouting.Decision expired = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.BUFFER_FULL,
            "P1_Place", "processToken", deadline+1, deadline, places, operations, guards);
        check(!expired.routes() && expired.status == InfrastructureRouting.Status.EXPIRED && expired.memory.attemptCount() == 0,
            "expired token is never redirected");
        InfrastructureRouting.Decision boundary = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.BUFFER_FULL,
            "P1_Place", "processToken", deadline, deadline, places, operations, guards);
        check(boundary.routes(), "same lifetime boundary as Scheduler");
        InfrastructureRouting.Decision self = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.BUFFER_FULL,
            "P1_Place", "processToken", now, deadline, List.of("P1_Place"), List.of("processToken"), List.of(0));
        check(!self.routes() && self.status == InfrastructureRouting.Status.EXHAUSTED, "self loop refused");
        InfrastructureRouting.Decision special = InfrastructureRouting.authorize(RoutingMemory.empty(), InfrastructureOutcome.INVOCATION_FAILED,
            "P1_Place", "processToken", now, deadline, List.of("TERMINATE"), List.of("TERMINATE"), List.of(0));
        check(!special.routes() && special.status == InfrastructureRouting.Status.UNSUPPORTED_DESTINATION, "initial alternate-service scope only");
        InfrastructureRouting.Decision repeated = InfrastructureRouting.authorize(first.memory, InfrastructureOutcome.BUFFER_FULL,
            "P1_Place", "processToken", now, deadline, places, operations, guards);
        check(!repeated.routes() && repeated.status == InfrastructureRouting.Status.EXHAUSTED, "repeated source fails closed");
    }

    static void infrastructureFailureClassification() {
        check(InfrastructureOutcome.fromInvocationFailure(new ServiceHelper.ServiceInvocationException("wrapped", new java.net.ConnectException("refused")))
            == InfrastructureOutcome.SERVICE_UNAVAILABLE, "typed connection failure");
        check(InfrastructureOutcome.fromInvocationFailure(new ServiceHelper.ServiceInvocationException("wrapped", new java.net.http.HttpConnectTimeoutException("connect")))
            == InfrastructureOutcome.SERVICE_UNAVAILABLE, "connection timeout did not establish connection");
        check(InfrastructureOutcome.fromInvocationFailure(new ServiceHelper.ServiceInvocationException("wrapped", new java.net.http.HttpTimeoutException("response")))
            == InfrastructureOutcome.SERVICE_TIMEOUT, "typed HTTP response timeout");
        check(InfrastructureOutcome.fromInvocationFailure(new ServiceHelper.ServiceInvocationException("wrapped", new java.net.SocketTimeoutException("response")))
            == InfrastructureOutcome.SERVICE_TIMEOUT, "typed socket timeout");
        check(InfrastructureOutcome.fromInvocationFailure(new ServiceHelper.ServiceInvocationException("wrapped", new IllegalStateException("timeout unavailable")))
            == InfrastructureOutcome.INVOCATION_FAILED, "never infer a safe transport failure from message text");
        check(InfrastructureOutcome.fromInvocationFailure(new ServiceHelper.ServiceInvocationException("wrapped", new InterruptedException("stop")))
            == InfrastructureOutcome.INVOCATION_FAILED, "interruption not automatically a timeout");
    }

    /**
     * A real reactor with three waiting slots. The fourth occupied customer has
     * already been dequeued for Place execution. A refused fifth token carries
     * its own complete packet to the T_out handoff, outside the queue lock.
     * The test handler stands in for the not-yet-connected publication path.
     */
    static void fullBufferHandoffDoesNotHoldQueueLock() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        java.lang.reflect.Field max = EventReactor.class.getDeclaredField("MAXQUEUE");
        max.setAccessible(true);
        max.setInt(reactor, 3);
        List<String> drops = new java.util.concurrent.CopyOnWriteArrayList<>();
        reactor.setDropHandler((id, at, reason) -> drops.add(id + " " + reason));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<EventReactor.BufferRefusal> captured = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            String active = packet(1140000, "{}", false);
            reactor.putScheduledToken(active);
            String executing = reactor.getScheduledToken().firstEntry().getValue();
            check(executing.contains("<sequenceId>1140000</sequenceId>") && reactor.getQueueSize() == 0,
                  "executing token already removed from T_in");
            for (int id : List.of(1140100,1140200,1140300)) reactor.putScheduledToken(packet(id, "{}", false));
            check(reactor.getQueueSize() == 3, "exactly three waiting while the Place has a token");
            int lost = reactor.getLostEvents();
            reactor.putScheduledToken(packet(1140400, "{}", false));
            check(drops.size() == 1 && drops.get(0).contains("queue was full"), "without a handler the old terminal drop holds");
            check(reactor.getLostEvents() == lost+1 && reactor.getQueueSize() == 3, "refusal consumes no waiting slot");
            reactor.setBufferFullHandler(refusal -> {
                captured.set(refusal);
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) return EventReactor.BufferDisposition.dropped("test handoff timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return EventReactor.BufferDisposition.dropped("test interrupted");
                }
                // A real guard-selection decision, with an explicit model rule.
                Map<String,String> header;
                try {
                    header = XPH.findMultipleXMLItems(refusal.packet, "//header/*");
                } catch (Exception invalid) {
                    throw new AssertionError("refused packet must remain readable", invalid);
                }
                InfrastructureRouting.Decision decision = InfrastructureRouting.authorize(RoutingMemory.read(header), refusal.outcome,
                    "P4_Place", "processToken", refusal.refusedAt, refusal.notAfter,
                    List.of("P5_Place"), List.of("processToken"), List.of(0));
                return decision.routes() ? EventReactor.BufferDisposition.forwarded() : EventReactor.BufferDisposition.dropped(decision.status.name());
            });
            String fifth = managed(packet(1140500, "{\"customer\":\"fifth\"}", false), "overflow-origin");
            Future<?> refusing = workers.submit(() -> { reactor.putScheduledToken(fifth); return null; });
            check(entered.await(10, TimeUnit.SECONDS), "Scheduler handed refused packet to T_out handler");
            EventReactor.BufferRefusal refusal = captured.get();
            check(refusal.packet.equals(fifth) && refusal.capacity == 3 && refusal.waiting == 3
                    && refusal.outcome == InfrastructureOutcome.BUFFER_FULL, "immutable complete refused packet and admission snapshot");
            check(!refusing.isDone(), "T_out handler is deliberately still working");
            Future<TreeMap<Long,String>> consuming = workers.submit(reactor::getScheduledToken);
            String next = consuming.get(5, TimeUnit.SECONDS).firstEntry().getValue();
            check(next.contains("<sequenceId>1140100</sequenceId>"), "Place can dequeue while overflow decision runs");
            reactor.putScheduledToken(packet(1140600, "{}", false));
            check(reactor.getQueueSize() == 3, "another token can fill the released slot while refusal remains independent");
            release.countDown();
            refusing.get(10, TimeUnit.SECONDS);
            check(drops.size() == 1 && reactor.getLostEvents() == lost+1, "a handled refusal is not recorded as a lost token");
            check(executing.contains("<sequenceId>1140000</sequenceId>"), "original executing packet unchanged");

            reactor.setBufferFullHandler(r -> {
                InfrastructureRouting.Decision d = InfrastructureRouting.authorize(RoutingMemory.empty(), r.outcome,
                    "P4_Place", "processToken", r.refusedAt, r.notAfter,
                    List.of("P5_Place"), List.of("processToken"), List.of());
                return d.routes() ? EventReactor.BufferDisposition.forwarded() : EventReactor.BufferDisposition.dropped(d.status.name());
            });
            reactor.putScheduledToken(packet(1140700, "{}", false));
            check(drops.size() == 2 && drops.get(1).contains("NO_EXPLICIT_GUARD"), "no explicit guard means terminal drop");
            reactor.setBufferFullHandler(r -> { throw new IllegalStateException("test routing failure"); });
            reactor.putScheduledToken(packet(1140800, "{}", false));
            check(drops.size() == 3 && drops.get(2).contains("queue was full"), "handler failure falls back to terminal drop");
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            reactor.setBufferFullHandler(r -> { calls.incrementAndGet(); return EventReactor.BufferDisposition.forwarded(); });
            String expired = packet(1140900, "{}", false).replaceAll("<notAfter>\\d+</notAfter>", "<notAfter>1</notAfter>");
            reactor.putScheduledToken(expired);
            check(calls.get() == 0 && drops.size() == 4 && drops.get(3).contains(ServiceThread.EXPIRED_REASON),
                  "expired overflow packet cannot route");
            reactor.putScheduledToken(packet(1140200, "{}", false));
            check(calls.get() == 0 && drops.size() == 4, "repeat delivery is not rerouted or recorded as a terminal failure");
            reactor.putScheduledToken(managed(packet(1140200, "{}", false), "conflicting-origin"));
            check(calls.get() == 0 && drops.size() == 5, "a conflicting queued number cannot be rerouted");
            check(reactor.getQueueSize() == 3, "refused tokens never occupy a buffer slot");
        } finally {
            release.countDown();
            workers.shutdownNow();
            reactor.shutdown();
        }
    }

    /** Exercise the production detached T_out context with real rule-engine facts.
     * These are unit-level rule fixtures, not a hand-authored live process model.
     * The publisher spy observes the actual packet constructed by the shared
     * publication path. Live UDP and Editor deployment are tested separately.
     */
    static void bufferRefusalUsesVersionedRules() throws Exception {
        Path root = Files.createTempDirectory("overflow-rule-check");
        Path folder = root.resolve("RuleFolder.v001/processToken");
        Files.createDirectories(folder);
        Path file = folder.resolve("Service.ruleml");
        boolean hadVersion = ServiceLoader.getRuleVersion("v001");
        List<String> packets = new ArrayList<>(), destinations = new ArrayList<>();
        EventPublisher publisher = new EventPublisher() {
            @Override public boolean publishServiceEvent(String place, String op, String packet,
                    String channel, String port, String version, String originalChannel) {
                destinations.add(place + "." + op + "@" + channel + ":" + port + "/" + version);
                packets.add(packet);
                return true;
            }
        };
        try {
            ServiceLoader.setRuleVersion("v001", true);
            String facts = "<Assert><Rulebase mapClosure=\"universal\">"
                + atom("NodeType","GatewayNode")
                + atom("serviceName","P4_Place","processToken","processToken","haircutResult","token","127.0.0.1","4004")
                + atom("canonicalBinding","processToken","haircutResult","token");
            String normal = atom("publishes","P6_Place","GATEWAY_NODE","processToken","127.0.0.1","ip0","4006","true");
            String overflow = atom("publishes","P5_Place","GATEWAY_NODE","processToken","127.0.0.1","ip0","4005","BUFFER_FULL");
            Files.writeString(file, facts + normal + overflow + "</Rulebase></Assert>");
            String packet = managed(packet(1150000, "{\"customer\":\"unchanged\"}", false), "rule-check")
                .replace("<ruleBaseVersion>0</ruleBaseVersion>", "<ruleBaseVersion>v001</ruleBaseVersion>")
                .replace("<operation>null</operation>", "<operation>processToken</operation>")
                .replace("<attributeName>0</attributeName>", "<attributeName>token</attributeName>");
            long deadline = Long.parseLong(XPH.findMultipleXMLItems(packet, "//joinAttribute/*").get("notAfter"));
            final int[] prepared = {0}, parsed = {0}, dispatched = {0};
            ServiceThread context = new ServiceThread(root.toString(), "P4_Place", "processToken", publisher, null) {
                @Override void preparePacket(String packet) throws Exception {
                    prepared[0]++;
                    super.preparePacket(packet);
                }
                @Override protected void parsePayLoad() {
                    parsed[0]++;
                    super.parsePayLoad();
                }
                @Override void processControlNode() {
                    dispatched[0]++;
                    super.processControlNode();
                }
            };
            EventReactor.BufferRefusal refusal = new EventReactor.BufferRefusal(packet, null, 3, 3, System.currentTimeMillis(), deadline);
            check(context.routeBufferRefusal(refusal).forwarded, "production T_out routes via explicit versioned rule");
            check(prepared[0] == 1 && parsed[0] == 1 && dispatched[0] == 1,
                  "refusal uses common packet preparation, parser and control dispatcher");
            check(destinations.equals(List.of("P5_Place.processToken@127.0.0.1:4005/v001")), "only model-selected destination is published: " + destinations);
            Map<String,String> header = XPH.findMultipleXMLItems(packets.get(0), "//header/*");
            check("1150000".equals(header.get("sequenceId")) && "rule-check".equals(header.get(TokenNumbers.ORIGIN))
                && "1".equals(header.get(ServiceThread.ALLOCATION_POOL)), "same token identity and ownership published");
            check(XPH.findMultipleXMLItems(packet, "//joinAttribute/*").equals(XPH.findMultipleXMLItems(packets.get(0), "//joinAttribute/*")),
                "original input name, business argument and lifetime preserved despite different declared output");
            check(!RoutingMemory.read(header).canAttempt("P4_Place","processToken"), "published token remembers refused source");
            // Removing only the model's overflow rule restores the original drop.
            Files.writeString(file, facts + normal + "</Rulebase></Assert>");
            check(!context.routeBufferRefusal(refusal).forwarded && packets.size() == 1, "no explicit rule, no further publication");
            // A different guard destination is determined solely by the revised rule base.
            Files.writeString(file, facts + normal + atom("publishes","P7_Place","GATEWAY_NODE","processToken","127.0.0.1","ip0","4007","BUFFER_FULL") + "</Rulebase></Assert>");
            check(context.routeBufferRefusal(refusal).forwarded && destinations.get(1).startsWith("P7_Place."), "changed propagated rule changes destination");
            // A visited destination cannot be taken even if the rule names it.
            TreeMap<String,String> remembered = XPH.findMultipleXMLItems(packet, "//header/*");
            RoutingMemory.empty().recordFailure("P7_Place","processToken",InfrastructureOutcome.BUFFER_FULL).writeTo(remembered);
            String rememberedPacket = XPH.modifyMultipleXMLItems(packet, "//header/*", remembered);
            check(!context.routeBufferRefusal(new EventReactor.BufferRefusal(rememberedPacket,null,3,3,System.currentTimeMillis(),deadline)).forwarded
                && packets.size() == 2, "visited alternate is not published");
        } finally {
            ServiceLoader.setRuleVersion("v001", hadVersion);
            publisher.shutdown();
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(p);
            }
        }
    }

    private static String atom(String relation, String... args) {
        StringBuilder xml = new StringBuilder("<Atom><Rel>").append(relation).append("</Rel>");
        for (String arg : args) xml.append("<Ind>").append(arg).append("</Ind>");
        return xml.append("</Atom>").toString();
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
     * The T_in's buffer from each version's rules sizes the operation's shared queue: the active versions' total,
     * or the host default if none declares a buffer. A version is active while its lease (the latest notAfter
     * of its tokens that reached the operation) has not passed. Reinstalling a version replaces its buffer.
     */
    static void queueSizedByInstalledVersions() throws Exception {
        QueueCapacity.clear();
        check(QueueCapacity.parse("<Atom><Rel>NodeType</Rel><Ind>EdgeNode</Ind></Atom><Atom><Rel>QueueLimit</Rel><Ind>10</Ind></Atom>") == 10,
              "QueueLimit is read from a rule fragment");
        check(QueueCapacity.parse("<Atom>\n\t<Rel> QueueLimit </Rel>\n\t<Ind> 7 </Ind></Atom>") == 7, "QueueLimit tolerates layout");
        check(QueueCapacity.parse("<Atom><Rel>NodeType</Rel><Ind>EdgeNode</Ind></Atom>") == null, "no QueueLimit: none");
        check(QueueCapacity.parse("<Atom><Rel>QueueLimit</Rel><Ind>0</Ind></Atom>") == null, "QueueLimit 0: none");
        check(QueueCapacity.parse("<Atom><Rel>QueueLimit</Rel><Ind>12345678901</Ind></Atom>") == null, "oversized QueueLimit: none");

        long now = 1_000_000L, later = now + 60_000;
        check(QueueCapacity.capacity("P9_Place", "op", 50, now) == 50, "no version installed: the host default");
        QueueCapacity.install("P9_Place", "op", "v001", 10);
        QueueCapacity.install("P9_Place", "op", "v002", 20);
        QueueCapacity.install("P9_Place", "op", "v003", 40);
        check(QueueCapacity.capacity("P9_Place", "op", 5, now) == 5, "installed but no token yet: buffers not counted");
        QueueCapacity.renew("P9_Place", "op", "v001", later);
        QueueCapacity.renew("P9_Place", "op", "v002", later);
        check(QueueCapacity.capacity("P9_Place", "op", 50, now) == 30, "10 + 20 active override the host default 50");
        QueueCapacity.renew("P9_Place", "op", "v003", later);
        check(QueueCapacity.capacity("P9_Place", "op", 50, now) == 70, "10 + 20 + 40 active: shared queue grows to 70");
        QueueCapacity.install("P9_Place", "op", "v003", 40);
        check(QueueCapacity.capacity("P9_Place", "op", 50, now) == 70, "reinstalling a version does not count it twice");
        QueueCapacity.install("P9_Place", "op", "v003", 5);
        check(QueueCapacity.capacity("P9_Place", "op", 30, now) == 35, "reinstalling a version replaces its buffer");
        QueueCapacity.install("P9_Place", "op", "v003", null);
        check(QueueCapacity.capacity("P9_Place", "op", 20, now) == 30, "a version reinstalled with no buffer leaves the total");
        check(QueueCapacity.capacity("P9_Place", "other", 50, now) == 50, "each operation has its own queue");

        // Leases: renewed to the latest notAfter, never shortened; a passed lease stops counting until the next token.
        QueueCapacity.renew("P9_Place", "op", "v001", now + 1_000);
        check(QueueCapacity.capacity("P9_Place", "op", 1, now + 30_000) == 30, "an earlier notAfter does not shorten a lease");
        QueueCapacity.renew("P9_Place", "op", "v002", later + 60_000);
        check(QueueCapacity.capacity("P9_Place", "op", 1, later) == 30, "a lease still counts at its own notAfter");
        check(QueueCapacity.capacity("P9_Place", "op", 1, later + 1) == 20, "v001's lease passed: only v002's 20 counts");
        check(QueueCapacity.capacity("P9_Place", "op", 1, later + 60_001) == 1, "every lease passed: back to the default");
        QueueCapacity.renew("P9_Place", "op", "v001", later + 200_000);
        check(QueueCapacity.capacity("P9_Place", "op", 1, later + 100_000) == 10, "v001's next token starts a new lease");

        QueueCapacity.install("P9_Place", "big", "v001", 999_999_999);
        QueueCapacity.install("P9_Place", "big", "v002", 999_999_999);
        QueueCapacity.renew("P9_Place", "big", "v001", later);
        QueueCapacity.renew("P9_Place", "big", "v002", later);
        check(QueueCapacity.capacity("P9_Place", "big", 50, now) == QueueCapacity.MAX_CAPACITY, "the total cannot overflow");

        // The build version's rules can already be in the host's rule folder when an operation starts.
        Path folder = Path.of("RuleFolder.vqc9", "opq");
        Files.createDirectories(folder);
        try {
            Files.writeString(folder.resolve("P9_Place" + RuleHandler.controlFileName),
                "<Atom><Rel>QueueLimit</Rel><Ind>60</Ind></Atom>");
            QueueCapacity.installFromRuleFolder("P9_Place", "opq", "vqc9");
            QueueCapacity.renew("P9_Place", "opq", "vqc9", later);
            check(QueueCapacity.capacity("P9_Place", "opq", 50, now) == 60, "a version's buffer is read from the rule folder");
            QueueCapacity.installFromRuleFolder("P9_Place", "opq", "vmissing");
            QueueCapacity.renew("P9_Place", "opq", "vmissing", later);
            check(QueueCapacity.capacity("P9_Place", "opq", 50, now) == 60, "a version with no rule folder adds nothing");
            QueueCapacity.install("P9_Place", "opq", "vqc9", 3);
            check(QueueCapacity.capacity("P9_Place", "opq", 50, now) == 3, "an unconfigured version does not restore the default floor");
            QueueCapacity.install("P9_Place", "opq", "vqc9", null);
            check(QueueCapacity.capacity("P9_Place", "opq", 50, now) == 50, "without any declared buffer use the default");
        } finally {
            Files.deleteIfExists(folder.resolve("P9_Place" + RuleHandler.controlFileName));
            Files.deleteIfExists(folder);
            Files.deleteIfExists(folder.getParent());
        }

        // The live queue: default 50; v001 needs 3 and v002 needs 2, each counting once its own tokens arrive.
        // This proves a model can reduce capacity, not merely increase it.
        QueueCapacity.clear();
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        List<String> reasons = new ArrayList<>();
        try {
            reactor.setDropHandler((tokenId, place, reason) -> reasons.add(reason));
            java.lang.reflect.Field hostDefault = EventReactor.class.getDeclaredField("MAXQUEUE");
            hostDefault.setAccessible(true);
            hostDefault.setInt(reactor, 50);
            reactor.setQueueOwner("P8_Place", "processToken");
            QueueCapacity.install("P8_Place", "processToken", "v001", 3);
            QueueCapacity.install("P8_Place", "processToken", "v002", 2);
            check(reactor.getMaxQueueCapacity() == 50, "versions installed, no tokens yet: the host default");
            for (int i = 0; i < 4; i++) reactor.putScheduledToken(versioned(packet(1100001 + i * 100, "{}", false), "v001"));
            check(reactor.getMaxQueueCapacity() == 3, "v001's tokens arrived: capacity 3");
            check(reactor.getQueueSize() == 3, "capacity 3: three admitted, the fourth turned away");
            check(reasons.size() == 1 && reasons.get(0).contains("(capacity 3)"), "the drop names the capacity used: " + reasons);
            for (int i = 0; i < 3; i++) reactor.putScheduledToken(versioned(packet(1110001 + i * 100, "{}", false), "v002"));
            check(reactor.getQueueSize() == 5, "v002's tokens arrived too: shared capacity 5");
            check(reasons.size() == 2 && reasons.get(1).contains("(capacity 5)"), "the next drop names the larger capacity: " + reasons);
            String expired = versioned(packet(1120001, "{}", false), "v003").replaceAll("<notAfter>[0-9]+</notAfter>", "<notAfter>1</notAfter>");
            QueueCapacity.install("P8_Place", "processToken", "v003", 50);
            reactor.putScheduledToken(expired);
            check(reactor.getMaxQueueCapacity() == 5, "an expired token starts no lease");
        } finally {
            reactor.shutdown();
            QueueCapacity.clear();
        }
    }

    static String versioned(String packet, String version) {
        return packet.replace("<ruleBaseVersion>0</ruleBaseVersion>", "<ruleBaseVersion>" + version + "</ruleBaseVersion>");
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

    /** A token valid at admission can expire before T_in takes it from the queue. */
    static void expiredQueuedTokensNeverReachPlace() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        List<String> drops = new java.util.concurrent.CopyOnWriteArrayList<>();
        reactor.setDropHandler((id, place, reason) -> drops.add(id + " " + reason));
        ExecutorService consumer = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r); t.setDaemon(true); return t;
        });
        try {
            long deadline = System.currentTimeMillis() + 2000;
            String expired = packet(1080001, "{}", false)
                .replaceAll("<notAfter>\\d+</notAfter>", "<notAfter>" + deadline + "</notAfter>")
                .replaceFirst("<sequenceId>", "<origin>before</origin><heldIds>1080001,1080002</heldIds><allocationPool>0</allocationPool><sequenceId>");
            reactor.putScheduledToken(expired);
            reactor.putScheduledToken(packet(1081000, "{}", false));
            check(reactor.getQueueSize() == 2 && drops.isEmpty(), "both tokens valid on admission");
            while (System.currentTimeMillis() <= deadline) Thread.sleep(5);
            Future<TreeMap<Long, String>> next = consumer.submit(reactor::getScheduledToken);
            String received = next.get(10, TimeUnit.SECONDS).firstEntry().getValue();
            check(received.contains("<sequenceId>1081000</sequenceId>"), "expired head skipped; live token delivered");
            check(drops.equals(List.of("1080001 " + ServiceThread.EXPIRED_REASON)), "expired token reported exactly once: " + drops);
            check(reactor.getQueueSize() == 0, "both queue entries removed");

            // Expiry releases held-number bookkeeping as well as the queue slot.
            reactor.putScheduledToken(managed(packet(1080002, "{}", false), "after"));
            check(reactor.getQueueSize() == 1 && drops.size() == 1, "held number no longer recorded in queue");
            check(reactor.getScheduledToken().firstEntry().getValue().contains("<sequenceId>1080002</sequenceId>"),
                  "new test packet is dequeued unchanged");

            // An all-expired queue must not return empty data or an expired token.
            deadline = System.currentTimeMillis() + 2000;
            reactor.putScheduledToken(packet(1082000, "{}", false)
                .replaceAll("<notAfter>\\d+</notAfter>", "<notAfter>" + deadline + "</notAfter>"));
            check(reactor.getQueueSize() == 1, "last token admitted before deadline");
            while (System.currentTimeMillis() <= deadline) Thread.sleep(5);
            Future<TreeMap<Long, String>> waiting = consumer.submit(reactor::getScheduledToken);
            long waitUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (drops.size() < 2 && System.nanoTime() < waitUntil) Thread.sleep(5);
            check(drops.equals(List.of("1080001 " + ServiceThread.EXPIRED_REASON, "1082000 " + ServiceThread.EXPIRED_REASON)),
                  "last expired token reported without another arrival: " + drops);
            check(!waiting.isDone() && reactor.getQueueSize() == 0, "consumer waits again when all entries expired");
            reactor.putScheduledToken(packet(1083000, "{}", false));
            check(waiting.get(10, TimeUnit.SECONDS).firstEntry().getValue().contains("<sequenceId>1083000</sequenceId>"),
                  "a later live arrival wakes the consumer normally");
        } finally {
            consumer.shutdownNow();
            reactor.shutdown();
        }
    }

    /** No partner is needed to wake the operation when its pending join expires. */
    @SuppressWarnings("unchecked")
    static void waitingJoinDeadlineWakesIdleOperation() throws Exception {
        java.lang.reflect.Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        ServiceThread place = (ServiceThread) unsafe.getClass().getMethod("allocateInstance", Class.class)
            .invoke(unsafe, ServiceThread.class);
        Map<String, Object> fields = new java.util.HashMap<>();
        for (String field : List.of("argValPriorityMap", "joinContributions", "waitingAtJoin", "missingJoinInputs", "joinExpectedCounts"))
            fields.put(field, new java.util.concurrent.ConcurrentHashMap<>());
        TreeMap<Integer, Long> deadlines = new TreeMap<>();
        fields.put("sequenceIDJoinWindow", deadlines);
        java.lang.reflect.Field loggerField = ServiceThread.class.getDeclaredField("logger");
        fields.put("logger", loggerField.getType().getMethod("getLogger", String.class).invoke(null, ServiceThread.class.getName()));
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            java.lang.reflect.Field field = ServiceThread.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(place, entry.getValue());
        }
        int expiredKey = 1100000, liveKey = 1100100;
        for (int key : List.of(expiredKey, liveKey)) {
            for (String name : List.of("argValPriorityMap", "joinContributions", "waitingAtJoin", "missingJoinInputs", "joinExpectedCounts")) {
                Object value = name.equals("joinContributions") ? new ArrayList<>() :
                    name.equals("argValPriorityMap") ? new java.util.concurrent.ConcurrentSkipListMap<>() :
                    name.equals("waitingAtJoin") ? new java.util.concurrent.ConcurrentHashMap<>(Map.of(key + 1, "waiting")) :
                    name.equals("missingJoinInputs") ? java.util.Set.of("partner") : 2;
                ((Map<Integer, Object>) fields.get(name)).put(key, value);
            }
        }
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        EventReactor reactor = new EventReactor("ip0", Integer.toString(port));
        try {
            long now = System.currentTimeMillis(), first = now + 100, second = now + 60000;
            deadlines.put(expiredKey, first);
            deadlines.put(liveKey, second);
            check(place.expireWaitingJoins(now) == first, "wake at earliest join deadline");
            check(reactor.getScheduledTokenUntil(first) == null, "idle reactor wakes for join deadline without another arrival");
            check(place.expireWaitingJoins(System.currentTimeMillis()) == second, "expired join removed; live join retained");
            for (String name : List.of("argValPriorityMap", "joinContributions", "waitingAtJoin", "missingJoinInputs", "joinExpectedCounts", "sequenceIDJoinWindow")) {
                Map<Integer, Object> map = (Map<Integer, Object>) fields.get(name);
                check(!map.containsKey(expiredKey) && map.containsKey(liveKey), "only expired join removed from " + name);
            }
            reactor.putScheduledToken(packet(1101000, "{}", false));
            check(reactor.getScheduledTokenUntil(second).firstEntry().getValue().contains("<sequenceId>1101000</sequenceId>"),
                  "live arrivals still wake the operation before its next deadline");
            check(place.expireWaitingJoins(second) == 0L, "last join expires; no pending deadline");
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
