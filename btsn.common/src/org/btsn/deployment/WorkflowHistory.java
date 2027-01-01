package org.btsn.deployment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.btsn.constants.VersionConstants;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

/**
 * The history of one workflow, gathered the way performance data is collected: a token asks each host's
 * collector for the records it holds about that workflow, and Monitor assembles them in time order.
 *
 * A request names the workflow (any of its token numbers; its fork children share its last two digits) and the
 * versions to include. It may name a run of consecutive workflows instead (history_1000000x100_v001): each host
 * answers the whole run with one reply, and Monitor files it workflow by workflow, as if each had been asked alone. Only named versions are included: the same offset in another version is usually another
 * customer, and a compensation workflow launched by a signal is included by naming its version (v001,v002).
 *
 * Replies are stored in Monitor's WorkflowHistory folder, one file per host and workflow, and the report beside them is rebuilt
 * after each reply. Nothing here decides anything about the workflow: history is read-only.
 */
public final class WorkflowHistory {
    public static final String FOLDER = "WorkflowHistory";
    private static final Pattern REQUEST = Pattern.compile("history_(\\d+)(?:x(\\d+))?_((?:v\\d{3},?)+)");

    private WorkflowHistory() { }

    /** A request as its token carries it: history_1000800_v001,v002. */
    public static String token(int workflow, List<String> versions) {
        return token(workflow, 1, versions);
    }

    /** A request for count consecutive workflows from this one: history_1000000x100_v001. */
    public static String token(int workflow, int count, List<String> versions) {
        return "history_" + workflow + (count == 1 ? "" : "x" + count) + "_" + String.join(",", versions);
    }

    /** The request in a collector's token, or null when the token is not a history request. */
    public static Request parse(String token) {
        if (token == null) return null;
        Matcher m = REQUEST.matcher(token);
        if (!m.find()) return null;
        List<String> versions = new ArrayList<>();
        for (String v : m.group(3).split(",")) if (!v.isEmpty() && !versions.contains(v)) versions.add(v);
        return new Request(Integer.parseInt(m.group(1)), m.group(2) == null ? 1 : Integer.parseInt(m.group(2)), versions);
    }

    /**
     * One request: the first workflow's first token number in its own version, how many consecutive workflows
     * (1 for one), and the versions to include. A run stays inside its version's block.
     */
    public static final class Request {
        public final int workflow;
        public final int count;
        public final List<String> versions;

        Request(int token, int count, List<String> versions) {
            this.workflow = token - token % VersionConstants.TOKEN_INCREMENT;
            this.count = count;
            this.versions = versions;
            if (count < 1 || VersionConstants.workflowIndex(workflow) + count > VersionConstants.WORKFLOWS_PER_VERSION)
                throw new IllegalArgumentException("A history request covers 1 to " + (VersionConstants.WORKFLOWS_PER_VERSION
                    - VersionConstants.workflowIndex(workflow)) + " workflows from " + workflow + ": " + count);
        }

        /** The workflow's first token number in a version: the same offset in that version's block. */
        public int workflowIn(String version) {
            return VersionConstants.getWorkflowBase(version) + workflow % VersionConstants.VERSION_BLOCK_SIZE;
        }

        /** The requested token numbers in a version run from workflowIn(version) to this, exclusive. */
        public int endIn(String version) {
            return workflowIn(version) + count * VersionConstants.TOKEN_INCREMENT;
        }

        /** 1000800 for one workflow, 1000000x100 for a run. */
        public String name() {
            return count == 1 ? Integer.toString(workflow) : workflow + "x" + count;
        }

        /** The name of each workflow requested, in order. */
        public List<String> workflows() {
            List<String> names = new ArrayList<>();
            for (int n = 0; n < count; n++) names.add(Integer.toString(workflow + n * VersionConstants.TOKEN_INCREMENT));
            return names;
        }

        /** The requested workflow a token belongs to, whatever its version. */
        String workflowOf(long token) {
            long offset = token % VersionConstants.VERSION_BLOCK_SIZE;
            return Long.toString(workflow - workflow % VersionConstants.VERSION_BLOCK_SIZE
                + offset - offset % VersionConstants.TOKEN_INCREMENT);
        }
    }

    /**
     * Stores one host's reply and rebuilds the report. A reply to a run is split first: each workflow of the run gets
     * the host's records about it, or none, as if it had been asked alone. Returns the (last) report's path.
     */
    @SuppressWarnings("unchecked")
    public static Path store(Path monitorFolder, String reply) throws Exception {
        JSONObject data = (JSONObject)new JSONParser().parse(reply);
        Request run = parse("history_" + data.get("workflow") + "_" + data.get("versions"));
        if (run == null || run.count == 1) return store(monitorFolder, data, reply);
        Map<String, JSONObject> parts = new LinkedHashMap<>();
        for (String workflow : run.workflows()) {
            JSONObject part = new JSONObject();
            for (Object key : data.keySet()) if (!"events".equals(key) && !"calls".equals(key)) part.put(key, data.get(key));
            part.put("workflow", workflow);
            part.put("events", new JSONArray());
            part.put("calls", new JSONArray());
            parts.put(workflow, part);
        }
        for (String list : new String[] {"events", "calls"})
            for (Object o : array(data, list)) {
                JSONObject row = (JSONObject)o;
                String token = text(row, "events".equals(list) ? "tokenId" : "sequenceID");
                JSONObject part = token.isEmpty() ? null : parts.get(run.workflowOf(Long.parseLong(token)));
                if (part != null) ((JSONArray)part.get(list)).add(row);
            }
        Path report = null;
        for (JSONObject part : parts.values()) report = store(monitorFolder, part, part.toJSONString());
        return report;
    }

    private static Path store(Path monitorFolder, JSONObject data, String reply) throws Exception {
        String workflow = String.valueOf(data.get("workflow"));
        String host = String.valueOf(data.get("host"));
        Path folder = monitorFolder.resolve(FOLDER).resolve(workflow);
        Files.createDirectories(folder);
        write(folder.resolve(host + ".json"), reply);
        Path report = monitorFolder.resolve(FOLDER).resolve(workflow + ".txt");
        write(report, report(folder));
        return report;
    }

    /** Written beside the file and moved into place, so a reader never sees half a reply or an empty report. */
    private static void write(Path file, String text) throws Exception {
        Path temporary = file.resolveSibling(file.getFileName() + ".writing");
        Files.writeString(temporary, text, StandardCharsets.UTF_8);
        Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /** The hosts that have replied for a workflow so far. */
    public static List<String> replied(Path monitorFolder, String workflow) throws Exception {
        List<String> hosts = new ArrayList<>();
        Path folder = monitorFolder.resolve(FOLDER).resolve(workflow);
        if (!Files.isDirectory(folder)) return hosts;
        try (Stream<Path> files = Files.list(folder)) {
            files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json"))
                 .map(n -> n.substring(0, n.length() - ".json".length())).sorted().forEach(hosts::add);
        }
        return hosts;
    }

    /** Removes earlier replies for a workflow, so a new request starts clean. */
    public static void clear(Path monitorFolder, String workflow) throws Exception {
        Path folder = monitorFolder.resolve(FOLDER).resolve(workflow);
        if (Files.isDirectory(folder))
            try (Stream<Path> files = Files.list(folder)) { for (Path p : (Iterable<Path>)files::iterator) Files.delete(p); }
        Files.deleteIfExists(monitorFolder.resolve(FOLDER).resolve(workflow + ".txt"));
    }

    /** The report for every reply in a workflow's folder. */
    static String report(Path folder) throws Exception {
        List<JSONObject> replies = new ArrayList<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (Path p : (Iterable<Path>)files.sorted()::iterator)
                if (p.toString().endsWith(".json"))
                    replies.add((JSONObject)new JSONParser().parse(Files.readString(p, StandardCharsets.UTF_8)));
        }
        return report(replies);
    }

    /** One line of the history. */
    static final class Line {
        final long time; final String host, token, text; final int order;
        Line(long time, String host, String token, String text, int order) {
            this.time = time; this.host = host; this.token = token; this.text = text; this.order = order;
        }
    }

    /** The report for a set of host replies: every event in time order, then how each token ended. */
    public static String report(List<JSONObject> replies) {
        List<Line> lines = new ArrayList<>();
        TreeSet<String> hosts = new TreeSet<>(Comparator.comparingInt(WorkflowHistory::hostNumber));
        Map<String, String> ending = new LinkedHashMap<>();
        String workflow = "?", versions = "?";
        for (JSONObject reply : replies) {
            String host = String.valueOf(reply.get("host"));
            hosts.add(host);
            workflow = String.valueOf(reply.get("workflow"));
            versions = String.valueOf(reply.get("versions"));
            if (reply.get("error") != null) {
                lines.add(new Line(0, host, "", "could not read its records: " + reply.get("error"), 0));
                continue;
            }
            for (Object o : array(reply, "events")) {
                JSONObject e = (JSONObject)o;
                String token = text(e, "tokenId");
                String type = text(e, "eventType");
                lines.add(new Line(number(e, "timestamp"), host, token, describe(e), 1));
                if ("TERMINATE".equals(type)) ending.put(token, "finished at " + text(e, "transitionId") + arc(e));
                else if ("FAILED".equals(type)) ending.put(token, "failed at " + place(text(e, "fromPlace"), text(e, "transitionId"))
                    + (text(e, "detail").isEmpty() ? "" : ": " + text(e, "detail")));
                else if ("FORK_CONSUMED".equals(type)) ending.put(token, "split into its fork's children");
                else if ("JOIN_CONSUMED".equals(type)) ending.put(token, "joined at " + text(e, "transitionId"));
                else if (!ending.containsKey(token) || ending.get(token).startsWith("last seen"))
                    ending.put(token, "last seen: " + describe(e));
            }
            for (Object o : array(reply, "calls")) {
                JSONObject c = (JSONObject)o;
                long arrived = number(c, "arrivalTime"), started = number(c, "invocationTime"), finished = number(c, "publishTime");
                String waited = started > 0 && arrived > 0 ? ", invoked " + (started - arrived) + " ms after arrival" : "";
                String ran = finished > 0 && started > 0 ? ", result published " + (finished - started) + " ms later" : "";
                lines.add(new Line(started > 0 ? started : arrived, host, text(c, "sequenceID"),
                    "called " + text(c, "serviceName") + "." + text(c, "operation") + waited + ran, 2));
            }
        }
        lines.sort(Comparator.comparingLong((Line l) -> l.time).thenComparingInt(l -> l.order));
        SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss.SSS");
        StringBuilder out = new StringBuilder();
        out.append("History of workflow ").append(workflow).append(" (versions ").append(versions).append(")\n");
        out.append("Collected from ").append(hosts.isEmpty() ? "no host" : String.join(", ", hosts))
           .append(". Times are each host's own clock.\n\n");
        for (Line l : lines)
            out.append(l.time > 0 ? clock.format(new Date(l.time)) : "            ").append("  ")
               .append(pad(l.host, 5)).append(pad(l.token, 11)).append(l.text).append('\n');
        if (lines.isEmpty()) out.append("No host holds a record of this workflow.\n");
        out.append("\nHow each token ended\n");
        if (ending.isEmpty()) out.append("  (no events)\n");
        for (Map.Entry<String, String> e : ending.entrySet())
            out.append("  ").append(pad(e.getKey(), 11)).append(e.getValue().startsWith("last seen")
                ? "still open (" + e.getValue() + ")" : e.getValue()).append('\n');
        return out.toString();
    }

    /** A plain-language line for one recorded event. */
    static String describe(JSONObject e) {
        String type = text(e, "eventType"), transition = text(e, "transitionId");
        String from = text(e, "fromPlace"), to = text(e, "toPlace");
        switch (type) {
            case "GENERATED": return "created by " + transition + ", sent to " + to;
            case "BUFFERED": return "queued at " + transition + " (" + text(e, "bufferSize") + " waiting ahead)";
            case "ENTER": return "entered " + to;
            case "EXIT": return "left " + from + " for " + to + arc(e);
            case "FORK": return "created by the fork at " + transition;
            case "FORK_CONSUMED": return "consumed by the fork at " + transition.replace("_Place", "");
            case "JOIN_CONSUMED": return "consumed by the join at " + transition;
            case "TERMINATE": return "finished at " + transition + arc(e);
            case "FAILED": return "failed at " + place(from, transition) + (text(e, "detail").isEmpty() ? "" : ": " + text(e, "detail"));
            default: return type.toLowerCase() + " at " + transition + (to.isEmpty() ? "" : " (" + to + ")")
                + (text(e, "detail").isEmpty() ? "" : ": " + text(e, "detail"));
        }
    }

    private static String arc(JSONObject e) {
        String value = text(e, "arcValue");
        return value.isEmpty() ? "" : " [" + value + "]";
    }

    private static String place(String to, String transition) {
        return to.isEmpty() ? transition : to;
    }

    private static int hostNumber(String host) {
        return host.matches("P\\d+") ? Integer.parseInt(host.substring(1)) : Integer.MAX_VALUE;
    }

    private static JSONArray array(JSONObject o, String key) {
        return o.get(key) instanceof JSONArray ? (JSONArray)o.get(key) : new JSONArray();
    }

    private static String text(JSONObject o, String key) {
        if (o == null || key == null) return "";
        Object v = o.get(key);
        return v == null || "null".equals(String.valueOf(v)) ? "" : String.valueOf(v);
    }

    private static long number(JSONObject o, String key) {
        try { return Long.parseLong(text(o, key)); } catch (NumberFormatException e) { return 0; }
    }

    private static String pad(String s, int width) {
        StringBuilder b = new StringBuilder(s);
        while (b.length() < width) b.append(' ');
        return b.append(' ').toString();
    }
}
