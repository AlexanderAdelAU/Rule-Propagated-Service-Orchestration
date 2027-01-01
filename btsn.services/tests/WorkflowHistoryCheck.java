import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.btsn.deployment.HostAdministration;
import org.btsn.deployment.WorkflowHistory;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

/**
 * A workflow's history from the hosts' own records: requests, the generated history process, and the report
 * Monitor assembles. The records are those of a real compensation run (FinancialSystem_P1_P5_Compensation):
 * v001 workflow 1000800 forks at P1, joins at P4 and is abandoned; its v002 compensation 2000800 withdraws at P2.
 */
public final class WorkflowHistoryCheck {
    public static void main(String[] args) throws Exception {
        requests();
        process();
        report();
        storage();
        runs();
        System.out.println("PASS: workflow history requests, runs of workflows, generated process, report and storage");
    }

    static void requests() {
        WorkflowHistory.Request r = WorkflowHistory.parse("{\"token\":\"" + WorkflowHistory.token(1000802, List.of("v001", "v002")) + "\"}");
        check(r != null, "request not parsed");
        check(r.workflow == 1000800, "a fork child's number names its workflow: " + r.workflow);
        check(r.versions.equals(List.of("v001", "v002")), "versions: " + r.versions);
        check(r.workflowIn("v002") == 2000800 && r.endIn("v002") == 2000900, "v002's numbers for the workflow");
        check(WorkflowHistory.parse("workflow_1000000_v001") == null, "a collection token is not a history request");
        WorkflowHistory.Request run = WorkflowHistory.parse(WorkflowHistory.token(1000000, 100, List.of("v001")));
        check(run.count == 100 && run.name().equals("1000000x100"), "a run of workflows: " + run.name());
        check(run.workflowIn("v001") == 1000000 && run.endIn("v001") == 1010000, "a run's numbers");
        check(run.workflows().size() == 100 && run.workflows().get(99).equals("1009900"), "a run's workflows");
        check(WorkflowHistory.token(1000800, 1, List.of("v001")).equals("history_1000800_v001"), "one workflow's token is unchanged");
        boolean refused = false;
        try { WorkflowHistory.parse("history_1999900x2_v001"); } catch (IllegalArgumentException e) { refused = true; }
        check(refused, "a run does not cross into the next version's block");
    }

    static void process() {
        String p = HostAdministration.process(List.of("P1", "P2"), HostAdministration.Kind.HISTORY);
        check(count(p, "collectWorkflowHistory") == 2, "each host's collector gives its history records");
        check(p.contains("\"service\": \"MonitorService\"") && p.contains("writeWorkflowHistory"), "Monitor assembles the history");
        check(!p.contains("collectAllData") && !p.contains("writeCollectorData"), "the history process does not collect the run");
        check(HostAdministration.process(List.of("P1"), false).contains("collectAllData"), "the collector is unchanged");
    }

    static void report() {
        JSONObject p1 = reply("P1", new String[][] {
            {"1797810764717", "EVENT_GENERATOR", "1000800", "EVENT_GENERATOR", "P1_Place", "GENERATED", "", ""},
            {"1797810764733", "T_in_P1", "1000800", "", "P1_Place", "BUFFERED", "", "0"},
            {"1797810764735", "T_in_P1", "1000800", "", "P1_Place", "ENTER", "", "0"},
            {"1797810764760", "T_out_P1", "1000800", "P1_Place", "P2_Place", "EXIT", "valid", ""},
            {"1797810764762", "T_out_P1", "1000801", "P1", "P1", "FORK", "", ""},
            {"1797810764763", "T_out_P1_Place", "1000800", "P1_Place", "FORK_CONSUMED", "FORK_CONSUMED", "", ""},
            {"1797810764767", "T_out_P1", "1000801", "P1_Place", "P2_Place", "EXIT", "valid", ""},
            {"1797810764778", "T_out_P1", "1000802", "P1", "P1", "FORK", "", ""},
            {"1797810764784", "T_out_P1", "1000802", "P1_Place", "P3_Place", "EXIT", "valid", ""}},
            new String[][] {{"1000800", "P1_Place", "processToken", "1797810764733", "1797810764753", "1797810764793"}});
        JSONObject p2 = reply("P2", new String[][] {
            {"1797810764799", "T_in_P2", "1000801", "", "P2_Place", "ENTER", "", "0"},
            {"1797810764865", "T_out_P2", "1000801", "P2_Place", "P4_Place", "EXIT", "", ""},
            {"1797810765021", "LOAN_ABANDONED", "2000800", "LOAN_ABANDONED", "P2_Place", "GENERATED", "", ""},
            {"1797810765089", "T_in_P2", "2000800", "", "P2_Place", "ENTER", "", "0"},
            {"1797810765255", "T_out_P2", "2000800", "P2_Place", "TERMINATE", "TERMINATE", "withdrawn", ""}},
            new String[][] {{"2000800", "P2_Place", "withdrawEnquiry", "1797810765081", "1797810765245", "1797810765257"}});
        JSONObject p4 = reply("P4", new String[][] {
            {"1797810764950", "T_in_P4", "1000801", "", "P4_Place", "ENTER", "", "0"},
            {"1797810764968", "T_in_P4", "1000802", "", "JOIN_CONSUMED", "JOIN_CONSUMED", "", ""},
            {"1797810764980", "T_out_P4", "1000801", "P4_Place", "TERMINATE", "TERMINATE", "abandoned", ""}},
            new String[0][]);
        String r = WorkflowHistory.report(List.of(p4, p1, p2));
        check(r.startsWith("History of workflow 1000800 (versions v001,v002)"), "heading:\n" + r);
        check(r.contains("Collected from P1, P2, P4."), "hosts in node order:\n" + r);
        check(r.indexOf("created by EVENT_GENERATOR") < r.indexOf("called P1_Place.processToken, invoked 20 ms after arrival, result published 40 ms later")
            && r.indexOf("called P1_Place.processToken") < r.indexOf("finished at T_out_P4 [abandoned]")
            && r.indexOf("finished at T_out_P4 [abandoned]") < r.indexOf("created by LOAN_ABANDONED"), "events in time order:\n" + r);
        check(r.contains("left P1_Place for P2_Place [valid]"), "routes with the value on the arc:\n" + r);
        check(r.contains("called P2_Place.withdrawEnquiry, invoked 164 ms after arrival, result published 12 ms later"), "the compensation's service call:\n" + r);
        String endings = r.substring(r.indexOf("How each token ended"));
        check(endings.contains("1000800     split into its fork's children"), endings);
        check(endings.contains("1000801     finished at T_out_P4 [abandoned]"), endings);
        check(endings.contains("1000802     joined at T_in_P4"), endings);
        check(endings.contains("2000800     finished at T_out_P2 [withdrawn]"), endings);
        JSONObject failed = reply("P5", new String[][] {{"1797810764822", "T_out_P5", "1000801", "P5_Place", "FAILED", "FAILED", "", ""}}, new String[0][]);
        check(WorkflowHistory.report(List.of(failed)).contains("1000801     failed at P5_Place"), "a failure names its place");
        JSONObject open = reply("P3", new String[][] {{"1797810764822", "T_in_P3", "1000802", "", "P3_Place", "ENTER", "", "0"}}, new String[0][]);
        check(WorkflowHistory.report(List.of(open)).contains("1000802     still open (last seen: entered P3_Place)"), "an open token");
    }

    static void storage() throws Exception {
        Path monitor = Files.createTempDirectory("history-check");
        JSONObject p1 = reply("P1", new String[][] {{"1797810764735", "T_in_P1", "1000800", "", "P1_Place", "ENTER", "", "0"}}, new String[0][]);
        Path report = WorkflowHistory.store(monitor, p1.toJSONString());
        check(Files.readString(report).contains("entered P1_Place"), "report written");
        check(WorkflowHistory.replied(monitor, "1000800").equals(List.of("P1")), "replies recorded per host");
        WorkflowHistory.clear(monitor, "1000800");
        check(WorkflowHistory.replied(monitor, "1000800").isEmpty() && !Files.exists(report), "a new request starts clean");
    }

    /** A reply to a run is filed workflow by workflow, each as if asked alone, empty ones included. */
    @SuppressWarnings("unchecked")
    static void runs() throws Exception {
        Path monitor = Files.createTempDirectory("history-run-check");
        JSONObject p1 = reply("P1", new String[][] {
            {"1797810764735", "T_in_P1", "1000000", "", "P1_Place", "ENTER", "", "0"},
            {"1797810764767", "T_out_P1", "1000201", "P1_Place", "P2_Place", "EXIT", "valid", ""},
            {"1797810764768", "T_out_P1", "2000200", "P1_Place", "P2_Place", "EXIT", "", ""}},
            new String[][] {{"1000200", "P1_Place", "processToken", "1797810764733", "1797810764753", "1797810764793"}});
        p1.put("workflow", "1000000x3");
        Path last = WorkflowHistory.store(monitor, p1.toJSONString());
        check(last.getFileName().toString().equals("1000200.txt"), "the last workflow's report: " + last);
        for (String wf : List.of("1000000", "1000100", "1000200"))
            check(WorkflowHistory.replied(monitor, wf).equals(List.of("P1")), wf + " has P1's reply");
        String w0 = Files.readString(monitor.resolve("WorkflowHistory/1000000.txt"));
        String w1 = Files.readString(monitor.resolve("WorkflowHistory/1000100.txt"));
        String w2 = Files.readString(monitor.resolve("WorkflowHistory/1000200.txt"));
        check(w0.startsWith("History of workflow 1000000 ") && w0.contains("entered P1_Place") && !w0.contains("1000201"), w0);
        check(w1.contains("No host holds a record of this workflow."), "a workflow without records:\n" + w1);
        check(w2.contains("1000201") && w2.contains("2000200") && w2.contains("called P1_Place.processToken") && !w2.contains("1000000 "),
            "a fork child, another version and a call go to their workflow:\n" + w2);
    }

    @SuppressWarnings("unchecked")
    static JSONObject reply(String host, String[][] events, String[][] calls) {
        JSONObject o = new JSONObject();
        o.put("host", host);
        o.put("workflow", "1000800");
        o.put("versions", "v001,v002");
        String[] e = {"timestamp", "transitionId", "tokenId", "fromPlace", "toPlace", "eventType", "arcValue", "bufferSize"};
        JSONArray list = new JSONArray();
        for (String[] row : events) { JSONObject x = new JSONObject(); for (int i = 0; i < e.length; i++) x.put(e[i], row[i]); list.add(x); }
        o.put("events", list);
        String[] c = {"sequenceID", "serviceName", "operation", "arrivalTime", "invocationTime", "publishTime"};
        JSONArray cl = new JSONArray();
        for (String[] row : calls) { JSONObject x = new JSONObject(); for (int i = 0; i < c.length; i++) x.put(c[i], row[i]); cl.add(x); }
        o.put("calls", cl);
        return o;
    }

    static int count(String s, String part) { return s.split(java.util.regex.Pattern.quote(part), -1).length - 1; }

    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
