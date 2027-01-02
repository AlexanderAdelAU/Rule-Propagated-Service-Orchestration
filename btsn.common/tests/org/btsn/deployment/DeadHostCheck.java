package org.btsn.deployment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One host does not answer: collection and workflow history still ask every other host, never ask that one again,
 * and name it with the reason. This class also stands in for the request generator: as a program, it notes the
 * request, answers as P2 being dead when it deploys, and stores a history reply for the host it was asked about.
 */
public final class DeadHostCheck {
    private static final String REQUESTS = "requests.txt";

    public static void main(String[] args) throws Exception {
        if (args.length > 0) { generator(List.of(args)); return; }

        Path monitor = Files.createTempDirectory("dead-host");
        Path receipts = monitor.resolve(CollectionReceipts.FOLDER);
        Path plan = monitor.resolve("hosts.properties");
        Files.writeString(plan, "hosts.list=P1,P2,P3\nhosts.first=P1\n");
        Map<String, String> a = new HashMap<>(Map.of("plan", plan.toString(), "classpath", System.getProperty("java.class.path"),
            "generator", DeadHostCheck.class.getName(), "operation", "collect", "version", "v999", "process", "p",
            "queryVersion", "v001", "dir", monitor.toString(), "receipts", receipts.toString(), "monitor", monitor.toString()));
        a.put("versions", "v001");
        a.put("limit", "20");

        HostLaunch.administer(a, false);
        check(asked(monitor).equals(List.of("P1 deploys", "P3")), "collection asked " + asked(monitor));
        for (String host : List.of("P1", "P3")) CollectionReceipts.stored(receipts, host + "_Place", "v001", "stored");
        Path database = Files.createDirectories(monitor.resolve("ServiceAnalysisDataBase"));
        a.put("database", database.toString());
        long start = System.currentTimeMillis();
        String failure = null;
        try { HostLaunch.settle(a); } catch (IllegalStateException e) { failure = e.getMessage(); }
        check(failure != null && failure.startsWith("COLLECTION INCOMPLETE") && failure.contains("P2: its host is not answering")
            && !failure.contains("P1") && !failure.contains("P3"), "the dead host alone is named: " + failure);
        check(System.currentTimeMillis() - start < 10000, "the dead host was waited for");
        check(CollectionReceipts.notCollected(receipts).equals(List.of("P2: its host is not answering")), "the analysis is told");

        Files.delete(monitor.resolve(REQUESTS));
        List<String> silent = new ArrayList<>();
        start = System.currentTimeMillis();
        List<String> missing = HostLaunch.historyRequest(a, 1000800, 1, List.of("v001"), true, false, silent);
        check(missing.equals(List.of("P2")) && silent.equals(List.of("P2")), "history without " + missing);
        check(asked(monitor).equals(List.of("P1 deploys", "P3")), "history asked " + asked(monitor));
        check(WorkflowHistory.replied(monitor, "1000800").equals(List.of("P1", "P3")), "the others' records are kept");
        missing = HostLaunch.historyRequest(a, 1000900, 1, List.of("v001"), false, false, silent);
        check(missing.equals(List.of("P2")) && asked(monitor).equals(List.of("P1 deploys", "P3", "P1", "P3")),
            "a later request asked the dead host again: " + asked(monitor));
        check(System.currentTimeMillis() - start < 15000, "the dead host was waited for");
        System.out.println("PASS: a dead host is named, and the other hosts' records are still gathered");
    }

    private static void generator(List<String> args) throws Exception {
        String host = args.get(args.indexOf("-service") + 1).replace("_CollectorService", "");
        boolean deploys = args.contains("-silent");
        Files.writeString(Path.of(REQUESTS), host + (deploys ? " deploys" : "") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        if (deploys) Files.writeString(Path.of(args.get(args.indexOf("-silent") + 1)), "P2_CollectorService\n");
        if (args.contains("-workflow"))
            WorkflowHistory.store(Path.of(""), "{\"host\":\"" + host + "\",\"workflow\":\"" + args.get(args.indexOf("-workflow") + 1)
                + "\",\"versions\":\"v001\",\"events\":[],\"calls\":[]}");
    }

    private static List<String> asked(Path monitor) throws Exception { return Files.readAllLines(monitor.resolve(REQUESTS)); }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
