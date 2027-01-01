package org.btsn.derby.Analysis;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.btsn.deployment.WorkflowHistory;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

/**
 * Checks each workflow history against Monitor's collected records, the run's central view after the fact.
 *
 * For every history in Monitor's WorkflowHistory folder, every transition event (token, transition, time, type) and
 * every service call (token, operation, arrival) that the collection stored must appear in the history,
 * which the hosts gave from their own records. A collected record missing from a history fails the audit. Records
 * the history has and the collection does not are listed by kind: the collection reads only each place's own
 * transitions, the history every record of the workflow's tokens. Calls are matched without the service name:
 * Monitor stores the version in that column (MonitorService.writeServiceContribution), which the token already gives.
 *
 * Run with Monitor stopped (its database is then free), in Monitor's folder:
 *   java ... org.btsn.derby.Analysis.WorkflowHistoryAudit [monitor-folder] [run-name]
 * Besides the printed table it writes WorkflowHistory/audit.csv, one row per workflow, for charts and tables.
 */
public final class WorkflowHistoryAudit {
    private WorkflowHistoryAudit() { }

    public static void main(String[] args) throws Exception {
        Path monitor = Path.of(args.length > 0 ? args[0] : "");
        String run = args.length > 1 ? args[1] : "";
        int failures = audit(monitor, run, System.out::println);
        System.exit(failures == 0 ? 0 : 1);
    }

    interface Out { void println(String s); }

    /** Audits every history in the folder; returns how many workflows lack a collected record. */
    static int audit(Path monitor, String run, Out out) throws Exception {
        Path folder = monitor.resolve(WorkflowHistory.FOLDER);
        List<Path> workflows = new ArrayList<>();
        if (Files.isDirectory(folder))
            try (Stream<Path> s = Files.list(folder)) {
                s.filter(Files::isDirectory).filter(p -> p.getFileName().toString().matches("\\d+")).sorted().forEach(workflows::add);
            }
        if (workflows.isEmpty()) {
            out.println("No workflow histories in " + folder.toAbsolutePath() + ": request them first (ant history-audit).");
            return 1;
        }
        int failures = 0, collectedTotal = 0, historyTotal = 0, emptyBoth = 0;
        Map<String, Integer> extraKinds = new TreeMap<>();
        StringBuilder csv = new StringBuilder("run,workflow,versions,hosts_replied,collected_events,history_events,missing_events,"
            + "collected_calls,history_calls,missing_calls,extra_events,extra_kinds\n");
        try (Connection db = DriverManager.getConnection("jdbc:derby:" + monitor.resolve("ServiceAnalysisDataBase"))) {
            out.println(String.format("%-10s %-6s %10s %10s %8s %10s   %s", "Workflow", "Hosts", "Collected", "History", "Missing",
                "Calls", "Extra in history (by kind)"));
            for (Path wf : workflows) {
                List<JSONObject> replies = replies(wf);
                Set<String> history = new LinkedHashSet<>(), historyCalls = new LinkedHashSet<>();
                Map<String, String> kindOf = new TreeMap<>();
                List<String> versions = new ArrayList<>();
                for (JSONObject r : replies) {
                    for (String v : String.valueOf(r.get("versions")).split(",")) if (!v.isEmpty() && !versions.contains(v)) versions.add(v);
                    for (Object o : array(r, "events")) {
                        JSONObject e = (JSONObject)o;
                        String key = event(text(e, "tokenId"), text(e, "transitionId"), text(e, "timestamp"), text(e, "eventType"));
                        history.add(key);
                        kindOf.put(key, text(e, "eventType") + " at " + text(e, "transitionId").replaceAll("\\d+", "n"));
                    }
                    for (Object o : array(r, "calls")) {
                        JSONObject c = (JSONObject)o;
                        historyCalls.add(call(text(c, "sequenceID"), text(c, "operation"), text(c, "arrivalTime")));
                    }
                }
                WorkflowHistory.Request request = WorkflowHistory.parse(WorkflowHistory.token(Integer.parseInt(wf.getFileName().toString()), versions));
                Set<String> collected = new LinkedHashSet<>(), collectedCalls = new LinkedHashSet<>();
                for (String v : request.versions) {
                    try (PreparedStatement ps = db.prepareStatement("SELECT tokenId, transitionId, timestamp, eventType FROM "
                            + "CONSOLIDATED_TRANSITION_FIRINGS WHERE tokenId >= ? AND tokenId < ?")) {
                        ps.setLong(1, request.workflowIn(v)); ps.setLong(2, request.endIn(v));
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) collected.add(event(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)));
                        }
                    }
                    try (PreparedStatement ps = db.prepareStatement("SELECT sequenceID, operation, arrivalTime FROM "
                            + "SERVICECONTRIBUTION WHERE sequenceID >= ? AND sequenceID < ?")) {
                        ps.setLong(1, request.workflowIn(v)); ps.setLong(2, request.endIn(v));
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) collectedCalls.add(call(rs.getString(1), rs.getString(2), rs.getString(3)));
                        }
                    }
                }
                Set<String> missing = new LinkedHashSet<>(collected); missing.removeAll(history);
                Set<String> missingCalls = new LinkedHashSet<>(collectedCalls); missingCalls.removeAll(historyCalls);
                Map<String, Integer> extra = new TreeMap<>();
                for (String key : history) if (!collected.contains(key)) extra.merge(kindOf.get(key), 1, Integer::sum);
                extra.forEach((k, n) -> extraKinds.merge(k, n, Integer::sum));
                collectedTotal += collected.size(); historyTotal += history.size();
                if (collected.isEmpty() && history.isEmpty()) emptyBoth++;
                boolean failed = !missing.isEmpty() || !missingCalls.isEmpty();
                if (failed) failures++;
                out.println(String.format("%-10s %-6d %10d %10d %8s %10s   %s", wf.getFileName(), replies.size(), collected.size(), history.size(),
                    missing.size() + missingCalls.size() == 0 ? "0" : (missing.size() + missingCalls.size()) + " !",
                    collectedCalls.size() + "/" + historyCalls.size(), extra.isEmpty() ? "-" : extra.toString()));
                int extraCount = 0;
                for (int n : extra.values()) extraCount += n;
                csv.append(quote(run)).append(',').append(wf.getFileName()).append(',').append(quote(String.join(" ", request.versions)))
                   .append(',').append(replies.size()).append(',').append(collected.size()).append(',').append(history.size())
                   .append(',').append(missing.size()).append(',').append(collectedCalls.size()).append(',').append(historyCalls.size())
                   .append(',').append(missingCalls.size()).append(',').append(extraCount).append(',')
                   .append(quote(extra.isEmpty() ? "" : extra.toString().replaceAll("[{}]", ""))).append('\n');
                for (String m : missing) out.println("           missing from history: event " + m);
                for (String m : missingCalls) out.println("           missing from history: call " + m);
            }
        }
        Path csvFile = folder.resolve("audit.csv");
        Files.writeString(csvFile, csv.toString(), StandardCharsets.UTF_8);
        out.println("");
        out.println("Per-workflow results: " + csvFile.toAbsolutePath());
        out.println("Workflows audited: " + workflows.size() + (emptyBoth > 0 ? " (" + emptyBoth + " with no record anywhere)" : ""));
        out.println("Collected events: " + collectedTotal + "; history events: " + historyTotal);
        out.println("Extra in history, by kind: " + (extraKinds.isEmpty() ? "none" : extraKinds.toString()));
        out.println(failures == 0
            ? "RESULT: [OK] every collected event and service call appears in its workflow's history"
            : "RESULT: [FAIL] " + failures + " workflow(s) lack collected records in their history");
        return failures;
    }

    /** A CSV field, quoted when it holds a comma or a quote. */
    private static String quote(String s) {
        return s.contains(",") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    private static String event(String token, String transition, String time, String type) {
        return token + "|" + transition + "|" + time + "|" + (type == null ? "" : type);
    }

    private static String call(String token, String operation, String arrival) {
        return token + "|" + operation + "|" + arrival;
    }

    private static List<JSONObject> replies(Path folder) throws Exception {
        List<JSONObject> replies = new ArrayList<>();
        try (Stream<Path> s = Files.list(folder)) {
            for (Path p : (Iterable<Path>)s.sorted()::iterator)
                if (p.toString().endsWith(".json"))
                    replies.add((JSONObject)new JSONParser().parse(Files.readString(p, StandardCharsets.UTF_8)));
        }
        return replies;
    }

    private static JSONArray array(JSONObject o, String key) {
        return o.get(key) instanceof JSONArray ? (JSONArray)o.get(key) : new JSONArray();
    }

    private static String text(JSONObject o, String key) {
        Object v = o.get(key);
        return v == null || "null".equals(String.valueOf(v)) ? "" : String.valueOf(v);
    }

}
