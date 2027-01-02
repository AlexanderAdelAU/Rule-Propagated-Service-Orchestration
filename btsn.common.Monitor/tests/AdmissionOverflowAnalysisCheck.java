package org.btsn.derby.Analysis;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.Map;

/**
 * Isolated event fixtures for the admission and overflow analysis: each generated workflow gets exactly one recorded
 * outcome, a send with no arrival record is lost (and makes the structural result CHECK), and the capacity check uses
 * the capacity the place recorded when it refused. No fixture record is used in runtime reports.
 */
public class AdmissionOverflowAnalysisCheck {
    private static final String FULL = "dropped: the place's queue was full (capacity 3)";

    public static void main(String[] args) throws Exception {
        new BuildServiceAnalysisDatabase().initializeDatabase();
        PetriNetAnalyzer analyzer = new PetriNetAnalyzer();
        try (Connection c = DriverManager.getConnection("jdbc:derby:ServiceAnalysisDataBase")) {
            reasons();
            twoBarbers(c, analyzer);
            ordinaryChain(c, analyzer);
            lostInOrdinaryChain(c, analyzer);
            olderCaptureWithoutArrivals(c, analyzer);
            hostNotCollected(analyzer);
            versionIsolation(c, analyzer);
        }
        System.out.println("AdmissionOverflowAnalysisCheck: all checks passed");
    }

    /** The report counts the place events handled by the version's own rules, and names any handled by another's. */
    private static void versionIsolation(Connection c, PetriNetAnalyzer analyzer) throws Exception {
        int base = 0;
        for (int b = 1000000; b <= 9000000 && base == 0; b += 1000000)
            if (analyzer.generateWorkflowReport(b).contains("Structural result:         [OK]")) base = b;
        String version = "v00" + base / 1000000, other = "v00" + (base / 1000000 % 9 + 1);
        contains(analyzer.generateWorkflowReport(base), "Version isolation:         not recorded by the hosts\n");
        String visits = " WHERE tokenId >= " + base + " AND tokenId < " + (base + 1000000) + " AND eventType IN ('ENTER','EXIT','TERMINATE')";
        try (java.sql.Statement s = c.createStatement()) {
            int events = s.executeUpdate("UPDATE CONSOLIDATED_TRANSITION_FIRINGS SET rulesApplied = '" + version + "'" + visits);
            String report = analyzer.generateWorkflowReport(base);
            contains(report, "Version isolation:         " + events + " of " + events + " place events used the rules of " + version + " [OK]\n");
            contains(report, "Structural result:         [OK]");
            s.executeUpdate("UPDATE CONSOLIDATED_TRANSITION_FIRINGS SET rulesApplied = '" + other + "' WHERE id = "
                + "(SELECT MIN(id) FROM CONSOLIDATED_TRANSITION_FIRINGS" + visits + ")");
            report = analyzer.generateWorkflowReport(base);
            contains(report, "Version isolation:         " + (events - 1) + " of " + events + " place events used the rules of " + version + " [CHECK]\n");
            contains(report, ": rules of " + other + "\n");
            contains(report, "Structural result:         [CHECK]");
            s.executeUpdate("UPDATE CONSOLIDATED_TRANSITION_FIRINGS SET rulesApplied = NULL" + visits);
        }
    }

    /** Without one host's records the report says so at its head, and does not call the result OK. */
    private static void hostNotCollected(PetriNetAnalyzer analyzer) throws Exception {
        java.nio.file.Path receipts = java.nio.file.Path.of(org.btsn.deployment.CollectionReceipts.FOLDER);
        String complete = null;
        int base = 0;
        for (int b = 1000000; b <= 9000000 && complete == null; b += 1000000) {
            String report = analyzer.generateWorkflowReport(b);
            if (report.contains("Structural result:         [OK]")) { complete = report; base = b; }
        }
        if (complete == null) throw new AssertionError("no fixture with an OK result");
        if (complete.contains("INCOMPLETE COLLECTION")) throw new AssertionError("a complete collection reported as incomplete");
        org.btsn.deployment.CollectionReceipts.notCollected(receipts, java.util.List.of("P4: its host is not answering"));
        String report = analyzer.generateWorkflowReport(base);
        contains(report, "INCOMPLETE COLLECTION: this report has no records from\n   P4: its host is not answering\n");
        contains(report, "Structural result:         [INCOMPLETE]");
        org.btsn.deployment.CollectionReceipts.clear(receipts);
        if (!analyzer.generateWorkflowReport(base).equals(complete)) throw new AssertionError("a new collection did not clear the notice");
    }

    private static void reasons() {
        expect(PetriNetAnalyzer.failureOutcome(FULL + "; EXHAUSTED"), PetriNetAnalyzer.OUTCOME_EXHAUSTED, "exhausted");
        expect(PetriNetAnalyzer.failureOutcome(FULL + "; NO_EXPLICIT_GUARD"), PetriNetAnalyzer.OUTCOME_NO_ROUTE, "no guard");
        expect(PetriNetAnalyzer.failureOutcome(FULL), PetriNetAnalyzer.OUTCOME_NO_ROUTE, "no refusal routing at all");
        expect(PetriNetAnalyzer.failureOutcome(FULL + "; AMBIGUOUS"), PetriNetAnalyzer.OUTCOME_ROUTE_UNUSABLE, "ambiguous");
        expect(PetriNetAnalyzer.failureOutcome(FULL + "; EXPIRED"), PetriNetAnalyzer.OUTCOME_EXPIRED, "expired while rerouting");
        expect(PetriNetAnalyzer.failureOutcome("expired: its lifetime (token.expire) ran out"), PetriNetAnalyzer.OUTCOME_EXPIRED, "expired");
        expect(PetriNetAnalyzer.failureOutcome("service call failed"), PetriNetAnalyzer.OUTCOME_OTHER_FAILURE, "business failure");
        expect(PetriNetAnalyzer.failureOutcome(null), PetriNetAnalyzer.OUTCOME_OTHER_FAILURE, "no reason recorded");
    }

    /** Two places that reroute refusals to each other, with one workflow for each outcome. */
    private static void twoBarbers(Connection c, PetriNetAnalyzer analyzer) throws Exception {
        int base = 1000000;
        // Served at the first place it reached.
        generated(c, 1000000, "P1_Place", 100); buffered(c, 1000000, "P1_Place", 0, 110); enter(c, 1000000, "P1_Place", 111);
        terminate(c, 1000000, "P1_Place", 500);
        // Refused at P2, rerouted, served at P1.
        generated(c, 1010000, "P2_Place", 120); refused(c, 1010000, "P2_Place", 130); rerouted(c, 1010000, "P2_Place", "P1_Place", 140);
        buffered(c, 1010000, "P1_Place", 2, 150); enter(c, 1010000, "P1_Place", 600); terminate(c, 1010000, "P1_Place", 900);
        // Refused at both: the infrastructure has no untried route. A second collector repeats a record.
        generated(c, 1020000, "P1_Place", 160); refused(c, 1020000, "P1_Place", 170); refused(c, 1020000, "P1_Place", 170);
        rerouted(c, 1020000, "P1_Place", "P2_Place", 180); refused(c, 1020000, "P2_Place", 190);
        failed(c, 1020000, "P2_Place", FULL + "; EXHAUSTED", 191);
        // Refused at P1 and rerouted to P2, which never recorded it arriving.
        generated(c, 1030000, "P1_Place", 200); refused(c, 1030000, "P1_Place", 210); rerouted(c, 1030000, "P1_Place", "P2_Place", 220);
        // Refused where the model has no BUFFER_FULL route.
        generated(c, 1040000, "P2_Place", 230); refused(c, 1040000, "P2_Place", 240);
        failed(c, 1040000, "P2_Place", FULL + "; NO_EXPLICIT_GUARD", 241);
        // Expired as it arrived: the place recorded only the drop.
        failed(c, 1050000, "P1_Place", "expired: its lifetime (token.expire) ran out", 250);
        // In service when the records were collected.
        generated(c, 1060000, "P2_Place", 260); buffered(c, 1060000, "P2_Place", 0, 270); enter(c, 1060000, "P2_Place", 271);

        PetriNetAnalyzer.CanonicalWorkflowAnalysis a = analyzer.analyzeCanonicalWorkflows(base);
        Map<String, Integer> o = a.outcomes;
        expect(o.get(PetriNetAnalyzer.OUTCOME_COMPLETED), 1, "completed");
        expect(o.get(PetriNetAnalyzer.OUTCOME_COMPLETED_REROUTED), 1, "completed after reroute");
        expect(o.get(PetriNetAnalyzer.OUTCOME_EXHAUSTED), 1, "exhausted");
        expect(o.get(PetriNetAnalyzer.OUTCOME_NO_ROUTE), 1, "no route");
        expect(o.get(PetriNetAnalyzer.OUTCOME_ROUTE_UNUSABLE), 0, "route unusable");
        expect(o.get(PetriNetAnalyzer.OUTCOME_EXPIRED), 1, "expired");
        expect(o.get(PetriNetAnalyzer.OUTCOME_OTHER_FAILURE), 0, "other failure");
        expect(o.get(PetriNetAnalyzer.OUTCOME_LOST), 1, "lost");
        expect(o.get(PetriNetAnalyzer.OUTCOME_OPEN), 1, "open");
        expect(o.values().stream().mapToInt(Integer::intValue).sum(), a.generatedWorkflows, "every workflow counted once");
        expect(a.generatedWorkflows, 7, "generated");
        expect(a.lostRoots.toString(), "[1030000]", "lost roots");
        if (!a.admissionActivity) throw new AssertionError("refusals must report the admission section");

        PetriNetAnalyzer.PlaceAdmission p1 = a.admission.get("P1_Place"), p2 = a.admission.get("P2_Place");
        expect(p1.firstArrivals, 3, "P1 first arrivals"); expect(p1.reroutedIn, 1, "P1 rerouted in");
        expect(p1.fromEarlierPlace, 0, "P1 from earlier"); expect(p1.neverArrived, 0, "P1 never arrived");
        expect(p1.refused, 2, "P1 refused (a repeated record counts once)"); expect(p1.reroutedOut, 2, "P1 rerouted out");
        expect(p1.dropped, 1, "P1 dropped"); expect(p1.entered, 2, "P1 entered");
        expect(p1.peakQueue, 3, "P1 peak queue"); expect(p1.capacity, 3, "P1 capacity");
        expect(p2.firstArrivals, 3, "P2 first arrivals"); expect(p2.reroutedIn, 1, "P2 rerouted in");
        expect(p2.neverArrived, 1, "P2 never arrived"); expect(p2.refused, 3, "P2 refused");
        expect(p2.reroutedOut, 1, "P2 rerouted out"); expect(p2.dropped, 2, "P2 dropped"); expect(p2.entered, 1, "P2 entered");

        String report = analyzer.generateWorkflowReport(base);
        contains(report, "Structural result:         [CHECK]");
        contains(report, "Lost in transit (sent, never recorded arriving): 1 [1030000]");
        contains(report, "Roots still open at capture: [1060000]");
        // Every failure names its workflows, so each can be looked up.
        contains(report, "1 failed at P2_Place: " + FULL + "; EXHAUSTED\n       workflows: 1020000\n");
        contains(report, "1 failed at P1_Place: expired: its lifetime (token.expire) ran out\n       workflows: 1050000\n");
        contains(report, "ADMISSION AND OVERFLOW");
        contains(report, "7 of 7");
        contains(report, "Sent here, never recorded arriving:  1  [CHECK]");
        contains(report, "[OK] BOUNDED: peak queue 3 of capacity 3 (recorded at refusal)");
        absent(report, "Gave up");
    }

    /** An ordinary two-place chain with no refusal: no admission section, and the queue check without a capacity. */
    private static void ordinaryChain(Connection c, PetriNetAnalyzer analyzer) throws Exception {
        int base = 2000000;
        generated(c, 2000000, "P1_Place", 100); buffered(c, 2000000, "P1_Place", 1, 110); enter(c, 2000000, "P1_Place", 111);
        exit(c, 2000000, "P1_Place", "P2_Place", 200); buffered(c, 2000000, "P2_Place", 0, 210); enter(c, 2000000, "P2_Place", 211);
        terminate(c, 2000000, "P2_Place", 300);
        PetriNetAnalyzer.CanonicalWorkflowAnalysis a = analyzer.analyzeCanonicalWorkflows(base);
        if (a.admissionActivity || !a.lostRoots.isEmpty()) throw new AssertionError("an ordinary hand-off is not an overflow");
        expect(a.admission.get("P2_Place").fromEarlierPlace, 1, "ordinary arrival");
        String report = analyzer.generateWorkflowReport(base);
        contains(report, "Structural result:         [OK]");
        absent(report, "ADMISSION AND OVERFLOW");
        contains(report, "[OK] BOUNDED: peak queue 2, capacity never reached (no refusal recorded)");
    }

    /** A send lost in an ordinary chain is reported even though nothing was refused. */
    private static void lostInOrdinaryChain(Connection c, PetriNetAnalyzer analyzer) throws Exception {
        int base = 3000000;
        generated(c, 3000000, "P1_Place", 100); buffered(c, 3000000, "P1_Place", 0, 110); enter(c, 3000000, "P1_Place", 111);
        exit(c, 3000000, "P1_Place", "P2_Place", 200);
        generated(c, 3010000, "P1_Place", 120); buffered(c, 3010000, "P1_Place", 0, 210); enter(c, 3010000, "P1_Place", 211);
        exit(c, 3010000, "P1_Place", "P2_Place", 300); buffered(c, 3010000, "P2_Place", 0, 310); enter(c, 3010000, "P2_Place", 311);
        terminate(c, 3010000, "P2_Place", 400);
        PetriNetAnalyzer.CanonicalWorkflowAnalysis a = analyzer.analyzeCanonicalWorkflows(base);
        expect(a.lostRoots.toString(), "[3000000]", "lost after an ordinary send");
        String report = analyzer.generateWorkflowReport(base);
        contains(report, "Structural result:         [CHECK]");
        contains(report, "ADMISSION AND OVERFLOW");
        contains(report, "2 of 2");
    }

    /** Captures from before arrival records: a missing arrival proves nothing, and the marking check is kept. */
    private static void olderCaptureWithoutArrivals(Connection c, PetriNetAnalyzer analyzer) throws Exception {
        int base = 4000000;
        generated(c, 4000000, "P1_Place", 100); enter(c, 4000000, "P1_Place", 111); exit(c, 4000000, "P1_Place", "P2_Place", 200);
        PetriNetAnalyzer.CanonicalWorkflowAnalysis a = analyzer.analyzeCanonicalWorkflows(base);
        if (!a.lostRoots.isEmpty() || a.admissionActivity) throw new AssertionError("no arrival records: nothing is lost");
        String report = analyzer.generateWorkflowReport(base);
        contains(report, "Roots still open at capture: [4000000]");
        contains(report, "Structural result:         [OK]");
        contains(report, "[OK] BOUNDED (no queue lengths recorded)");
    }

    private static void generated(Connection c, int token, String place, long at) throws Exception {
        row(c, token, "EVENT_GENERATOR", at, place, "EVENT_GENERATOR", 0, place, "GENERATED", null);
    }
    private static void buffered(Connection c, int token, String place, int stillWaiting, long at) throws Exception {
        row(c, token, tIn(place), at, place, null, stillWaiting, place, "BUFFERED", null);
    }
    private static void refused(Connection c, int token, String place, long at) throws Exception {
        row(c, token, tIn(place), at, place, null, 3, place, "BUFFER_FULL", "buffer full (capacity 3)");
    }
    private static void rerouted(Connection c, int token, String from, String to, long at) throws Exception {
        row(c, token, tOut(from), at, to, from, 0, from, "REROUTED", "routed to " + to + ".processToken");
    }
    private static void enter(Connection c, int token, String place, long at) throws Exception {
        row(c, token, tIn(place), at, place, null, 0, place, "ENTER", null);
    }
    private static void exit(Connection c, int token, String from, String to, long at) throws Exception {
        row(c, token, tOut(from), at, to, from, -1, from, "EXIT", null);
    }
    private static void terminate(Connection c, int token, String place, long at) throws Exception {
        row(c, token, tOut(place), at, "TERMINATE", place, 0, place, "TERMINATE", null);
    }
    private static void failed(Connection c, int token, String place, String reason, long at) throws Exception {
        row(c, token, tOut(place), at, "FAILED", place, 0, place, "FAILED", reason);
    }
    private static String tIn(String place) { return "T_in_" + place.replace("_Place", ""); }
    private static String tOut(String place) { return "T_out_" + place.replace("_Place", ""); }

    private static void row(Connection c, int token, String transition, long at, String to, String from, int buffer,
                            String place, String type, String detail) throws Exception {
        try (PreparedStatement p = c.prepareStatement("INSERT INTO CONSOLIDATED_TRANSITION_FIRINGS "
                + "(workflowBase, tokenId, transitionId, timestamp, toPlace, fromPlace, bufferSize, placeName, eventType, detail) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?)")) {
            p.setInt(1, token / 1000000 * 1000000); p.setInt(2, token); p.setString(3, transition); p.setLong(4, at);
            p.setString(5, to); p.setString(6, from); p.setInt(7, buffer); p.setString(8, place); p.setString(9, type);
            p.setString(10, detail);
            p.executeUpdate();
        }
    }

    private static void expect(Object actual, Object expected, String what) {
        if (!String.valueOf(expected).equals(String.valueOf(actual)))
            throw new AssertionError(what + ": expected " + expected + " but was " + actual);
    }
    private static void contains(String report, String text) {
        if (!report.contains(text)) throw new AssertionError("report lacks \"" + text + "\":\n" + report);
    }
    private static void absent(String report, String text) {
        if (report.contains(text)) throw new AssertionError("report has \"" + text + "\":\n" + report);
    }
}
