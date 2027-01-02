package org.btsn.deployment;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Runs a launcher's phases on whichever hosts it lists, so a launcher names its hosts (hosts=P1,P3,P7)
 * instead of the build knowing P1 to P6. Every host is the same program (btsn.rpso.host) started as its node.
 *
 * Commands (arguments are name=value):
 *   plan        hosts=P1,P3 launch=launch.properties out=hosts.properties
 *               Which listed hosts start here: a host starts on this machine when its channel's address is this
 *               machine (or, with no place on it, when ip0 is), unless -Dpn.mode=local|remote says otherwise.
 *               Launchers written before hosts= existed list them as run.p1 ... properties; those count too.
 *   start       plan=hosts.properties runtime=dir template=btsn.rpso.host output=dir version=v001 classpath=...
 *               Starts each local host in runtime/Pn (beside the run's btsn.common), output in output/Pn_Place.out.txt,
 *               and waits; stopping this process stops them.
 *   initialise  plan=... classpath=... dir=... generator=class operation=... version=v999 process=...
 *   collect     plan=... classpath=... dir=... generator=class operation=... version=v999 process=... queryVersion=v001 delay=3
 *               [receipts=dir] [lifetime=300]
 *               Sends each host its administrative token (initialise also Monitor's), the first host's call deploying
 *               the process's rules. collect first clears Monitor's collection receipts (receipts=, when Monitor is local).
 *               lifetime: seconds a collection token lives, from its request until Monitor takes its reply from the
 *               queue. Give it settle's limit: a shorter one drops replies the launcher is still waiting for.
 *   history     plan=... classpath=... dir=... generator=class operation=collectWorkflowHistory version=v999 process=...
 *               workflow=1000800 versions=v001[,v002] monitor=dir [limit=60]
 *               Asks every host for the records it holds about one workflow (and its fork children) in the named
 *               versions, waits until Monitor has every host's reply, and prints the workflow's history. Read-only.
 *   history-audit  as history, with workflows=v001:10[,v002:10] in place of workflow= and versions=, and batch=100
 *               The history of every workflow named, each with its own version, asked batch workflows per request;
 *               the process is deployed once.
 *   drain       plan=hosts.properties runtime=dir monitor=dir quiet=5 expire1=120000 ... margin=5 [limit=N]
 *               Waits, after the last token is fired, until the workflows have finished: nothing written by this
 *               machine's hosts or Monitor for quiet seconds (every place visit and every hand-over to Monitor is
 *               written as it happens). At the latest it stops when every token's lifetime has run out (the longest
 *               expireN, in ms, plus margin seconds for a call in progress and clock differences): after that no
 *               token can still move, on any machine. limit, when given, stops it sooner.
 *   settle      database=dir quiet=6 limit=300 [receipts=dir plan=hosts.properties versions=v001,v002]
 *               Waits until Monitor has stored what every host's collector sent: a receipt for each host and version,
 *               then its database unchanged for quiet seconds. Fails, naming the hosts, if they are still missing at
 *               the limit, a collector reported an error or a reply was dropped. Without receipts=, only the quiet database is waited for.
 */
public final class HostLaunch {
    private HostLaunch() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Expected: plan|start|initialise|collect name=value ...");
        Map<String, String> a = new LinkedHashMap<>();
        for (int i = 1; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            if (eq < 0) throw new IllegalArgumentException("Expected name=value: " + args[i]);
            a.put(args[i].substring(0, eq), args[i].substring(eq + 1));
        }
        switch (args[0]) {
            case "plan": plan(a); break;
            case "start": start(a); break;
            case "initialise": administer(a, true); break;
            case "collect": administer(a, false); break;
            case "history": history(a); break;
            case "history-audit": historyAudit(a); break;
            case "drain": drain(a); break;
            case "settle": settle(a); break;
            default: throw new IllegalArgumentException("Unknown command: " + args[0]);
        }
    }

    /** The hosts named by hosts=, or by run.pN properties when hosts= is empty, in node order. */
    static List<String> listed(String hosts, Properties system) {
        if (hosts != null && !hosts.trim().isEmpty() && !hosts.contains("${")) return HostAdministration.hosts(hosts);
        TreeSet<Integer> numbers = new TreeSet<>();
        for (String name : system.stringPropertyNames())
            if (name.matches("run\\.p\\d+") && !"false".equalsIgnoreCase(system.getProperty(name)))
                numbers.add(Integer.parseInt(name.substring(5)));
        if (numbers.isEmpty()) throw new IllegalArgumentException("The launcher lists no hosts: set hosts, for example <property name=\"hosts\" value=\"P1,P2\"/>");
        StringBuilder list = new StringBuilder();
        for (int n : numbers) list.append(list.length() == 0 ? "" : ",").append("P").append(n);
        return HostAdministration.hosts(list.toString());
    }

    static void plan(Map<String, String> a) throws Exception {
        List<String> hosts = listed(a.get("hosts"), System.getProperties());
        Properties launch = load(Path.of(required(a, "launch")));
        List<String> local = new ArrayList<>(), remote = new ArrayList<>();
        for (String host : hosts) {
            String key = host.toLowerCase(Locale.ROOT);
            String mode = System.getProperty(key + ".mode", "auto");
            boolean here;
            if ("local".equals(mode)) here = true;
            else if ("remote".equals(mode)) here = false;
            else if ("auto".equals(mode)) here = launch.containsKey(key + ".channel")
                ? launch.containsKey(key + ".channel.is.local") : launch.containsKey("ip0.is.local");
            else throw new IllegalArgumentException("Invalid " + key + ".mode '" + mode + "'; use auto, local or remote.");
            (here ? local : remote).add(host);
            String address = launch.getProperty(key + ".address", launch.getProperty("ip0.address", ""));
            System.out.println(host + ": " + (here ? "local" : "remote") + " (requested " + mode + "; " + address + ")");
        }
        Properties plan = new Properties();
        plan.setProperty("hosts.list", String.join(",", hosts));
        plan.setProperty("hosts.first", hosts.get(0));
        plan.setProperty("hosts.local", String.join(",", local));
        plan.setProperty("hosts.remote", String.join(",", remote));
        if (!remote.isEmpty()) plan.setProperty("remote.hosts.present", "true");
        Path out = Path.of(required(a, "out")).toAbsolutePath();
        Files.createDirectories(out.getParent());
        try (Writer w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) { plan.store(w, "Hosts of this run"); }
    }

    static void start(Map<String, String> a) throws Exception {
        Properties plan = load(Path.of(required(a, "plan")));
        Path runtime = Path.of(required(a, "runtime")), template = Path.of(required(a, "template")), output = Path.of(required(a, "output"));
        for (String host : split(plan.getProperty("hosts.remote", ""))) System.out.println("  [" + host + "] Skipping - running on remote host");
        List<Process> started = new ArrayList<>();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { for (Process p : started) p.destroy(); }));
        for (String host : split(plan.getProperty("hosts.local", ""))) {
            Path work = workingFolder(runtime, template, host);
            File log = output.resolve(host + "_Place.out.txt").toFile();
            List<String> command = new ArrayList<>(List.of(java(), "-cp", required(a, "classpath"), "org.btsn.handlers.ServiceLoader",
                work.toString(), "-version", required(a, "version"), "-node", host));
            started.add(new ProcessBuilder(command).directory(work.toFile()).redirectErrorStream(true).redirectOutput(log).start());
            System.out.println("  [" + host + "] started in " + work + ", output " + log);
        }
        int failed = 0;
        for (Process p : started) if (p.waitFor() != 0) failed++;
        if (failed > 0) throw new IllegalStateException(failed + " host(s) stopped with an error; see their Pn_Place.out.txt");
    }

    /** runtime/P7, beside the run's btsn.common: the host's configuration, its rule folders and its database. */
    static Path workingFolder(Path runtime, Path template, String host) throws IOException {
        Path work = runtime.resolve(host);
        for (String folder : List.of("ServiceLoaderQueries", "resources", "PayLoad")) {
            Path from = template.resolve(folder);
            if (!Files.isDirectory(from)) continue;
            try (Stream<Path> files = Files.walk(from)) {
                for (Path file : (Iterable<Path>)files::iterator) {
                    Path to = work.resolve(folder).resolve(from.relativize(file).toString());
                    if (Files.isDirectory(file)) Files.createDirectories(to);
                    else Files.copy(file, to, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return work;
    }

    static void administer(Map<String, String> a, boolean initialise) throws Exception {
        Properties plan = load(Path.of(required(a, "plan")));
        List<String> hosts = split(plan.getProperty("hosts.list", ""));
        String first = plan.getProperty("hosts.first", "");
        long delay = Long.parseLong(a.getOrDefault("delay", "0"));
        if (!initialise && a.containsKey("receipts")) CollectionReceipts.clear(Path.of(a.get("receipts")));
        // The first host's call deploys the process to every host: it finds the hosts that do not answer.
        Set<String> silent = new TreeSet<>();
        if (!initialise) hosts.sort(Comparator.comparing((String host) -> !host.equals(first)));
        for (String host : hosts) {
            String service = host + (initialise ? "_InitializationService" : "_CollectorService");
            if (silent.contains(host)) continue;
            if (!initialise) System.out.println("Collecting from " + service + "...");
            silent.addAll(run(a, service, HostAdministration.sequence(host), !host.equals(first), initialise));
            if (host.equals(first))
                for (String dead : silent) {
                    System.out.println("No records from " + dead + ": " + SILENT + ". Collecting from the others.");
                    if (a.containsKey("receipts")) CollectionReceipts.failed(Path.of(a.get("receipts")), dead + "_Place", SILENT);
                }
            if (delay > 0) Thread.sleep(delay * 1000);
        }
        if (initialise) run(a, "Monitor_InitializationService", HostAdministration.monitorSequence(), true, true);
    }

    /** One workflow's history: each host's records about it, gathered by a token and assembled by Monitor. */
    static void history(Map<String, String> a) throws Exception {
        int token = Integer.parseInt(required(a, "workflow").trim());
        String versions = a.getOrDefault("versions", "").trim();
        if (versions.isEmpty()) versions = org.btsn.constants.VersionConstants.getVersionFromSequenceId(token);
        List<String> missing = historyRequest(a, token, 1, split(versions), true, true, new ArrayList<>());
        if (!missing.isEmpty())
            throw new IllegalStateException("No reply from " + String.join(", ", missing)
                + ": are those hosts running? The report above covers only the hosts that replied.");
    }

    /**
     * Every workflow of a run, one history each (workflows=v001:10,v002:10 - the first 10 workflows of each version,
     * each requested with its own version only), asked batch=100 consecutive workflows per request. The process is
     * deployed once. Compare the histories with Monitor's collected records afterwards, once the hosts are stopped
     * (WorkflowHistoryAudit).
     */
    static void historyAudit(Map<String, String> a) throws Exception {
        boolean deploy = true;
        int batch = Integer.parseInt(a.getOrDefault("batch", "100").trim());
        if (batch < 1) throw new IllegalArgumentException("batch is at least 1: " + batch);
        int requested = 0, incomplete = 0, requests = 0;
        Set<String> without = new TreeSet<>();
        List<String> silent = new ArrayList<>();
        for (String item : split(required(a, "workflows"))) {
            String[] part = item.split(":");
            if (part.length != 2) throw new IllegalArgumentException("Expected version:count, for example v001:10: " + item);
            int base = org.btsn.constants.VersionConstants.getWorkflowBase(part[0]);
            int total = Integer.parseInt(part[1]);
            for (int n = 0; n < total; n += batch) {
                int count = Math.min(batch, total - n);
                List<String> missing = historyRequest(a, base + n * org.btsn.constants.VersionConstants.TOKEN_INCREMENT,
                    count, List.of(part[0]), deploy, false, silent);
                without.addAll(missing);
                deploy = false;
                requests++;
                requested += count;
                if (!missing.isEmpty()) incomplete += count;
            }
        }
        System.out.println("Requested " + requested + " workflow histories in " + requests + " requests"
            + (incomplete == 0 ? "; every host replied to each." : "; " + incomplete + " without a reply from " + String.join(", ", without) + "."));
        if (incomplete > 0) throw new IllegalStateException(incomplete + " histories are incomplete: are all the hosts running?");
    }

    /**
     * Sends one history request (count consecutive workflows from token) to every host and waits for their replies.
     * Returns the hosts that did not reply. The request that deploys adds the hosts that do not answer at all to
     * silent; those are not asked, nor waited for, by it or by later requests given the same list.
     */
    static List<String> historyRequest(Map<String, String> a, int token, int count, List<String> versions, boolean deploy,
                                       boolean print, List<String> silent) throws Exception {
        Properties plan = load(Path.of(required(a, "plan")));
        List<String> hosts = split(plan.getProperty("hosts.list", ""));
        String first = plan.getProperty("hosts.first", "");
        WorkflowHistory.Request request = WorkflowHistory.parse(WorkflowHistory.token(token, count, versions));
        if (request == null) throw new IllegalArgumentException("Versions are named v001, v002, ...: " + versions);
        Path monitor = Path.of(required(a, "monitor"));
        for (String workflow : request.workflows()) WorkflowHistory.clear(monitor, workflow);
        // Monitor files a run's reply workflow by workflow, so the last one shows the host's reply is complete.
        String last = request.workflows().get(request.count - 1);
        // Each request takes a fresh token number in each host's administrative block, so a host never mistakes it
        // for an earlier request (or for the run's collection, which uses the block's first number).
        int round = nextRound(monitor);
        // A request's token lives as long as its reply is waited for: one that expired sooner would drop the reply.
        long limit = Long.parseLong(a.getOrDefault("limit", "60")) * 1000;
        System.out.println("Workflow history of " + request.name() + " (" + String.join(",", request.versions) + ") from "
            + String.join(", ", hosts) + "...");
        List<String> asked = new ArrayList<>(hosts);
        asked.sort(Comparator.comparing((String host) -> !host.equals(first)));   // the first host's call deploys
        for (String host : asked) {
            if (silent.contains(host)) continue;
            List<String> command = new ArrayList<>(List.of(java(), "-cp", required(a, "classpath"), required(a, "generator"),
                "-service", host + "_CollectorService", "-operation", required(a, "operation"), "-version", required(a, "version"),
                "-process", required(a, "process"), "-queryVersion", String.join(",", request.versions),
                "-workflow", Integer.toString(request.workflow), "-count", Integer.toString(request.count), "-sequenceId", Integer.toString(HostAdministration.sequence(host) + round * 100),
                "-expire", Long.toString(limit)));
            Path unanswered = deploy && host.equals(first) ? Files.createTempFile("silent-hosts", ".txt") : null;
            if (unanswered == null) command.add("-skipDeploy");
            else { command.add("-silent"); command.add(unanswered.toString()); }
            ProcessBuilder builder = new ProcessBuilder(command).directory(new File(required(a, "dir")));
            if (print) builder.inheritIO(); else builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            int exit = builder.start().waitFor();
            if (exit != 0) throw new IllegalStateException(host + " history request failed (exit " + exit + ")");
            for (String dead : silentHosts(unanswered)) {
                silent.add(dead);
                System.out.println("No records from " + dead + ": " + SILENT + ". Asking the others.");
            }
        }
        List<String> expected = new ArrayList<>(hosts);
        expected.removeAll(silent);
        long start = System.currentTimeMillis();
        List<String> replied = WorkflowHistory.replied(monitor, last);
        while (!replied.containsAll(expected) && System.currentTimeMillis() - start < limit) {
            Thread.sleep(200);
            replied = WorkflowHistory.replied(monitor, last);
        }
        Path report = monitor.resolve(WorkflowHistory.FOLDER).resolve(last + ".txt");
        List<String> missing = new ArrayList<>(hosts);
        missing.removeAll(replied);
        if (print) {
            // From the replies themselves: Monitor may still be rebuilding its report with the last one.
            Path replies = monitor.resolve(WorkflowHistory.FOLDER).resolve(last);
            if (Files.isDirectory(replies)) System.out.println("\n" + WorkflowHistory.report(replies));
            System.out.println("Report: " + report.toAbsolutePath());
        }
        return missing;
    }

    /** 1 to 99, one more than the last history request's (kept in Monitor's WorkflowHistory folder). */
    static int nextRound(Path monitor) throws IOException {
        Path counter = monitor.resolve(WorkflowHistory.FOLDER).resolve("requests.count");
        Files.createDirectories(counter.getParent());
        int last = 0;
        try { last = Integer.parseInt(Files.readString(counter).trim()); } catch (IOException | NumberFormatException none) { }
        int next = last % 99 + 1;
        Files.writeString(counter, Integer.toString(next));
        return next;
    }

    private static final String SILENT = "its host is not answering";

    /** Returns the hosts that did not answer, when this call deployed the collection process. */
    private static List<String> run(Map<String, String> a, String service, int sequence, boolean skipDeploy, boolean initialise) throws Exception {
        List<String> command = new ArrayList<>(List.of(java(), "-cp", required(a, "classpath"), required(a, "generator"),
            "-service", service, "-operation", required(a, "operation"), "-version", required(a, "version"),
            "-process", required(a, "process")));
        if (!initialise) { command.add("-queryVersion"); command.add(required(a, "queryVersion")); }
        command.add("-sequenceId"); command.add(Integer.toString(sequence));
        if (initialise) { command.add("-tokens"); command.add("1"); }
        else if (a.containsKey("lifetime")) {
            command.add("-expire"); command.add(Long.toString(Long.parseLong(a.get("lifetime").trim()) * 1000));
        }
        Path silent = initialise || skipDeploy ? null : Files.createTempFile("silent-hosts", ".txt");
        if (skipDeploy) command.add("-skipDeploy");
        else if (silent != null) { command.add("-silent"); command.add(silent.toString()); }
        int exit = new ProcessBuilder(command).directory(new File(required(a, "dir"))).inheritIO().start().waitFor();
        if (exit != 0) throw new IllegalStateException(service + " " + (initialise ? "initialisation" : "collection") + " failed (exit " + exit + ")");
        return silentHosts(silent);
    }

    /** The hosts (P4) of the services (P4_CollectorService) the deployment listed as not answering. */
    private static List<String> silentHosts(Path file) throws IOException {
        List<String> hosts = new ArrayList<>();
        if (file == null) return hosts;
        for (String service : Files.readAllLines(file)) if (!service.isBlank()) hosts.add(service.trim().replaceFirst("_.*$", ""));
        Files.deleteIfExists(file);
        return hosts;
    }

    /**
     * The workflows have finished when nothing moves: no host on this machine and no Monitor has written a record
     * for quiet seconds. Hosts on other machines cannot be watched from here; a token spends at most one service
     * call there before it returns or ends, so quiet should be longer than the slowest service.
     */
    static void drain(Map<String, String> a) throws Exception {
        Properties plan = load(Path.of(required(a, "plan")));
        Path runtime = Path.of(required(a, "runtime"));
        List<Path> watched = new ArrayList<>();
        for (String host : split(plan.getProperty("hosts.local", ""))) watched.add(runtime.resolve(host).resolve("ServiceAnalysisDataBase"));
        if (a.containsKey("monitor")) watched.add(Path.of(a.get("monitor")));
        List<String> remote = split(plan.getProperty("hosts.remote", ""));
        long quiet = Long.parseLong(a.getOrDefault("quiet", "5")) * 1000;
        long lifetime = 0;
        for (Map.Entry<String, String> e : a.entrySet()) if (e.getKey().startsWith("expire")) lifetime = Math.max(lifetime, Long.parseLong(e.getValue()));
        if (lifetime == 0) lifetime = 120000;
        long expiry = lifetime + Long.parseLong(a.getOrDefault("margin", "5")) * 1000;
        boolean capped = a.containsKey("limit") && Long.parseLong(a.get("limit")) * 1000 < expiry;
        long limit = capped ? Long.parseLong(a.get("limit")) * 1000 : expiry;
        System.out.println("Waiting for the workflows to finish: until nothing moves for " + quiet / 1000 + " s, at most " + limit / 1000 + " s"
            + (capped ? " (workflow.completion.seconds)" : " (when every token's lifetime has run out)")
            + (remote.isEmpty() ? "." : "; " + String.join(", ", remote) + " on other machines: not watched."));
        long start = System.currentTimeMillis(), last = latestChange(watched), lastActivity = start, quietSince = start;
        while (System.currentTimeMillis() - start < limit) {
            Thread.sleep(500);
            long now = latestChange(watched);
            if (now != last) { last = now; lastActivity = quietSince = System.currentTimeMillis(); }
            else if (System.currentTimeMillis() - quietSince >= quiet) {
                System.out.printf(Locale.ROOT, "WORKFLOWS FINISHED: last activity %.1f s after the last token; nothing has moved for %d s.%n",
                    (lastActivity - start) / 1000.0, quiet / 1000);
                return;
            }
        }
        if (capped) System.out.println("WORKFLOWS STILL RUNNING at the " + limit / 1000 + " s limit (workflow.completion.seconds); collecting now."
            + " For an open process, raise it if the analysis shows unfinished workflows.");
        else System.out.println("TOKEN LIFETIMES RUN OUT after " + limit / 1000 + " s: no token can still move; collecting now."
            + " A closed net stops here; tokens dropped on the way are reported as expired in the analysis.");
    }

    private static long latestChange(List<Path> folders) throws IOException {
        long latest = 0;
        for (Path folder : folders) latest = Math.max(latest, latestChange(folder));
        return latest;
    }

    /**
     * Collection ends when Monitor has stored every host's records: a receipt for each host and version collected
     * (when receipts= is given), then its database unchanged for quiet seconds.
     */
    static void settle(Map<String, String> a) throws Exception {
        Path database = Path.of(required(a, "database"));
        long quiet = Long.parseLong(a.getOrDefault("quiet", "6")) * 1000, limit = Long.parseLong(a.getOrDefault("limit", "300")) * 1000;
        long start = System.currentTimeMillis();
        if (a.containsKey("receipts")) {
            Path receipts = Path.of(a.get("receipts"));
            List<String> hosts = split(load(Path.of(required(a, "plan"))).getProperty("hosts.list", ""));
            List<String> versions = split(required(a, "versions"));
            List<String> missing = CollectionReceipts.missing(receipts, hosts, versions);
            List<String> reported = new ArrayList<>();
            while (!missing.isEmpty() && System.currentTimeMillis() - start < limit) {
                Thread.sleep(500);
                missing = CollectionReceipts.missing(receipts, hosts, versions);
                for (String host : hosts)
                    if (!reported.contains(host) && missing.stream().noneMatch(m -> m.startsWith(host + " "))) {
                        reported.add(host);
                        String failure = CollectionReceipts.failure(receipts, host);
                        System.out.println((failure == null ? "Monitor has stored " + host + "'s records" : "No records from " + host + ": " + failure)
                            + " (" + (System.currentTimeMillis() - start) / 1000 + " s).");
                    }
            }
            List<String> failures = CollectionReceipts.failures(receipts, hosts);
            if (!missing.isEmpty() || !failures.isEmpty()) {
                List<String> without = new ArrayList<>(failures);
                for (String host : missing) without.add(host + ": Monitor had not stored its records after " + limit / 1000 + " s");
                CollectionReceipts.notCollected(receipts, without);
                StringBuilder why = new StringBuilder("COLLECTION INCOMPLETE");
                if (!missing.isEmpty()) why.append(" after ").append(limit / 1000).append(" s: Monitor has not stored the records of ")
                    .append(String.join(", ", missing)).append(" (raise collection.limit.seconds for a large or slow run)");
                if (!failures.isEmpty()) why.append(missing.isEmpty() ? ": " : "; ").append("collectors failed - ").append(String.join("; ", failures));
                if (failures.stream().anyMatch(f -> f.contains("expired"))) why.append(" (a collection token lives collection.limit.seconds)");
                throw new IllegalStateException(why.toString());
            }
            System.out.println("Monitor has stored every host's records (" + String.join(", ", hosts) + "; " + String.join(", ", versions)
                + ") after " + (System.currentTimeMillis() - start) / 1000 + " s.");
        }
        long last = latestChange(database), quietSince = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < limit) {
            Thread.sleep(1000);
            long now = latestChange(database);
            if (now != last) { last = now; quietSince = System.currentTimeMillis(); }
            else if (System.currentTimeMillis() - quietSince >= quiet) {
                System.out.println("Monitor has stored the collected records (" + (System.currentTimeMillis() - start) / 1000 + " s).");
                return;
            }
        }
        System.out.println("Monitor was still writing after " + limit / 1000 + " s; the analysis may miss its last records.");
    }

    private static long latestChange(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return 0;
        try (Stream<Path> files = Files.walk(folder)) {
            return files.mapToLong(p -> p.toFile().lastModified()).max().orElse(0);
        }
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static List<String> split(String list) {
        List<String> items = new ArrayList<>();
        for (String s : list.split(",")) if (!s.trim().isEmpty()) items.add(s.trim());
        return items;
    }

    private static Properties load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
        return p;
    }

    private static String required(Map<String, String> a, String name) {
        String value = a.get(name);
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("Missing " + name + "=");
        return value;
    }
}
