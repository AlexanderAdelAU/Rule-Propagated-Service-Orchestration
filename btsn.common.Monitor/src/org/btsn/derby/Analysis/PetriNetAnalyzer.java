package org.btsn.derby.Analysis;

import org.btsn.derby.Analysis.helper.ServiceDisplayNames;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.log4j.Logger;
import org.btsn.derby.Analysis.BuildServiceAnalysisDatabase;
import org.btsn.constants.VersionConstants;

/**
 * PetriNetAnalyzer - Analyzes Petri Net behavior from captured data
 * 
 * Provides analysis methods for:
 * - Token completeness (every token that enters also exits)
 * - Fork/Join analysis (sibling token synchronization)
 * - Throughput and performance metrics
 * - Marking evolution and concurrency
 * - Bottleneck identification
 * - Correctness verification
 * - Priority analysis (cross-version queue time comparison)
 * 
 * FORK/JOIN TOKEN ID ENCODING (NEW - Simple):
 * Fork creates child tokens with simple encoding:
 *   childTokenId = parentTokenId + branchNumber
 * Example: Parent 1000000 with 2-way fork -> 1000001, 1000002
 * branchNumber is 1-99, allowing up to 99 branches per fork.
 * 
 * At JoinNode, sibling tokens are merged. The "joined" siblings show as
 * incomplete in raw analysis but are correctly identified here.
 * 
 * Token path queries now correctly pair each entry with its corresponding
 * exit (the next exit after that entry) instead of creating a Cartesian product
 * that caused negative residence times.
 * 
 * PRIORITY ANALYSIS:
 * Compares queue times between workflow versions (v001, v002, etc.) to verify
 * that higher priority versions (lower version numbers) receive preferential
 * queue treatment. Detects priority inversions where low priority tokens are
 * processed before competing high priority tokens.
 */
public class PetriNetAnalyzer {

    private static final Logger logger = Logger.getLogger(PetriNetAnalyzer.class);
    private static final String DB_URL = "jdbc:derby:./ServiceAnalysisDataBase;create=true";
    
    // Fork/Join token ID encoding constants - use centralized VersionConstants
    private static final int TOKEN_INCREMENT = VersionConstants.TOKEN_INCREMENT;
    
    private BuildServiceAnalysisDatabase db;
    
    public PetriNetAnalyzer() {
        this.db = new BuildServiceAnalysisDatabase();
    }
    
    // =============================================================================
    // TOKEN COMPLETENESS ANALYSIS
    // =============================================================================
    
    /**
     * Verify all tokens that entered also exited (no stuck tokens)
     * Returns list of incomplete tokens if any
     * 
     * FIXED: Now correctly identifies incomplete tokens by checking for entries
     * without a corresponding subsequent exit.
     * 
     * NOTE: Derby requires CAST() when comparing VARCHAR with concatenated strings.
     */
    public ArrayList<TokenPath> verifyTokenCompleteness(int workflowBase) {
        ArrayList<TokenPath> incompletePaths = new ArrayList<>();
        
        // This is an event-pairing diagnostic, not workflow completeness.
        // A logical place execution begins only at ENTER. BUFFERED is queue state.
        // Match the subsequent exit by physical place name instead of constructing
        // T_out_<toPlace>, because topology labels (P1) and service names
        // (P1_Place) intentionally differ.
        String sql = 
            "SELECT t_in.tokenId, t_in.timestamp as entryTime, t_in.toPlace " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS t_in " +
            "WHERE t_in.workflowBase = ? " +
            "  AND t_in.eventType = 'ENTER' " +
            "  AND NOT EXISTS ( " +
            "      SELECT 1 FROM CONSOLIDATED_TRANSITION_FIRINGS t_out " +
            "      WHERE t_out.tokenId = t_in.tokenId " +
            "        AND t_out.workflowBase = t_in.workflowBase " +
            "        AND t_out.fromPlace = t_in.toPlace " +
            "        AND t_out.eventType IN ('EXIT', 'TERMINATE', 'FAILED') " +
            "        AND t_out.timestamp >= t_in.timestamp " +
            "  ) " +
            "ORDER BY t_in.tokenId, t_in.timestamp";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            while (rs.next()) {
                TokenPath path = new TokenPath();
                path.tokenId = rs.getInt("tokenId");
                path.entryTime = rs.getLong("entryTime");
                path.exitTime = 0;
                path.placeName = rs.getString("toPlace");
                incompletePaths.add(path);
            }
            
            logger.info("Place ENTER/EXIT pairing check: " + 
                       (incompletePaths.isEmpty() ? "all ENTER events paired" : 
                        incompletePaths.size() + " unpaired ENTER events found"));
            
        } catch (SQLException e) {
            logger.error("Error checking place event pairing", e);
        }
        
        return incompletePaths;
    }
    
    /**
     * Get tokens that were routed to TERMINATE (normal termination)
     * These are tokens that entered the workflow and exited via TERMINATE.
     * 
     * NOTE: Termination records may be in CONSOLIDATED_TRANSITION_FIRINGS or in
     * TRANSITION_FIRINGS (for observer services like MonitorService). We check both
     * using a UNION query.
     */
    public ArrayList<Integer> getTerminatedTokens(int workflowBase) {
        ArrayList<Integer> terminatedTokens = new ArrayList<>();
        
        // Only consolidated business-place events belong to the analyzed workflow.
        // The Monitor's raw TRANSITION_FIRINGS table also contains collection/admin
        // operations such as writeCollectorData and must not be interpreted as
        // business workflow termination.
        String sql = 
            "SELECT DISTINCT tokenId FROM CONSOLIDATED_TRANSITION_FIRINGS " +
            "WHERE workflowBase = ? " +
            "  AND (eventType = 'TERMINATE' OR toPlace = 'TERMINATE') " +
            "ORDER BY tokenId";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            while (rs.next()) {
                terminatedTokens.add(rs.getInt("tokenId"));
            }
            
            logger.info("Found " + terminatedTokens.size() + " business TERMINATE events");
            
        } catch (SQLException e) {
            logger.error("Error getting terminated tokens", e);
        }
        
        return terminatedTokens;
    }
    
    /**
     * Get complete token paths for a workflow
     * 
     * FIXED: The original query created a Cartesian product when a token visited
     * the same place multiple times. For example, if token 100000 entered P2_Place
     * 10 times and exited 10 times, the old JOIN produced 100 rows (10x10) instead
     * of 10 correct entry/exit pairs.
     * 
     * The fix ensures each entry is paired with its NEXT corresponding exit by:
     * 1. Requiring exit timestamp >= entry timestamp
     * 2. Using NOT EXISTS to ensure no other exit of the same type falls between
     *    this entry and exit (i.e., we pick the FIRST exit after this entry)
     * 
     * NOTE: Derby requires CAST() when comparing VARCHAR with concatenated strings.
     */
    public ArrayList<TokenPath> getTokenPaths(int workflowBase) {
        ArrayList<TokenPath> paths = new ArrayList<>();
        
        String sql = 
            "SELECT t_in.tokenId, t_in.toPlace, " +
            "       t_in.timestamp as entryTime, " +
            "       t_out.timestamp as exitTime " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS t_in " +
            "JOIN CONSOLIDATED_TRANSITION_FIRINGS t_out " +
            "  ON t_in.tokenId = t_out.tokenId " +
            "  AND t_in.workflowBase = t_out.workflowBase " +
            "  AND t_out.fromPlace = t_in.toPlace " +
            "  AND t_out.eventType IN ('EXIT', 'TERMINATE') " +
            "  AND t_out.timestamp >= t_in.timestamp " +
            "WHERE t_in.workflowBase = ? " +
            "  AND t_in.eventType = 'ENTER' " +
            "  AND NOT EXISTS ( " +
            "      SELECT 1 FROM CONSOLIDATED_TRANSITION_FIRINGS t_between " +
            "      WHERE t_between.tokenId = t_in.tokenId " +
            "        AND t_between.workflowBase = t_in.workflowBase " +
            "        AND t_between.fromPlace = t_in.toPlace " +
            "        AND t_between.eventType IN ('EXIT', 'TERMINATE') " +
            "        AND t_between.timestamp > t_in.timestamp " +
            "        AND t_between.timestamp < t_out.timestamp " +
            "  ) " +
            "ORDER BY t_in.tokenId, t_in.timestamp";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            while (rs.next()) {
                TokenPath path = new TokenPath();
                path.tokenId = rs.getInt("tokenId");
                path.placeName = rs.getString("toPlace");
                path.entryTime = rs.getLong("entryTime");
                path.exitTime = rs.getLong("exitTime");
                path.residenceTime = path.exitTime - path.entryTime;
                paths.add(path);
            }
            
            logger.info("Retrieved " + paths.size() + " logical place paths for workflowBase=" + workflowBase);
            
            long negativeCount = paths.stream().filter(p -> p.residenceTime < 0).count();
            if (negativeCount > 0) {
                logger.warn("WARNING: Found " + negativeCount + " paths with negative residence time");
            }
            
        } catch (SQLException e) {
            logger.error("Error retrieving token paths", e);
        }
        
        return paths;
    }
    
    // =============================================================================
    // FORK/JOIN ANALYSIS
    // =============================================================================
    
    /**
     * Analyze fork/join patterns in the workflow
     * 
     * NEW Token ID encoding: childTokenId = parentTokenId + branchNumber
     * Example: 1000001 -> parent=1000000, branch=1
     * 
     * @return ForkJoinAnalysis containing fork/join statistics
     */
    public ForkJoinAnalysis analyzeForkJoin(int workflowBase) {
        ForkJoinAnalysis analysis = new ForkJoinAnalysis();
        
        // Get all unique token IDs from the workflow
        String sql = "SELECT DISTINCT tokenId FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                    "WHERE workflowBase = ? ORDER BY tokenId";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            // Group tokens by their parent (for forked tokens) or self (for base tokens)
            Map<Integer, Set<Integer>> parentToChildren = new HashMap<>();
            Set<Integer> allTokens = new HashSet<>();
            
            while (rs.next()) {
                int tokenId = rs.getInt("tokenId");
                allTokens.add(tokenId);
                
                // NEW ENCODING: childTokenId = parentTokenId + branchNumber
                // branchNumber is simply tokenId % 100 (1, 2, 3... for branches, 0 for parent)
                int branchNumber = tokenId % 100;
                int parentTokenId = tokenId - branchNumber;
                
                // Check if this is a forked token (branchNumber >= 1)
                boolean isForkedToken = (branchNumber >= 1);
                
                if (isForkedToken) {
                    parentToChildren.computeIfAbsent(parentTokenId, k -> new HashSet<>()).add(tokenId);
                    analysis.forkedTokens.add(tokenId);
                } else {
                    // Base token (not forked, or the parent itself)
                    analysis.baseTokens.add(tokenId);
                }
            }
            
            // Analyze each fork group
            for (Map.Entry<Integer, Set<Integer>> entry : parentToChildren.entrySet()) {
                int parentId = entry.getKey();
                Set<Integer> children = entry.getValue();
                
                if (children.size() >= 2) {
                    ForkGroup group = new ForkGroup();
                    group.parentTokenId = parentId;
                    group.childTokenIds = new ArrayList<>(children);
                    group.expectedCount = children.size();
                    
                    // A join consumes branches and continues the family; it does
                    // not require the circulating parent to leave the process.
                    for (int childId : children) {
                        if (hasExitedWorkflow(childId, workflowBase)) {
                            group.completedChildren.add(childId);
                        } else if (hasObservedJoin(childId, parentId, children, workflowBase)) {
                            group.joinedChildren.add(childId);
                        }
                    }
                    group.joinSuccessful = !group.joinedChildren.isEmpty();

                    analysis.forkGroups.add(group);
                    
                    if (group.joinSuccessful) {
                        analysis.successfulJoins++;
                    }
                }
            }
            
            analysis.totalForks = analysis.forkGroups.size();
            
            logger.info("Fork/Join analysis: " + analysis.totalForks + " forks, " + 
                       analysis.successfulJoins + " joined fork families");
            
        } catch (SQLException e) {
            logger.error("Error analyzing fork/join", e);
        }
        
        return analysis;
    }
    
    /** Only explicit business termination proves that a token left the process. */
    private boolean hasExitedWorkflow(int tokenId, int workflowBase) {
        return hasBusinessTermination(tokenId, workflowBase);
    }

    private boolean hasObservedJoin(int child, int parent, Set<Integer> siblings, int workflowBase) {
        Set<Integer> continuations = new HashSet<>(siblings);
        continuations.add(parent);
        String placeholders = String.join(",", Collections.nCopies(continuations.size(), "?"));
        // The continuing token's ENTER and this token's JOIN_CONSUMED are written by the same
        // join firing, in either order. Anchor on this token's arrival (BUFFERED) at the join
        // rather than on the consumption timestamp, so both orders count as an observed join.
        String sql = "SELECT COUNT(*) FROM CONSOLIDATED_TRANSITION_FIRINGS consumed " +
            "JOIN CONSOLIDATED_TRANSITION_FIRINGS arrived " +
            "ON arrived.workflowBase = consumed.workflowBase " +
            "AND arrived.tokenId = consumed.tokenId " +
            "AND arrived.transitionId = consumed.transitionId " +
            "AND arrived.eventType = 'BUFFERED' " +
            "AND arrived.timestamp <= consumed.timestamp " +
            "JOIN CONSOLIDATED_TRANSITION_FIRINGS entered " +
            "ON entered.workflowBase = consumed.workflowBase " +
            "AND entered.transitionId = consumed.transitionId " +
            "AND entered.timestamp >= arrived.timestamp " +
            "WHERE consumed.workflowBase = ? AND consumed.tokenId = ? " +
            "AND consumed.eventType = 'JOIN_CONSUMED' AND entered.eventType = 'ENTER' " +
            "AND entered.tokenId IN (" + placeholders + ")";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, workflowBase);
            pstmt.setInt(2, child);
            int index = 3;
            for (int token : continuations) pstmt.setInt(index++, token);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        } catch (SQLException e) {
            logger.error("Error checking recorded join for tokenId=" + child, e);
            return false;
        }
    }

    /**
     * Check if a token ID represents a forked child token
     * NEW ENCODING: childTokenId = parentTokenId + branchNumber
     * branchNumber is 1-99, so forked tokens have (tokenId % 100) >= 1
     * e.g., 1000001 = parent 1000000 + branch 1
     */
    private boolean isForkedChildToken(int tokenId) {
        int branchNumber = tokenId % 100;
        // Forked tokens have branchNumber >= 1 (e.g., 1, 2, 3...)
        return branchNumber >= 1;
    }
    
    /**
     * Extract parent token ID from a forked child token
     * NEW ENCODING: parentTokenId = childTokenId - branchNumber
     * e.g., 1000001 -> 1000000, 1000002 -> 1000000
     */
    private int getParentTokenId(int childTokenId) {
        int branchNumber = childTokenId % 100;
        return childTokenId - branchNumber;
    }
    
    /**
     * Check if a forked child token has truly exited the workflow
     * (not just consumed by a join)
     * 
     * A forked token has "exited" only if it reached TERMINATE.
     * If T_in == T_out but no TERMINATE, it was consumed by a join.
     */
    private boolean hasForkedTokenExited(int tokenId, int workflowBase) {
        return hasBusinessTermination(tokenId, workflowBase);
    }

    private boolean hasBaseTokenExited(int tokenId, int workflowBase) {
        return hasBusinessTermination(tokenId, workflowBase);
    }

    // Administrative and observer records are outside the business process.
    // Balanced ENTER/EXIT counts also do not prove completion of a circulating token.
    private boolean hasBusinessTermination(int tokenId, int workflowBase) {
        String sql = "SELECT COUNT(*) FROM CONSOLIDATED_TRANSITION_FIRINGS " +
            "WHERE tokenId = ? AND workflowBase = ? " +
            "AND (eventType = 'TERMINATE' OR toPlace = 'TERMINATE')";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, tokenId);
            pstmt.setInt(2, workflowBase);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        } catch (SQLException e) {
            logger.error("Error checking business termination for tokenId=" + tokenId, e);
            return false;
        }
    }

    /**
     * Get incomplete tokens excluding those that were correctly joined
     * This filters out sibling tokens that were consumed by a join
     */
    public ArrayList<TokenPath> getActualIncompleteTokens(int workflowBase) {
        ArrayList<TokenPath> allIncomplete = verifyTokenCompleteness(workflowBase);
        ForkJoinAnalysis forkJoin = analyzeForkJoin(workflowBase);
        
        // Collect all tokens that were joined (consumed by join, not stuck)
        Set<Integer> joinedTokens = new HashSet<>();
        for (ForkGroup group : forkJoin.forkGroups) {
            if (group.joinSuccessful) {
                joinedTokens.addAll(group.joinedChildren);
            }
        }
        
        // Filter out joined tokens from incomplete list
        ArrayList<TokenPath> actualIncomplete = new ArrayList<>();
        for (TokenPath path : allIncomplete) {
            if (!joinedTokens.contains(path.tokenId)) {
                actualIncomplete.add(path);
            }
        }
        
        logger.info("Actual incomplete tokens: " + actualIncomplete.size() + 
                   " (filtered " + joinedTokens.size() + " joined tokens)");
        
        return actualIncomplete;
    }
    
    // =============================================================================
    // PERFORMANCE ANALYSIS
    // =============================================================================
    
    /**
     * Get performance statistics for a place
     * 
     * FIXED: Now computes statistics from correctly paired entry/exit events
     * instead of relying on pre-computed (potentially incorrect) values.
     */
    public PlaceStatistics getPlaceStatistics(String placeName, int workflowBase) {
        PlaceStatistics stats = computePlaceStatisticsFromFirings(placeName, workflowBase);
        logger.info("Place " + placeName + " statistics: " +
                   stats.tokenCount + " paired logical visits, avg=" +
                   String.format("%.1f", stats.avgResidenceTime) + "ms");
        return stats;
    }
    
    /**
     * Compute place statistics directly from transition firings
     * Uses the corrected entry/exit pairing logic
     * 
     * NOTE: Derby requires CAST() when comparing VARCHAR with concatenated strings
     * (which produce LONG VARCHAR). All string concatenations use explicit CAST.
     */
    private PlaceStatistics computePlaceStatisticsFromFirings(String placeName, int workflowBase) {
        PlaceStatistics stats = new PlaceStatistics();
        stats.placeName = placeName;
        
        String sql = 
            "SELECT COUNT(*) as tokenCount, " +
            "       AVG(t_out.timestamp - t_in.timestamp) as avgResidence, " +
            "       MIN(t_out.timestamp - t_in.timestamp) as minResidence, " +
            "       MAX(t_out.timestamp - t_in.timestamp) as maxResidence " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS t_in " +
            "JOIN CONSOLIDATED_TRANSITION_FIRINGS t_out " +
            "  ON t_in.tokenId = t_out.tokenId " +
            "  AND t_in.workflowBase = t_out.workflowBase " +
            "  AND t_out.fromPlace = t_in.toPlace " +
            "  AND t_out.eventType IN ('EXIT', 'TERMINATE') " +
            "  AND t_out.timestamp >= t_in.timestamp " +
            "WHERE t_in.workflowBase = ? " +
            "  AND t_in.toPlace = ? " +
            "  AND t_in.eventType = 'ENTER' " +
            "  AND NOT EXISTS ( " +
            "      SELECT 1 FROM CONSOLIDATED_TRANSITION_FIRINGS t_between " +
            "      WHERE t_between.tokenId = t_in.tokenId " +
            "        AND t_between.workflowBase = t_in.workflowBase " +
            "        AND t_between.fromPlace = t_in.toPlace " +
            "        AND t_between.eventType IN ('EXIT', 'TERMINATE') " +
            "        AND t_between.timestamp > t_in.timestamp " +
            "        AND t_between.timestamp < t_out.timestamp " +
            "  )";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            pstmt.setString(2, placeName);
            ResultSet rs = pstmt.executeQuery();
            
            if (rs.next()) {
                stats.tokenCount = rs.getInt("tokenCount");
                stats.avgResidenceTime = rs.getDouble("avgResidence");
                stats.minResidenceTime = rs.getLong("minResidence");
                stats.maxResidenceTime = rs.getLong("maxResidence");
            }
            
        } catch (SQLException e) {
            logger.error("Error computing place statistics from lifecycle events", e);
        }
        
        return stats;
    }
    
    /**
     * Get canonical workflow completion throughput.
     *
     * Throughput is completed workflow instances divided by the observation
     * window from the first GENERATED root to the last canonical completion.
     */
    public double getWorkflowThroughput(int workflowBase) {
        CanonicalWorkflowAnalysis canonical = analyzeCanonicalWorkflows(workflowBase);
        long firstGenerated = Long.MAX_VALUE;
        long lastCompleted = Long.MIN_VALUE;
        int timedCompletions = 0;

        for (WorkflowInstanceSummary instance : canonical.instances.values()) {
            if (instance.generatedAt > 0) {
                firstGenerated = Math.min(firstGenerated, instance.generatedAt);
            }
            if (instance.completedAt > 0) {
                lastCompleted = Math.max(lastCompleted, instance.completedAt);
                timedCompletions++;
            }
        }

        if (timedCompletions > 0 && firstGenerated != Long.MAX_VALUE && lastCompleted > firstGenerated) {
            long duration = lastCompleted - firstGenerated;
            double throughput = (timedCompletions * 1000.0) / duration;
            logger.info("Canonical workflow throughput: " +
                        String.format("%.3f", throughput) + " workflows/sec");
            return throughput;
        }

        return 0.0;
    }

    // =============================================================================
    // STAGE 2 - TEMPORAL ANALYSIS
    // =============================================================================

    /**
     * Analyze temporal behaviour using the Stage-1 canonical workflow model.
     *
     * Workflow latency is GENERATED -> canonical completion.
     * Place residence is ENTER -> EXIT/TERMINATE.
     * Queue/service timing comes from SERVICECONTRIBUTION.
     * Join synchronization is measured separately from place residence.
     */
    /** "       workflows: 1000400, 1000800": the workflows whose tokens failed at a place for a reason. */
    private static String failedNumbers(CanonicalWorkflowAnalysis canonical, String place, String reason) {
        StringBuilder line = new StringBuilder("       workflows: ");
        String separator = "";
        for (int root : canonical.failureRoots.get(place).get(reason)) {
            line.append(separator).append(root);
            separator = ", ";
        }
        return line.append("\n").toString();
    }

    /** Calls that failed at each place (FAILED events), whatever the reason. */
    private static Map<String, Integer> failedCalls(CanonicalWorkflowAnalysis canonical) {
        Map<String, Integer> failed = new TreeMap<>();
        for (Map.Entry<String, Map<String, Integer>> place : canonical.failures.entrySet())
            for (Map.Entry<String,Integer> failure : place.getValue().entrySet()) {
                // An admission refusal is a terminal token failure, not a failed business call.
                if (failure.getKey().startsWith("dropped: the place's queue was full")) continue;
                failed.merge(place.getKey(), failure.getValue(), Integer::sum);
            }
        return failed;
    }

    public TemporalAnalysis analyzeTemporal(int workflowBase) {
        TemporalAnalysis analysis = new TemporalAnalysis();
        analysis.workflowBase = workflowBase;

        CanonicalWorkflowAnalysis canonical = analyzeCanonicalWorkflows(workflowBase);
        analysis.expectedCompletedWorkflows = canonical.completedWorkflows;
        analysis.expectedPlaceExecutions.putAll(canonical.placeExecutions);
        analysis.failedPlaceExecutions.putAll(failedCalls(canonical));

        ArrayList<Long> workflowLatencies = new ArrayList<>();
        ArrayList<Long> generatedTimes = new ArrayList<>();
        long firstGenerated = Long.MAX_VALUE;
        long lastCompleted = Long.MIN_VALUE;

        for (WorkflowInstanceSummary instance : canonical.instances.values()) {
            if (instance.generatedAt > 0) {
                generatedTimes.add(instance.generatedAt);
                firstGenerated = Math.min(firstGenerated, instance.generatedAt);
            }
            if (instance.generatedAt > 0 && instance.completedAt > 0) {
                workflowLatencies.add(instance.completedAt - instance.generatedAt);
                lastCompleted = Math.max(lastCompleted, instance.completedAt);
            }
        }

        analysis.workflowLatency = buildTimingDistribution(workflowLatencies);

        Collections.sort(generatedTimes);
        ArrayList<Long> generationInterArrivals = new ArrayList<>();
        for (int i = 1; i < generatedTimes.size(); i++) {
            generationInterArrivals.add(generatedTimes.get(i) - generatedTimes.get(i - 1));
        }
        analysis.generationInterArrival = buildTimingDistribution(generationInterArrivals);

        if (analysis.workflowLatency.samples > 0 &&
            firstGenerated != Long.MAX_VALUE &&
            lastCompleted > firstGenerated) {
            analysis.observationWindowMs = lastCompleted - firstGenerated;
            analysis.completionThroughputPerSecond =
                (analysis.workflowLatency.samples * 1000.0) / analysis.observationWindowMs;
        }

        Map<String, ArrayList<Long>> residenceByPlace = new TreeMap<>();
        for (TokenPath tokenPath : getTokenPaths(workflowBase)) {
            residenceByPlace
                .computeIfAbsent(tokenPath.placeName, k -> new ArrayList<>())
                .add(tokenPath.residenceTime);
        }
        for (Map.Entry<String, ArrayList<Long>> entry : residenceByPlace.entrySet()) {
            analysis.placeResidence.put(entry.getKey(), buildTimingDistribution(entry.getValue()));
        }

        try (Connection conn = getConnection()) {
            ArrayList<ServiceContribution> contributions = new ArrayList<>();
            String timingSql =
                "SELECT WORKFLOWBASE, SEQUENCEID, ARRIVALTIME, QUEUETIME, SERVICETIME, " +
                "       TOTALTIME, BUFFERSIZE " +
                "FROM SERVICECONTRIBUTION " +
                "WHERE WORKFLOWBASE = ? " +
                "ORDER BY ARRIVALTIME";
            try (PreparedStatement pstmt = conn.prepareStatement(timingSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    ServiceContribution sc = new ServiceContribution();
                    sc.workflowBase = rs.getLong("WORKFLOWBASE");
                    sc.sequenceId = rs.getInt("SEQUENCEID");
                    sc.arrivalTime = rs.getLong("ARRIVALTIME");
                    sc.queueTime = rs.getLong("QUEUETIME");
                    sc.serviceTime = rs.getLong("SERVICETIME");
                    sc.totalTime = rs.getLong("TOTALTIME");
                    sc.bufferSize = rs.getInt("BUFFERSIZE");
                    contributions.add(sc);
                }
            }

            correlatePlaceNames(conn, contributions);

            Map<String, ArrayList<Long>> queueByPlace = new TreeMap<>();
            Map<String, ArrayList<Long>> serviceByPlace = new TreeMap<>();
            Map<String, ArrayList<Long>> totalByPlace = new TreeMap<>();

            for (ServiceContribution sc : contributions) {
                if (sc.placeName == null) {
                    analysis.unmatchedServiceTimingSamples++;
                    continue;
                }
                queueByPlace.computeIfAbsent(sc.placeName, k -> new ArrayList<>()).add(sc.queueTime);
                serviceByPlace.computeIfAbsent(sc.placeName, k -> new ArrayList<>()).add(sc.serviceTime);
                totalByPlace.computeIfAbsent(sc.placeName, k -> new ArrayList<>()).add(sc.totalTime);
            }

            Set<String> timedPlaces = new HashSet<>();
            timedPlaces.addAll(queueByPlace.keySet());
            timedPlaces.addAll(serviceByPlace.keySet());
            timedPlaces.addAll(totalByPlace.keySet());

            for (String place : timedPlaces) {
                ServiceTimingSummary summary = new ServiceTimingSummary();
                summary.placeName = place;
                summary.queueTime = buildTimingDistribution(
                    queueByPlace.getOrDefault(place, new ArrayList<Long>()));
                summary.serviceTime = buildTimingDistribution(
                    serviceByPlace.getOrDefault(place, new ArrayList<Long>()));
                summary.totalTime = buildTimingDistribution(
                    totalByPlace.getOrDefault(place, new ArrayList<Long>()));
                analysis.serviceTiming.put(place, summary);
            }

            // Every logical ENTER should contribute exactly one service timing row.
            // Treat any per-place count mismatch as a Stage-2 data-quality failure.
            // A call that failed at the place (FAILED) has no result, so it may have no timing row.
            for (Map.Entry<String, Integer> expected : canonical.placeExecutions.entrySet()) {
                ServiceTimingSummary summary = analysis.serviceTiming.get(expected.getKey());
                int actual = summary == null ? 0 : summary.totalTime.samples;
                int failed = analysis.failedPlaceExecutions.getOrDefault(expected.getKey(), 0);
                if (actual > expected.getValue() || actual < expected.getValue() - failed) {
                    analysis.serviceTimingCountMismatches++;
                }
            }
            for (String timedPlace : analysis.serviceTiming.keySet()) {
                if (!canonical.placeExecutions.containsKey(timedPlace)) {
                    analysis.serviceTimingCountMismatches++;
                }
            }

            analysis.clockOffsets.putAll(clockOffsetBounds(conn, workflowBase, contributions));
            analysis.clockAlignment = ClockAlignment.estimate(analysis.clockOffsets, ClockAlignment.placeChannels());
            clockAlignments.put(workflowBase, analysis.clockAlignment);

            Map<Integer, Integer> parentByChild = new HashMap<>();
            String genealogySql =
                "SELECT DISTINCT parentTokenId, childTokenId " +
                "FROM CONSOLIDATED_TOKEN_GENEALOGY " +
                "WHERE workflowBase = ?";
            try (PreparedStatement pstmt = conn.prepareStatement(genealogySql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    parentByChild.put(rs.getInt("childTokenId"), rs.getInt("parentTokenId"));
                }
            }

            boolean closedNet = isClosedNet(conn, workflowBase);
            Map<String, List<Object[]>> eventsByTransition = new java.util.LinkedHashMap<>();   // closed net: (time, type, place) per T_in
            Map<String, JoinTemporalAccumulator> joinGroups = new HashMap<>();
            String joinSql =
                "SELECT tokenId, transitionId, timestamp, toPlace, eventType " +
                "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? " +
                "  AND eventType IN ('BUFFERED', 'ENTER', 'JOIN_CONSUMED') " +
                "ORDER BY timestamp";
            try (PreparedStatement pstmt = conn.prepareStatement(joinSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int tokenId = rs.getInt("tokenId");
                    int root = resolveRootToken(tokenId, parentByChild);
                    String transitionId = rs.getString("transitionId");
                    String eventType = rs.getString("eventType");
                    String key = root + "|" + transitionId;
                    if (closedNet) eventsByTransition.computeIfAbsent(transitionId, k -> new ArrayList<>())
                        .add(new Object[] {rs.getLong("timestamp"), eventType, rs.getString("toPlace")});

                    JoinTemporalAccumulator acc =
                        joinGroups.computeIfAbsent(key, k -> new JoinTemporalAccumulator());
                    acc.transitionId = transitionId;

                    long timestamp = rs.getLong("timestamp");
                    if ("BUFFERED".equals(eventType)) {
                        acc.bufferedTokens.add(tokenId);
                        acc.firstBuffered = Math.min(acc.firstBuffered, timestamp);
                        acc.lastBuffered = Math.max(acc.lastBuffered, timestamp);
                        String place = rs.getString("toPlace");
                        if (place != null && !"JOIN_CONSUMED".equals(place)) {
                            acc.placeName = place;
                        }
                    } else if ("ENTER".equals(eventType)) {
                        if (acc.enterAt == 0 || timestamp < acc.enterAt) {
                            acc.enterAt = timestamp;
                        }
                        String place = rs.getString("toPlace");
                        if (place != null && !"JOIN_CONSUMED".equals(place)) {
                            acc.placeName = place;
                        }
                    } else if ("JOIN_CONSUMED".equals(eventType)) {
                        acc.consumedCount++;
                    }
                }
            }

            Map<String, ArrayList<Long>> waitByJoin = new TreeMap<>();
            Map<String, ArrayList<Long>> skewByJoin = new TreeMap<>();
            Map<String, String> placeByJoin = new HashMap<>();

            // A closed net's tokens are one workflow, so its joins fire round after round under one key: measure each
            // round, from the arrivals since the join last fired to its firing.
            if (closedNet) {
                joinGroups.clear();
                for (Map.Entry<String, List<Object[]>> e : eventsByTransition.entrySet()) {
                    List<Long> pending = new ArrayList<>();
                    for (Object[] ev : e.getValue()) {
                        if ("BUFFERED".equals(ev[1])) pending.add((Long) ev[0]);
                        else if ("ENTER".equals(ev[1])) {
                            if (pending.size() >= 2) {
                                long first = Collections.min(pending), last = Collections.max(pending);
                                waitByJoin.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add((Long) ev[0] - first);
                                skewByJoin.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(last - first);
                                if (ev[2] != null) placeByJoin.put(e.getKey(), (String) ev[2]);
                            }
                            pending.clear();
                        }
                    }
                }
            }

            for (JoinTemporalAccumulator acc : joinGroups.values()) {
                if (acc.consumedCount == 0 ||
                    acc.bufferedTokens.size() < 2 ||
                    acc.firstBuffered == Long.MAX_VALUE ||
                    acc.lastBuffered == Long.MIN_VALUE ||
                    acc.enterAt == 0) {
                    continue;
                }

                long wait = acc.enterAt - acc.firstBuffered;
                long skew = acc.lastBuffered - acc.firstBuffered;
                waitByJoin.computeIfAbsent(acc.transitionId, k -> new ArrayList<>()).add(wait);
                skewByJoin.computeIfAbsent(acc.transitionId, k -> new ArrayList<>()).add(skew);
                placeByJoin.put(acc.transitionId, acc.placeName);
            }

            for (String transitionId : waitByJoin.keySet()) {
                JoinTimingSummary summary = new JoinTimingSummary();
                summary.transitionId = transitionId;
                summary.placeName = placeByJoin.get(transitionId);
                summary.synchronizationWait = buildTimingDistribution(waitByJoin.get(transitionId));
                summary.arrivalSkew = buildTimingDistribution(
                    skewByJoin.getOrDefault(transitionId, new ArrayList<Long>()));
                analysis.joinTiming.put(transitionId, summary);
            }

        } catch (SQLException e) {
            logger.error("Error performing Stage-2 temporal analysis for workflowBase=" + workflowBase, e);
        }

        return analysis;
    }

    private TimingDistribution buildTimingDistribution(List<Long> values) {
        TimingDistribution distribution = new TimingDistribution();
        ArrayList<Long> valid = new ArrayList<>();

        for (Long value : values) {
            if (value == null || value < 0) {
                distribution.invalidSamples++;
            } else {
                valid.add(value);
            }
        }

        Collections.sort(valid);
        distribution.samples = valid.size();
        if (valid.isEmpty()) {
            return distribution;
        }

        long total = 0;
        for (long value : valid) {
            total += value;
        }

        distribution.minMs = valid.get(0);
        distribution.maxMs = valid.get(valid.size() - 1);
        distribution.avgMs = (double) total / valid.size();
        distribution.p50Ms = nearestRank(valid, 0.50);
        distribution.p95Ms = nearestRank(valid, 0.95);
        return distribution;
    }

    private long nearestRank(List<Long> sortedValues, double percentile) {
        if (sortedValues.isEmpty()) {
            return 0;
        }
        int rank = (int) Math.ceil(percentile * sortedValues.size());
        int index = Math.max(0, Math.min(sortedValues.size() - 1, rank - 1));
        return sortedValues.get(index);
    }

    public ServiceDisplayNames getServiceDisplayNames() {
        try (Connection conn = getConnection()) {
            return ServiceDisplayNames.load(conn);
        } catch (SQLException e) {
            logger.warn("Business display names unavailable: " + e.getMessage());
            return ServiceDisplayNames.empty();
        }
    }

    public String generateTemporalReport(int workflowBase) {
        ServiceDisplayNames names = getServiceDisplayNames();
        TemporalAnalysis temporal = analyzeTemporal(workflowBase);
        StringBuilder report = new StringBuilder();

        report.append("=== STAGE 2 TEMPORAL ANALYSIS ===\n");
        report.append("Workflow Base: ").append(workflowBase).append("\n\n");

        report.append("1. END-TO-END WORKFLOW LATENCY\n");
        if (isClosedNet(workflowBase))
            report.append("   Closed net: its tokens circulate until they expire, so there is no end-to-end latency (see rounds per place).\n");
        report.append("   Canonical completed workflows: ")
              .append(temporal.expectedCompletedWorkflows).append("\n");
        report.append("   Timed completion samples:      ")
              .append(temporal.workflowLatency.samples).append("\n");
        if (temporal.workflowLatency.samples > 0) {
            appendDistribution(report, "   Latency", temporal.workflowLatency);
            report.append("   Observation window: ")
                  .append(temporal.observationWindowMs).append("ms\n");
            report.append("   Completion throughput: ")
                  .append(String.format("%.3f", temporal.completionThroughputPerSecond))
                  .append(" workflows/sec\n");
        }
        if (temporal.workflowLatency.samples != temporal.expectedCompletedWorkflows) {
            report.append("   [WARN] Not every canonical completion has a usable completion timestamp\n");
        }
        report.append("\n");

        report.append("2. WORKLOAD GENERATION\n");
        appendDistribution(report, "   Root inter-arrival", temporal.generationInterArrival);
        report.append("\n");

        report.append("3. PLACE RESIDENCE DISTRIBUTIONS\n");
        for (Map.Entry<String, TimingDistribution> entry : temporal.placeResidence.entrySet()) {
            appendDistribution(report, "   " + names.describe(workflowBase, entry.getKey()), entry.getValue());
        }
        report.append("\n");

        report.append("4. SERVICE EXECUTION TIMING\n");
        for (Map.Entry<String, ServiceTimingSummary> entry : temporal.serviceTiming.entrySet()) {
            ServiceTimingSummary timing = entry.getValue();
            report.append("   Service: ").append(names.label(workflowBase, entry.getKey())).append("\n");
            report.append("     Orchestration place: ").append(entry.getKey()).append("\n");
            appendDistribution(report, "     Queue", timing.queueTime);
            appendDistribution(report, "     Service", timing.serviceTime);
            appendDistribution(report, "     Total", timing.totalTime);
            int expectedExecutions = temporal.expectedPlaceExecutions.getOrDefault(entry.getKey(), 0);
            int failedCalls = temporal.failedPlaceExecutions.getOrDefault(entry.getKey(), 0);
            if (failedCalls > 0)
                report.append("     Failed calls: ").append(failedCalls).append(" (no service time; see Failed workflows in the first report)\n");
            if (timing.totalTime.samples > expectedExecutions || timing.totalTime.samples < expectedExecutions - failedCalls) {
                report.append("     [WARN] timing samples=")
                      .append(timing.totalTime.samples)
                      .append(", logical executions=").append(expectedExecutions).append("\n");
            }
        }
        report.append("   Unmatched service timing samples: ")
              .append(temporal.unmatchedServiceTimingSamples).append("\n");
        report.append("   Service timing/place-count mismatches: ")
              .append(temporal.serviceTimingCountMismatches).append("\n\n");

        report.append("5. JOIN SYNCHRONIZATION\n");
        if (temporal.joinTiming.isEmpty()) {
            report.append("   No completed joins observed\n");
        } else {
            for (JoinTimingSummary join : temporal.joinTiming.values()) {
                report.append("   ").append(join.transitionId);
                if (join.placeName != null) {
                    report.append(" -> ").append(names.describe(workflowBase, join.placeName));
                }
                report.append("\n");
                appendDistribution(report, "     First-arrival to ENTER", join.synchronizationWait);
                appendDistribution(report, "     Branch arrival skew", join.arrivalSkew);
            }
        }
        report.append("\n");

        int invalidSamples = temporal.workflowLatency.invalidSamples +
                             temporal.generationInterArrival.invalidSamples;
        for (TimingDistribution d : temporal.placeResidence.values()) {
            invalidSamples += d.invalidSamples;
        }
        for (ServiceTimingSummary timing : temporal.serviceTiming.values()) {
            invalidSamples += timing.queueTime.invalidSamples;
            invalidSamples += timing.serviceTime.invalidSamples;
            invalidSamples += timing.totalTime.invalidSamples;
        }
        for (JoinTimingSummary join : temporal.joinTiming.values()) {
            invalidSamples += join.synchronizationWait.invalidSamples;
            invalidSamples += join.arrivalSkew.invalidSamples;
        }

        report.append("6. TEMPORAL DATA QUALITY\n");
        report.append("   Negative/invalid timing samples: ").append(invalidSamples).append("\n");
        // Per-place times are differences on one host's clock; only measures across hosts depend on these offsets.
        boolean clocksConsistent = true;
        if (!temporal.clockOffsets.isEmpty()) {
            report.append("   Clock offsets between places' hosts (a token cannot arrive before it was sent):\n");
            for (ClockOffsetBound bound : temporal.clockOffsets.values()) {
                report.append("     ").append(bound.describe()).append("\n");
                if (bound.contradictory()) clocksConsistent = false;
            }
        }
        ClockAlignment alignment = temporal.clockAlignment;
        if (alignment.problem() != null) {
            report.append("   Host clocks: not aligned: ").append(alignment.problem()).append(" [CHECK]\n");
            clocksConsistent = false;
        } else if (!alignment.channels().isEmpty()) {
            report.append("   Host clocks relative to ip0 (estimated from these bounds; the replay is shown on the ip0 clock):\n");
            for (ClockAlignment.Channel c : alignment.channels()) report.append("     ").append(c.describe()).append("\n");
        }
        report.append("   Temporal result: ")
              .append(invalidSamples == 0 &&
                      temporal.workflowLatency.samples == temporal.expectedCompletedWorkflows &&
                      temporal.unmatchedServiceTimingSamples == 0 &&
                      temporal.serviceTimingCountMismatches == 0 && clocksConsistent ? "[OK]" : "[CHECK]")
              .append("\n");
        report.append("\n=== END STAGE 2 REPORT ===\n");

        return report.toString();
    }

    private void appendDistribution(StringBuilder report, String label, TimingDistribution distribution) {
        report.append(label)
              .append(": n=").append(distribution.samples);
        if (distribution.samples > 0) {
            report.append(", avg=").append(String.format("%.1f", distribution.avgMs)).append("ms")
                  .append(", p50=").append(distribution.p50Ms).append("ms")
                  .append(", p95=").append(distribution.p95Ms).append("ms")
                  .append(", min/max=").append(distribution.minMs)
                  .append("/").append(distribution.maxMs).append("ms");
        }
        if (distribution.invalidSamples > 0) {
            report.append(", invalid=").append(distribution.invalidSamples);
        }
        report.append("\n");
    }

    // =============================================================================
    // MARKING ANALYSIS
    // =============================================================================
    
    /**
     * Get marking evolution over time
     */
    public ArrayList<MarkingSnapshot> getMarkingEvolution(String placeName, int workflowBase) {
        ArrayList<MarkingSnapshot> snapshots = new ArrayList<>();
        
        String sql = 
            "SELECT * " +   // arcValue is absent from databases written before it was recorded
            "FROM CONSOLIDATED_MARKING_EVOLUTION " +
            "WHERE placeName = ? " +
            "  AND workflowBase = ? " +
            "ORDER BY timestamp";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setString(1, placeName);
            pstmt.setInt(2, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            boolean hasArc = false;
            java.sql.ResultSetMetaData meta = rs.getMetaData();
            for (int c = 1; c <= meta.getColumnCount(); c++)
                if ("ARCVALUE".equalsIgnoreCase(meta.getColumnName(c))) hasArc = true;
            
            while (rs.next()) {
                MarkingSnapshot snapshot = new MarkingSnapshot();
                snapshot.tokenId = rs.getInt("tokenId");
                snapshot.timestamp = rs.getLong("timestamp");
                snapshot.marking = rs.getInt("marking");
                snapshot.bufferSize = rs.getInt("bufferSize");
                snapshot.toPlace = rs.getString("toPlace");
                snapshot.transitionId = rs.getString("transitionId");
                snapshot.eventType = rs.getString("eventType");
                snapshot.arcValue = hasArc ? rs.getString("arcValue") : null;
                snapshots.add(snapshot);
            }
            
            logger.info("Retrieved " + snapshots.size() + " marking snapshots for " + placeName);
            
        } catch (SQLException e) {
            logger.error("Error retrieving marking evolution", e);
        }
        
        return snapshots;
    }
    
    /**
     * Get GENERATED events from Event Generator for a workflow.
     * These events are stored in CONSOLIDATED_TRANSITION_FIRINGS with eventType='GENERATED'
     * and are needed by TokenAnimator to determine when child tokens were created.
     */
    public ArrayList<MarkingSnapshot> getGeneratedEvents(int workflowBase) {
        ArrayList<MarkingSnapshot> snapshots = new ArrayList<>();
        
        String sql = 
            "SELECT tokenId, timestamp, toPlace, transitionId, eventType, bufferSize " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
            "WHERE workflowBase = ? " +
            "  AND eventType = 'GENERATED' " +
            "ORDER BY timestamp";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            while (rs.next()) {
                MarkingSnapshot snapshot = new MarkingSnapshot();
                snapshot.tokenId = rs.getInt("tokenId");
                snapshot.timestamp = rs.getLong("timestamp");
                snapshot.marking = 0;  // GENERATED events don't have marking
                snapshot.bufferSize = rs.getInt("bufferSize");
                snapshot.toPlace = rs.getString("toPlace");
                snapshot.transitionId = rs.getString("transitionId");
                snapshot.eventType = rs.getString("eventType");
                snapshots.add(snapshot);
            }
            
            logger.info("Retrieved " + snapshots.size() + " GENERATED events for workflowBase " + workflowBase);
            
        } catch (SQLException e) {
            logger.error("Error retrieving GENERATED events", e);
        }
        
        return snapshots;
    }
    
    /**
     * Verify bounded capacity (marking never exceeds capacity)
     */
    public boolean verifyBoundedCapacity(String placeName, int workflowBase, int expectedCapacity) {
        String sql = 
            "SELECT MAX(marking) as maxMarking " +
            "FROM CONSOLIDATED_MARKING_EVOLUTION " +
            "WHERE placeName = ? " +
            "  AND workflowBase = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setString(1, placeName);
            pstmt.setInt(2, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            if (rs.next()) {
                int maxMarking = rs.getInt("maxMarking");
                boolean bounded = maxMarking <= expectedCapacity;
                
                logger.info("Capacity verification for " + placeName + ": " +
                           "max marking=" + maxMarking + ", capacity=" + expectedCapacity + 
                           " - " + (bounded ? "PASS" : "FAIL"));
                
                return bounded;
            }
            
        } catch (SQLException e) {
            logger.error("Error verifying bounded capacity", e);
        }
        
        return false;
    }
    
    // =============================================================================
    // CONCURRENCY ANALYSIS
    // =============================================================================
    
    /**
     * Analyze inter-arrival times (how tokens arrive at place)
     */
    public ArrayList<InterArrival> getInterArrivalTimes(String placeName, int workflowBase) {
        ArrayList<InterArrival> arrivals = new ArrayList<>();
        
        String sql = 
            "SELECT tokenId, timestamp, " +
            "       timestamp - LAG(timestamp, 1, timestamp) OVER (ORDER BY timestamp) as interArrival " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
            "WHERE toPlace = ? " +
            "  AND eventType = 'BUFFERED' " +
            "  AND workflowBase = ? " +
            "ORDER BY timestamp";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setString(1, placeName);
            pstmt.setInt(2, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            boolean first = true;
            while (rs.next()) {
                if (first) {
                    first = false;
                    continue; // Skip first record (no previous arrival)
                }
                
                InterArrival arrival = new InterArrival();
                arrival.tokenId = rs.getInt("tokenId");
                arrival.timestamp = rs.getLong("timestamp");
                arrival.interArrivalTime = rs.getLong("interArrival");
                arrivals.add(arrival);
            }
            
            logger.info("Retrieved " + arrivals.size() + " inter-arrival measurements");
            
        } catch (SQLException e) {
            logger.error("Error analyzing inter-arrival times", e);
        }
        
        return arrivals;
    }
    
    // =============================================================================
    // PRIORITY ANALYSIS (Cross-Version)
    // =============================================================================
    
    /**
     * Analyze priority behavior between workflow versions
     * 
     * Compares queue times and processing order when tokens from different
     * versions (v001, v002, etc.) compete for the same service queue.
     * 
     * Priority expectations:
     * - v001 (workflowBase 1000000) = High priority
     * - v002 (workflowBase 2000000) = Low priority
     * - Higher priority tokens should have lower queue times when competing
     * 
     * Fork-derived tokens are tracked separately for genealogy, but a fork-derived
     * token that actually executes a business service is still a real queue sample.
     * Stage-3 shared-service analysis therefore includes every logical service
     * execution and scopes comparisons to the same physical place.
     * 
     * @return PriorityAnalysis containing cross-version comparison results
     */
    public PriorityAnalysis analyzePriority() {
        PriorityAnalysis analysis = new PriorityAnalysis();
        
        // Query SERVICECONTRIBUTION for all versions, looking for overlapping time windows
        String sql = 
            "SELECT WORKFLOWBASE, SEQUENCEID, SERVICENAME, OPERATION, ARRIVALTIME, QUEUETIME, " +
            "       SERVICETIME, TOTALTIME, BUFFERSIZE " +
            "FROM SERVICECONTRIBUTION " +
            "WHERE SERVICENAME IN ('v001', 'v002', 'v003', 'v004', 'v005') " +
            "ORDER BY ARRIVALTIME";
        
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            
            // Collect all service contributions by version
            ArrayList<ServiceContribution> allContributions = new ArrayList<>();
            ArrayList<ServiceContribution> rootTokenContributions = new ArrayList<>();
            
            while (rs.next()) {
                ServiceContribution sc = new ServiceContribution();
                sc.workflowBase = rs.getLong("WORKFLOWBASE");
                sc.sequenceId = rs.getInt("SEQUENCEID");
                sc.serviceName = rs.getString("SERVICENAME");
                sc.operation = rs.getString("OPERATION");
                sc.arrivalTime = rs.getLong("ARRIVALTIME");
                sc.queueTime = rs.getLong("QUEUETIME");
                sc.serviceTime = rs.getLong("SERVICETIME");
                sc.totalTime = rs.getLong("TOTALTIME");
                sc.bufferSize = rs.getInt("BUFFERSIZE");
                
                // Derive version number from serviceName (v001 -> 1, v002 -> 2)
                sc.versionNumber = Integer.parseInt(sc.serviceName.substring(1));
                
                // NEW ENCODING: childTokenId = parentTokenId + branchNumber
                // branchNumber is tokenId % 100 (1, 2, 3... for branches, 0 for parent)
                sc.branchNumber = sc.sequenceId % 100;
                sc.joinCount = 0;  // Not embedded in new encoding
                sc.isForkedToken = (sc.branchNumber >= 1);
                
                allContributions.add(sc);
                
                // Track per-version statistics (all tokens)
                analysis.versionStats.computeIfAbsent(sc.versionNumber, k -> new VersionStats(sc.versionNumber));
                VersionStats stats = analysis.versionStats.get(sc.versionNumber);
                stats.tokenCount++;
                stats.totalQueueTime += sc.queueTime;
                stats.totalServiceTime += sc.serviceTime;
                if (sc.queueTime < stats.minQueueTime) stats.minQueueTime = sc.queueTime;
                if (sc.queueTime > stats.maxQueueTime) stats.maxQueueTime = sc.queueTime;
                
                // Separate tracking for root tokens vs forked tokens
                if (sc.isForkedToken) {
                    analysis.forkedTokenSamples++;
                    analysis.joinCompletions.add(sc);
                } else {
                    analysis.rootTokenSamples++;
                    rootTokenContributions.add(sc);
                    
                    // Track root token stats separately
                    analysis.rootTokenStats.computeIfAbsent(sc.versionNumber, k -> new VersionStats(sc.versionNumber));
                    VersionStats rootStats = analysis.rootTokenStats.get(sc.versionNumber);
                    rootStats.tokenCount++;
                    rootStats.totalQueueTime += sc.queueTime;
                    rootStats.totalServiceTime += sc.serviceTime;
                    if (sc.queueTime < rootStats.minQueueTime) rootStats.minQueueTime = sc.queueTime;
                    if (sc.queueTime > rootStats.maxQueueTime) rootStats.maxQueueTime = sc.queueTime;
                }
            }
            
            analysis.totalSamples = allContributions.size();
            
            // Calculate averages for all tokens
            for (VersionStats stats : analysis.versionStats.values()) {
                if (stats.tokenCount > 0) {
                    stats.avgQueueTime = (double) stats.totalQueueTime / stats.tokenCount;
                    stats.avgServiceTime = (double) stats.totalServiceTime / stats.tokenCount;
                }
            }
            
            // Calculate averages for root tokens only
            for (VersionStats stats : analysis.rootTokenStats.values()) {
                if (stats.tokenCount > 0) {
                    stats.avgQueueTime = (double) stats.totalQueueTime / stats.tokenCount;
                    stats.avgServiceTime = (double) stats.totalServiceTime / stats.tokenCount;
                }
            }
            
            // =========================================================================
            // CORRELATE PLACE NAMES: Match each ServiceContribution to its Petri net place
            // by looking up T_in entries in CONSOLIDATED_TRANSITION_FIRINGS
            // =========================================================================
            correlatePlaceNames(conn, allContributions);
            
            // Build shared physical-place map and retain the logical input transition
            // used by each version. Different transition IDs at the same physical place
            // are direct evidence that one service process is playing different roles.
            for (ServiceContribution sc : allContributions) {
                if (sc.placeName != null) {
                    analysis.placeToVersions
                        .computeIfAbsent(sc.placeName, k -> new HashSet<>())
                        .add(sc.versionNumber);
                    if (sc.transitionId != null) {
                        analysis.placeToVersionTransitions
                            .computeIfAbsent(sc.placeName, k -> new HashMap<>())
                            .computeIfAbsent(sc.versionNumber, k -> new HashSet<>())
                            .add(sc.transitionId);
                    }
                }
            }
            // Shared places = physical services with traffic from 2+ versions.
            for (Map.Entry<String, Set<Integer>> entry : analysis.placeToVersions.entrySet()) {
                if (entry.getValue().size() > 1) {
                    analysis.sharedPlaces.add(entry.getKey());
                }
            }
            
            logger.info("Shared services (cross-version): " + analysis.sharedPlaces);
            
            // Every logical service execution at a shared physical place is relevant.
            // Do not discard fork-derived survivors: P2/P4/P5 executions remain real
            // queue consumers even though their physical token IDs descend from a fork.
            ArrayList<ServiceContribution> sharedServiceContributions = new ArrayList<>();
            for (ServiceContribution sc : allContributions) {
                if (sc.placeName != null && analysis.sharedPlaces.contains(sc.placeName)) {
                    sharedServiceContributions.add(sc);
                }
            }
            analysis.sharedServiceSamples = sharedServiceContributions.size();
            
            // Legacy analyses are retained for comparison only.
            findContentionPoints(allContributions, analysis);
            findRootTokenContentionPoints(rootTokenContributions, analysis);
            
            // Stage 3 primary metric: simultaneous waiting at the SAME physical service.
            findSharedServiceContentionPoints(sharedServiceContributions, analysis);
            
            detectPriorityInversions(allContributions, analysis);
            detectRootTokenPriorityInversions(rootTokenContributions, analysis);
            detectSharedServicePriorityInversions(analysis);
            
            // Calculate priority effectiveness
            calculatePriorityEffectiveness(analysis);
            calculateRootTokenPriorityEffectiveness(analysis);
            calculateSharedServicePriorityEffectiveness(analysis);
            
            logger.info("Priority analysis complete: " + analysis.totalSamples + " samples (" +
                       analysis.rootTokenSamples + " root, " + analysis.forkedTokenSamples + " forked), " +
                       analysis.sharedPlaces.size() + " shared services, " +
                       analysis.sharedServiceContentionPoints.size() + " shared-service contention points, " +
                       analysis.sharedServiceInversions.size() + " shared-service inversions");
            
        } catch (SQLException e) {
            logger.error("Error analyzing priority", e);
        }
        
        return analysis;
    }
    
    /**
     * Correlate each ServiceContribution with its Petri net place name
     * by matching (workflowBase, tokenId, arrivalTime) to T_in entries
     * in CONSOLIDATED_TRANSITION_FIRINGS.
     * 
     * For each contribution, finds the T_in entry with the closest timestamp
     * at or before the arrival time. This identifies which service/place
     * the token was queued at when the SERVICECONTRIBUTION was recorded.
     */
    private void correlatePlaceNames(Connection conn, ArrayList<ServiceContribution> contributions) throws SQLException {
        // SERVICECONTRIBUTION stores workflow version in serviceName, not the
        // physical place name. Reconstruct place identity by pairing each token's
        // timing samples with its logical ENTER visits in execution order.
        //
        // This is intentionally one-to-one. A surviving fork token may visit
        // several places (for example P2 -> P4 -> P5), so independently choosing
        // the nearest earlier T_in event can attach later samples to an earlier
        // place. Order pairing preserves the token's actual execution sequence.
        String sql =
            "SELECT DISTINCT workflowBase, tokenId, timestamp, toPlace, transitionId " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
            "WHERE eventType = 'ENTER' " +
            "ORDER BY workflowBase, tokenId, timestamp";
        
        Map<String, ArrayList<String>> placeIndex = new HashMap<>();
        Map<String, ArrayList<String>> transitionIndex = new HashMap<>();
        Map<String, ArrayList<Long>> enterIndex = new HashMap<>();
        
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                long wb = rs.getLong("workflowBase");
                int tokenId = rs.getInt("tokenId");
                String key = wb + ":" + tokenId;
                placeIndex.computeIfAbsent(key, k -> new ArrayList<>())
                          .add(rs.getString("toPlace"));
                transitionIndex.computeIfAbsent(key, k -> new ArrayList<>())
                               .add(rs.getString("transitionId"));
                enterIndex.computeIfAbsent(key, k -> new ArrayList<>())
                          .add(rs.getLong("timestamp"));
            }
        }
        
        Map<String, ArrayList<ServiceContribution>> contributionIndex = new HashMap<>();
        for (ServiceContribution sc : contributions) {
            String key = sc.workflowBase + ":" + sc.sequenceId;
            contributionIndex.computeIfAbsent(key, k -> new ArrayList<>()).add(sc);
        }
        
        int matched = 0;
        int unmatched = 0;
        
        for (Map.Entry<String, ArrayList<ServiceContribution>> entry : contributionIndex.entrySet()) {
            ArrayList<ServiceContribution> tokenContributions = entry.getValue();
            tokenContributions.sort((a, b) -> Long.compare(a.arrivalTime, b.arrivalTime));
            ArrayList<String> places = placeIndex.get(entry.getKey());
            ArrayList<String> transitions = transitionIndex.get(entry.getKey());
            ArrayList<Long> enters = enterIndex.get(entry.getKey());
            
            if (places == null || places.isEmpty()) {
                unmatched += tokenContributions.size();
                continue;
            }
            
            int pairCount = Math.min(tokenContributions.size(), places.size());
            for (int i = 0; i < pairCount; i++) {
                ServiceContribution contribution = tokenContributions.get(i);
                contribution.placeName = places.get(i);
                if (transitions != null && i < transitions.size()) {
                    contribution.transitionId = transitions.get(i);
                }
                // A host records ENTER when it takes the token from the operation's queue (before reading its rules),
                // and BUFFERED, the arrival, when the token joined it.
                if (enters != null && i < enters.size() && enters.get(i) >= contribution.arrivalTime) {
                    contribution.dequeueTime = enters.get(i);
                }
                matched++;
            }
            unmatched += tokenContributions.size() - pairCount;
        }
        
        logger.info("Place correlation: " + matched + " matched, " + unmatched +
                    " unmatched out of " + contributions.size());
    }
    
    /**
     * Find points in time where tokens from different versions were competing
     */
    private void findContentionPoints(ArrayList<ServiceContribution> contributions, PriorityAnalysis analysis) {
        // Group by approximate time window (within 1 second)
        long WINDOW_MS = 1000;
        
        for (int i = 0; i < contributions.size(); i++) {
            ServiceContribution sc1 = contributions.get(i);
            
            for (int j = i + 1; j < contributions.size(); j++) {
                ServiceContribution sc2 = contributions.get(j);
                
                // Stop if we're past the time window
                if (sc2.arrivalTime - sc1.arrivalTime > WINDOW_MS) {
                    break;
                }
                
                // Check if different versions and both had buffer (queue contention)
                if (sc1.versionNumber != sc2.versionNumber && 
                    (sc1.bufferSize > 0 || sc2.bufferSize > 0)) {
                    
                    ContentionPoint cp = new ContentionPoint();
                    cp.timestamp = sc1.arrivalTime;
                    cp.highPriorityToken = (sc1.versionNumber < sc2.versionNumber) ? sc1 : sc2;
                    cp.lowPriorityToken = (sc1.versionNumber < sc2.versionNumber) ? sc2 : sc1;
                    cp.timeDelta = Math.abs(sc2.arrivalTime - sc1.arrivalTime);
                    
                    // High priority should have lower queue time
                    cp.highPriorityQueueTime = cp.highPriorityToken.queueTime;
                    cp.lowPriorityQueueTime = cp.lowPriorityToken.queueTime;
                    cp.priorityRespected = cp.highPriorityQueueTime <= cp.lowPriorityQueueTime;
                    
                    // Track if either token is a forked token (join participant)
                    cp.involvesForkedToken = cp.highPriorityToken.isForkedToken || cp.lowPriorityToken.isForkedToken;
                    cp.sharedPlace = (sc1.placeName != null && sc1.placeName.equals(sc2.placeName)) ? sc1.placeName : null;
                    
                    analysis.contentionPoints.add(cp);
                }
            }
        }
    }
    
    /**
     * Find contention points for ROOT TOKENS ONLY (excludes join participants)
     */
    private void findRootTokenContentionPoints(ArrayList<ServiceContribution> rootContributions, PriorityAnalysis analysis) {
        long WINDOW_MS = 1000;
        
        for (int i = 0; i < rootContributions.size(); i++) {
            ServiceContribution sc1 = rootContributions.get(i);
            
            for (int j = i + 1; j < rootContributions.size(); j++) {
                ServiceContribution sc2 = rootContributions.get(j);
                
                if (sc2.arrivalTime - sc1.arrivalTime > WINDOW_MS) {
                    break;
                }
                
                if (sc1.versionNumber != sc2.versionNumber && 
                    (sc1.bufferSize > 0 || sc2.bufferSize > 0)) {
                    
                    ContentionPoint cp = new ContentionPoint();
                    cp.timestamp = sc1.arrivalTime;
                    cp.highPriorityToken = (sc1.versionNumber < sc2.versionNumber) ? sc1 : sc2;
                    cp.lowPriorityToken = (sc1.versionNumber < sc2.versionNumber) ? sc2 : sc1;
                    cp.timeDelta = Math.abs(sc2.arrivalTime - sc1.arrivalTime);
                    cp.highPriorityQueueTime = cp.highPriorityToken.queueTime;
                    cp.lowPriorityQueueTime = cp.lowPriorityToken.queueTime;
                    cp.priorityRespected = cp.highPriorityQueueTime <= cp.lowPriorityQueueTime;
                    cp.involvesForkedToken = false;
                    cp.sharedPlace = (sc1.placeName != null && sc1.placeName.equals(sc2.placeName)) ? sc1.placeName : null;
                    
                    analysis.rootTokenContentionPoints.add(cp);
                }
            }
        }
    }
    
    /**
     * Detect cases where low priority tokens were processed before high priority ones
     */
    private void detectPriorityInversions(ArrayList<ServiceContribution> contributions, PriorityAnalysis analysis) {
        // Sort by completion time (arrival + total time)
        ArrayList<ServiceContribution> byCompletion = new ArrayList<>(contributions);
        byCompletion.sort((a, b) -> Long.compare(a.arrivalTime + a.totalTime, b.arrivalTime + b.totalTime));
        
        for (int i = 0; i < byCompletion.size(); i++) {
            ServiceContribution completed = byCompletion.get(i);
            long completionTime = completed.arrivalTime + completed.totalTime;
            
            // Check if any higher priority token arrived before this one completed
            // but was still waiting when this one finished
            for (ServiceContribution other : contributions) {
                if (other == completed) continue;
                
                // other is higher priority (lower version number)
                // other arrived before completed finished
                // other finished after completed finished (was still waiting)
                if (other.versionNumber < completed.versionNumber &&
                    other.arrivalTime < completionTime &&
                    (other.arrivalTime + other.totalTime) > completionTime) {
                    
                    PriorityInversion inv = new PriorityInversion();
                    inv.highPriorityToken = other;
                    inv.lowPriorityToken = completed;
                    inv.inversionTime = completionTime - other.arrivalTime;
                    inv.involvesForkedToken = other.isForkedToken || completed.isForkedToken;
                    
                    analysis.priorityInversions.add(inv);
                }
            }
        }
    }
    
    /**
     * Detect priority inversions for ROOT TOKENS ONLY (excludes join participants)
     */
    private void detectRootTokenPriorityInversions(ArrayList<ServiceContribution> rootContributions, PriorityAnalysis analysis) {
        ArrayList<ServiceContribution> byCompletion = new ArrayList<>(rootContributions);
        byCompletion.sort((a, b) -> Long.compare(a.arrivalTime + a.totalTime, b.arrivalTime + b.totalTime));
        
        for (int i = 0; i < byCompletion.size(); i++) {
            ServiceContribution completed = byCompletion.get(i);
            long completionTime = completed.arrivalTime + completed.totalTime;
            
            for (ServiceContribution other : rootContributions) {
                if (other == completed) continue;
                
                if (other.versionNumber < completed.versionNumber &&
                    other.arrivalTime < completionTime &&
                    (other.arrivalTime + other.totalTime) > completionTime) {
                    
                    PriorityInversion inv = new PriorityInversion();
                    inv.highPriorityToken = other;
                    inv.lowPriorityToken = completed;
                    inv.inversionTime = completionTime - other.arrivalTime;
                    inv.involvesForkedToken = false;
                    
                    analysis.rootTokenInversions.add(inv);
                }
            }
        }
    }
    
    /**
     * Calculate overall priority effectiveness metrics
     */
    private void calculatePriorityEffectiveness(PriorityAnalysis analysis) {
        if (analysis.contentionPoints.isEmpty()) {
            analysis.priorityEffectiveness = 1.0; // No contention = perfect
            return;
        }
        
        long respectedCount = analysis.contentionPoints.stream()
            .filter(cp -> cp.priorityRespected)
            .count();
        
        analysis.priorityEffectiveness = (double) respectedCount / analysis.contentionPoints.size();
        
        // Calculate average queue time advantage for high priority
        double totalAdvantage = 0;
        for (ContentionPoint cp : analysis.contentionPoints) {
            totalAdvantage += (cp.lowPriorityQueueTime - cp.highPriorityQueueTime);
        }
        analysis.avgQueueTimeAdvantage = totalAdvantage / analysis.contentionPoints.size();
    }
    
    /**
     * Calculate priority effectiveness for ROOT TOKENS ONLY
     */
    private void calculateRootTokenPriorityEffectiveness(PriorityAnalysis analysis) {
        if (analysis.rootTokenContentionPoints.isEmpty()) {
            analysis.rootTokenPriorityEffectiveness = 1.0;
            return;
        }
        
        long respectedCount = analysis.rootTokenContentionPoints.stream()
            .filter(cp -> cp.priorityRespected)
            .count();
        
        analysis.rootTokenPriorityEffectiveness = (double) respectedCount / analysis.rootTokenContentionPoints.size();
        
        double totalAdvantage = 0;
        for (ContentionPoint cp : analysis.rootTokenContentionPoints) {
            totalAdvantage += (cp.lowPriorityQueueTime - cp.highPriorityQueueTime);
        }
        analysis.rootTokenQueueTimeAdvantage = totalAdvantage / analysis.rootTokenContentionPoints.size();
    }
    
    /**
     * Find contention points scoped to SHARED SERVICES only.
     * Only compares root tokens from different versions that were at the SAME place.
     * This eliminates false positives where v001 is at RadiologyService and v002
     * is at TriageService - they never actually compete in the same queue.
     */
    private void findSharedServiceContentionPoints(ArrayList<ServiceContribution> sharedServiceContributions, PriorityAnalysis analysis) {
        for (int i = 0; i < sharedServiceContributions.size(); i++) {
            ServiceContribution sc1 = sharedServiceContributions.get(i);
            
            for (int j = i + 1; j < sharedServiceContributions.size(); j++) {
                ServiceContribution sc2 = sharedServiceContributions.get(j);
                
                if (sc1.versionNumber == sc2.versionNumber ||
                    sc1.placeName == null || !sc1.placeName.equals(sc2.placeName)) {
                    continue;
                }
                
                // Each operation has its own queue: tokens for different operations never compete.
                if (sc1.operation != null && sc2.operation != null && !sc1.operation.equals(sc2.operation)) {
                    continue;
                }
                ServiceContribution high = sc1.versionNumber < sc2.versionNumber ? sc1 : sc2;
                ServiceContribution low = sc1.versionNumber < sc2.versionNumber ? sc2 : sc1;
                if (high.dequeueTime > 0 && low.dequeueTime > 0) {
                    // Queue order is recorded: they competed when each joined the queue before the other was taken
                    // from it, and priority was respected when the higher-priority token was taken first.
                    if (high.arrivalTime < low.dequeueTime && low.arrivalTime < high.dequeueTime) {
                        ContentionPoint cp = new ContentionPoint();
                        cp.timestamp = Math.max(high.arrivalTime, low.arrivalTime);
                        cp.highPriorityToken = high;
                        cp.lowPriorityToken = low;
                        cp.timeDelta = Math.abs(high.arrivalTime - low.arrivalTime);
                        cp.highPriorityQueueTime = high.queueTime;
                        cp.lowPriorityQueueTime = low.queueTime;
                        cp.priorityRespected = high.dequeueTime <= low.dequeueTime;
                        cp.byQueueOrder = true;
                        cp.involvesForkedToken = high.isForkedToken || low.isForkedToken;
                        cp.sharedPlace = high.placeName;
                        analysis.sharedServiceContentionPoints.add(cp);
                    }
                    continue;
                }
                long highStart = high.arrivalTime + high.queueTime;
                long lowStart = low.arrivalTime + low.queueTime;
                long laterArrival = Math.max(high.arrivalTime, low.arrivalTime);
                long firstServiceStart = Math.min(highStart, lowStart);
                
                // Candidate overlap: BOTH tokens arrived before either invocation.
                // Invocation follows dequeue and rule processing; these timestamps
                // do not prove both tokens were queued at the dequeue decision.
                if (laterArrival <= firstServiceStart) {
                    ContentionPoint cp = new ContentionPoint();
                    cp.timestamp = laterArrival;
                    cp.highPriorityToken = high;
                    cp.lowPriorityToken = low;
                    cp.timeDelta = Math.abs(high.arrivalTime - low.arrivalTime);
                    cp.highPriorityQueueTime = high.queueTime;
                    cp.lowPriorityQueueTime = low.queueTime;
                    cp.priorityRespected = highStart <= lowStart;
                    cp.involvesForkedToken = high.isForkedToken || low.isForkedToken;
                    cp.sharedPlace = high.placeName;
                    analysis.sharedServiceContentionPoints.add(cp);
                }
            }
        }
    }
    
    /**
     * Detect invocation-order inversions among same-place overlap candidates.
     */
    private void detectSharedServicePriorityInversions(PriorityAnalysis analysis) {
        for (ContentionPoint cp : analysis.sharedServiceContentionPoints) {
            if (cp.priorityRespected) {
                continue;
            }
            PriorityInversion inv = new PriorityInversion();
            inv.highPriorityToken = cp.highPriorityToken;
            inv.lowPriorityToken = cp.lowPriorityToken;
            long highStart = cp.highPriorityToken.arrivalTime + cp.highPriorityToken.queueTime;
            long lowStart = cp.lowPriorityToken.arrivalTime + cp.lowPriorityToken.queueTime;
            inv.byQueueOrder = cp.byQueueOrder;
            inv.inversionTime = cp.byQueueOrder
                ? Math.max(0, cp.highPriorityToken.dequeueTime - cp.lowPriorityToken.dequeueTime)
                : Math.max(0, highStart - lowStart);
            inv.involvesForkedToken = cp.involvesForkedToken;
            analysis.sharedServiceInversions.add(inv);
        }
    }
    
    /**
     * Calculate priority effectiveness for SHARED SERVICES only
     */
    private void calculateSharedServicePriorityEffectiveness(PriorityAnalysis analysis) {
        if (analysis.sharedServiceContentionPoints.isEmpty()) {
            analysis.sharedServiceEffectiveness = 1.0; // No contention = perfect
            return;
        }
        
        long respectedCount = analysis.sharedServiceContentionPoints.stream()
            .filter(cp -> cp.priorityRespected)
            .count();
        
        analysis.sharedServiceEffectiveness = (double) respectedCount / analysis.sharedServiceContentionPoints.size();
        
        double totalAdvantage = 0;
        for (ContentionPoint cp : analysis.sharedServiceContentionPoints) {
            totalAdvantage += (cp.lowPriorityQueueTime - cp.highPriorityQueueTime);
        }
        analysis.sharedServiceQueueTimeAdvantage = totalAdvantage / analysis.sharedServiceContentionPoints.size();
    }
    
    /**
     * Generate priority analysis report
     */
    public String generatePriorityReport() {
        ServiceDisplayNames names = getServiceDisplayNames();
        PriorityAnalysis analysis = analyzePriority();
        StringBuilder report = new StringBuilder();
        
        report.append("\n=== STAGE 3 SHARED-SERVICE CONCURRENCY ANALYSIS ===\n\n");
        
        // 1. Sample breakdown
        report.append("1. SERVICE EXECUTION SAMPLE BREAKDOWN\n");
        report.append("   Total logical service executions: ").append(analysis.totalSamples).append("\n");
        report.append("   Root-token executions:            ").append(analysis.rootTokenSamples).append("\n");
        report.append("   Fork-derived executions:          ").append(analysis.forkedTokenSamples).append("\n");
        report.append("   Shared-service executions:        ").append(analysis.sharedServiceSamples).append("\n");
        report.append("   NOTE: fork-derived executions are included when they consume a shared service.\n\n");
        
        // 2. Shared services discovery
        report.append("2. SHARED SERVICES (Cross-Version Traffic)\n");
        if (analysis.sharedPlaces.isEmpty()) {
            report.append("   [INFO] No shared services detected - each version uses exclusive services\n");
            report.append("   Priority contention cannot be measured without shared services\n");
        } else {
            report.append("   Shared services:\n");
            for (String place : analysis.sharedPlaces) {
                Set<Integer> versions = analysis.placeToVersions.get(place);
                StringBuilder versionList = new StringBuilder();
                for (int v : versions) {
                    if (versionList.length() > 0) versionList.append(", ");
                    versionList.append("v").append(String.format("%03d", v));
                }
                report.append("     ").append(names.laneDescription(place, -1)).append(": ").append(versionList).append("\n");
                Map<Integer, Set<String>> roleMap = analysis.placeToVersionTransitions.get(place);
                if (roleMap != null) {
                    List<Integer> roleVersions = new ArrayList<>(roleMap.keySet());
                    roleVersions.sort(Integer::compareTo);
                    for (int version : roleVersions) {
                        report.append("       v").append(String.format("%03d", version))
                              .append(" logical T_in roles: ").append(roleMap.get(version)).append("\n");
                    }
                }
            }
            
            // Also show exclusive services for context
            report.append("   Exclusive services (no contention possible):\n");
            for (Map.Entry<String, Set<Integer>> entry : analysis.placeToVersions.entrySet()) {
                if (entry.getValue().size() == 1) {
                    int version = entry.getValue().iterator().next();
                    report.append("     ").append(names.laneDescription(entry.getKey(), -1))
                          .append(": v").append(String.format("%03d", version)).append(" only\n");
                }
            }
        }
        report.append("\n");
        
        // 3. Per-version statistics across all logical service executions
        report.append("3. VERSION STATISTICS (All Logical Service Executions)\n");
        report.append(String.format("   %-8s %-10s %-12s %-12s %-12s %-12s\n", 
            "Version", "Tokens", "Avg Queue", "Min Queue", "Max Queue", "Avg Service"));
        report.append("   " + "-".repeat(70) + "\n");
        
        List<Integer> sortedVersions = new ArrayList<>(analysis.versionStats.keySet());
        sortedVersions.sort(Integer::compareTo);
        for (int version : sortedVersions) {
            VersionStats stats = analysis.versionStats.get(version);
            report.append(String.format("   v%03d     %-10d %-12.1f %-12d %-12d %-12.1f\n",
                version, stats.tokenCount, stats.avgQueueTime, 
                stats.minQueueTime == Long.MAX_VALUE ? 0 : stats.minQueueTime, 
                stats.maxQueueTime, stats.avgServiceTime));
        }
        report.append("\n");
        
        // 4. SHARED SERVICE CONTENTION (primary metric)
        boolean queueOrder = !analysis.sharedServiceContentionPoints.isEmpty()
            && analysis.sharedServiceContentionPoints.stream().allMatch(cp -> cp.byQueueOrder);
        report.append(queueOrder
            ? "4. SHARED SERVICE CONTENTION (Both Waiting in the Same Operation's Queue)\n"
            : "4. SHARED SERVICE CONTENTION CANDIDATES (Both Arrived Before Invocation)\n");
        if (queueOrder) report.append("   Each token joined the queue (its arrival) before the other was taken from it (its ENTER).\n");
        report.append("   Total candidate comparisons: ").append(analysis.sharedServiceContentionPoints.size()).append("\n");
        
        if (!analysis.sharedServiceContentionPoints.isEmpty()) {
            long respected = analysis.sharedServiceContentionPoints.stream().filter(cp -> cp.priorityRespected).count();
            report.append("   Priority respected: ").append(respected)
                  .append("/").append(analysis.sharedServiceContentionPoints.size())
                  .append(" (").append(String.format("%.1f%%", analysis.sharedServiceEffectiveness * 100)).append(")\n");
            report.append("   Avg queue time advantage: ")
                  .append(String.format("%.1fms", analysis.sharedServiceQueueTimeAdvantage))
                  .append(" (positive = high priority faster)\n");
            
            // Show sample contention points grouped by place
            report.append("\n   Sample contention points (by shared service):\n");
            Map<String, List<ContentionPoint>> byPlace = new HashMap<>();
            for (ContentionPoint cp : analysis.sharedServiceContentionPoints) {
                byPlace.computeIfAbsent(cp.sharedPlace, k -> new ArrayList<>()).add(cp);
            }
            for (Map.Entry<String, List<ContentionPoint>> entry : byPlace.entrySet()) {
                report.append("   [").append(names.laneDescription(entry.getKey(), -1)).append("] ");
                List<ContentionPoint> cps = entry.getValue();
                long placeRespected = cps.stream().filter(cp -> cp.priorityRespected).count();
                report.append(placeRespected).append("/").append(cps.size()).append(" respected\n");
                
                int shown = 0;
                for (ContentionPoint cp : cps) {
                    if (shown++ >= 3) {
                        if (cps.size() > 3) {
                            report.append("     ... and ").append(cps.size() - 3).append(" more at ").append(names.laneDescription(entry.getKey(), -1)).append("\n");
                        }
                        break;
                    }
                    long highStart = cp.highPriorityToken.arrivalTime + cp.highPriorityToken.queueTime;
                    long lowStart = cp.lowPriorityToken.arrivalTime + cp.lowPriorityToken.queueTime;
                    if (cp.byQueueOrder) {
                        report.append(String.format("     v%03d (seq=%d, queued=%d, taken=%d) vs v%03d (seq=%d, queued=%d, taken=%d) %s\n",
                            cp.highPriorityToken.versionNumber, cp.highPriorityToken.sequenceId, cp.highPriorityToken.arrivalTime, cp.highPriorityToken.dequeueTime,
                            cp.lowPriorityToken.versionNumber, cp.lowPriorityToken.sequenceId, cp.lowPriorityToken.arrivalTime, cp.lowPriorityToken.dequeueTime,
                            cp.priorityRespected ? "[ORDER RESPECTED]" : "[ORDER INVERSION]"));
                        continue;
                    }
                    report.append(String.format("     v%03d (seq=%d, queue=%dms, start=%d) vs v%03d (seq=%d, queue=%dms, start=%d) %s\n",
                        cp.highPriorityToken.versionNumber, cp.highPriorityToken.sequenceId, cp.highPriorityQueueTime, highStart,
                        cp.lowPriorityToken.versionNumber, cp.lowPriorityToken.sequenceId, cp.lowPriorityQueueTime, lowStart,
                        cp.priorityRespected ? "[ORDER RESPECTED]" : "[ORDER INVERSION]"));
                }
            }
        } else if (!analysis.sharedPlaces.isEmpty()) {
            report.append("   [INFO] No temporal contention at shared services (tokens didn't overlap)\n");
        }
        report.append("\n");
        
        // 5. SHARED SERVICE INVERSIONS
        if (queueOrder) {
            report.append("5. SHARED SERVICE PRIORITY INVERSIONS\n");
            report.append("   An inversion: a lower-priority token was taken from the queue while a higher-priority token was waiting in it.\n");
        } else {
            report.append("5. SHARED SERVICE PRIORITY INVERSION CANDIDATES\n");
            report.append("   [NOTE] Arrival is recorded before queue insertion; invocation is recorded after dequeue and rule processing.\n");
            report.append("   A lower-priority token can be dequeued before the higher-priority token enters the queue, yet be invoked after its arrival.\n");
            report.append("   Queue insertion/dequeue timestamps are not recorded here; these candidates do not prove a scheduling violation.\n");
        }
        if (analysis.sharedServiceInversions.isEmpty()) {
            report.append(queueOrder ? "   [OK] No inversions: wherever two versions waited in the same queue, the higher priority was taken first\n"
                : "   [OK] No invocation-order inversion candidates at shared services\n");
        } else {
            report.append("   [WARN] ").append(analysis.sharedServiceInversions.size())
                  .append(queueOrder ? " inversions at shared services\n" : " invocation-order inversion candidates at shared services\n");
            
            int shown = 0;
            for (PriorityInversion inv : analysis.sharedServiceInversions) {
                if (shown++ >= 5) {
                    report.append("   ... and ").append(analysis.sharedServiceInversions.size() - 5).append(" more\n");
                    break;
                }
                if (inv.byQueueOrder) {
                    report.append(String.format("   - [%s] v%03d token %d was waiting when v%03d token %d was taken from the queue first (%dms earlier)\n",
                        names.laneDescription(inv.highPriorityToken.placeName, -1),
                        inv.highPriorityToken.versionNumber, inv.highPriorityToken.sequenceId,
                        inv.lowPriorityToken.versionNumber, inv.lowPriorityToken.sequenceId,
                        inv.inversionTime));
                    continue;
                }
                report.append(String.format("   - [%s] v%03d token %d arrived before v%03d token %d was invoked first (invocation-order difference: %dms; dequeue order unrecorded)\n",
                    names.laneDescription(inv.highPriorityToken.placeName, -1),
                    inv.highPriorityToken.versionNumber, inv.highPriorityToken.sequenceId,
                    inv.lowPriorityToken.versionNumber, inv.lowPriorityToken.sequenceId,
                    inv.inversionTime));
            }
        }
        report.append("\n");
        
        // 6. Legacy root token analysis (for comparison)
        report.append("6. LEGACY ROOT TOKEN ANALYSIS (Global - Includes Cross-Service Comparisons)\n");
        report.append("   Contention points: ").append(analysis.rootTokenContentionPoints.size()).append("\n");
        if (!analysis.rootTokenContentionPoints.isEmpty()) {
            long respected = analysis.rootTokenContentionPoints.stream().filter(cp -> cp.priorityRespected).count();
            report.append("   Priority respected: ").append(respected)
                  .append("/").append(analysis.rootTokenContentionPoints.size())
                  .append(" (").append(String.format("%.1f%%", analysis.rootTokenPriorityEffectiveness * 100)).append(")\n");
            report.append("   NOTE: This includes false positives from tokens at different services\n");
        }
        report.append("   Inversions: ").append(analysis.rootTokenInversions.size()).append("\n");
        report.append("\n");
        
        // 7. Fork-derived service executions (informational)
        report.append("7. FORK-DERIVED SERVICE EXECUTIONS\n");
        report.append("   Fork-derived execution samples: ").append(analysis.joinCompletions.size()).append("\n");
        if (!analysis.joinCompletions.isEmpty()) {
            report.append("   These are real business-service executions by descendant tokens.\n");
            report.append("   They remain eligible for same-queue Stage-3 contention analysis.\n");
            
            // Show breakdown by version
            Map<Integer, Long> joinsByVersion = new HashMap<>();
            for (ServiceContribution sc : analysis.joinCompletions) {
                joinsByVersion.merge(sc.versionNumber, 1L, Long::sum);
            }
            report.append("   By version: ");
            List<Integer> joinVersions = new ArrayList<>(joinsByVersion.keySet());
            joinVersions.sort(Integer::compareTo);
            for (int version : joinVersions) {
                report.append("v").append(String.format("%03d", version)).append("=")
                      .append(joinsByVersion.get(version)).append(" ");
            }
            report.append("\n");
        }
        report.append("\n");
        
        // 8. Stage-3 evidence summary
        report.append("8. STAGE 3 EVIDENCE SUMMARY\n");
        if (analysis.sharedPlaces.isEmpty()) {
            report.append("   Shared-service concurrency: [NOT OBSERVED] no physical service saw multiple versions\n");
        } else if (analysis.sharedServiceContentionPoints.isEmpty()) {
            report.append("   Shared-service concurrency: [PARTIAL] shared services exist, but no arrival-to-invocation overlap was observed\n");
        } else {
            long respected = analysis.sharedServiceContentionPoints.stream()
                .filter(cp -> cp.priorityRespected).count();
            report.append("   Shared-service concurrency: [OBSERVED]\n");
            report.append("   Shared physical services: ").append(analysis.sharedPlaces.size()).append("\n");
            report.append("   Same-place overlap candidate comparisons: ")
                  .append(analysis.sharedServiceContentionPoints.size()).append("\n");
            report.append("   Lower-version start order respected: ")
                  .append(respected).append("/").append(analysis.sharedServiceContentionPoints.size())
                  .append(" (").append(String.format("%.1f%%", analysis.sharedServiceEffectiveness * 100)).append(")\n");
            report.append("   Invocation-order inversion candidates: ")
                  .append(analysis.sharedServiceInversions.size()).append("\n");
        }
        
        report.append("\n=== END STAGE 3 REPORT ===\n");
        
        return report.toString();
    }
    
    /**
     * Print priority report to console
     */
    public void printPriorityReport() {
        String report = generatePriorityReport();
        System.out.println(report);
        logger.info("Generated priority analysis report");
    }
    
    // =============================================================================
    // DATA CLASSES FOR PRIORITY ANALYSIS
    // =============================================================================
    
    /**
     * Service contribution record from SERVICECONTRIBUTION table
     */
    public static class ServiceContribution {
        public long workflowBase;
        public int sequenceId;
        public String serviceName;
        public String placeName;  // Actual physical Petri-net service/place
        public String transitionId;  // Logical T_in role used by this workflow at the place
        public String operation;  // The place's operation: each operation has its own queue
        public long arrivalTime;  // Joined the operation's queue (the host's EventReactor)
        public long dequeueTime;  // Taken from the queue: its ENTER (0 if unknown)
        public long queueTime;
        public long serviceTime;
        public long totalTime;
        public int bufferSize;
        public int versionNumber;  // Derived from serviceName
        public boolean isForkedToken;  // True if this executing token descends from a fork
        public int joinCount;  // Fork join count (2 = 2-way fork, etc.)
        public int branchNumber;  // Branch within the fork (1, 2, etc.)
    }
    
    /**
     * Per-version statistics
     */
    public static class VersionStats {
        public int versionNumber;
        public int tokenCount = 0;
        public long totalQueueTime = 0;
        public long totalServiceTime = 0;
        public double avgQueueTime = 0;
        public double avgServiceTime = 0;
        public long minQueueTime = Long.MAX_VALUE;
        public long maxQueueTime = 0;
        
        public VersionStats(int version) {
            this.versionNumber = version;
        }
    }
    
    /**
     * A point in time where tokens from different versions competed
     */
    public static class ContentionPoint {
        public long timestamp;
        public ServiceContribution highPriorityToken;
        public ServiceContribution lowPriorityToken;
        public long timeDelta;
        public long highPriorityQueueTime;
        public long lowPriorityQueueTime;
        public boolean priorityRespected;
        public boolean byQueueOrder;  // Judged by when each was taken from the queue, not by invocation
        public boolean involvesForkedToken;  // True if either token is a join participant
        public String sharedPlace;  // The shared service where contention occurred
    }
    
    /**
     * A case where low priority token was processed before high priority
     */
    public static class PriorityInversion {
        public ServiceContribution highPriorityToken;
        public ServiceContribution lowPriorityToken;
        public long inversionTime;
        public boolean byQueueOrder;  // Taken from the queue while the higher-priority token waited there
        public boolean involvesForkedToken;  // True if either token is a join participant
    }
    
    /**
     * Complete priority analysis results
     */
    public static class PriorityAnalysis {
        public int totalSamples = 0;
        public int rootTokenSamples = 0;  // Non-forked tokens only
        public int forkedTokenSamples = 0;  // Join participants
        public Map<Integer, VersionStats> versionStats = new HashMap<>();
        public Map<Integer, VersionStats> rootTokenStats = new HashMap<>();  // Stats for root tokens only
        public ArrayList<ContentionPoint> contentionPoints = new ArrayList<>();
        public ArrayList<ContentionPoint> rootTokenContentionPoints = new ArrayList<>();  // Filtered
        public ArrayList<PriorityInversion> priorityInversions = new ArrayList<>();
        public ArrayList<PriorityInversion> rootTokenInversions = new ArrayList<>();  // Filtered
        public ArrayList<ServiceContribution> joinCompletions = new ArrayList<>();  // Forked tokens
        public double priorityEffectiveness = 0;
        public double rootTokenPriorityEffectiveness = 0;  // Effectiveness excluding joins
        public double avgQueueTimeAdvantage = 0;
        public double rootTokenQueueTimeAdvantage = 0;
        
        // Shared service analysis (scoped to services with cross-version traffic)
        public Set<String> sharedPlaces = new HashSet<>();  // Physical places with traffic from 2+ versions
        public Map<String, Set<Integer>> placeToVersions = new HashMap<>();  // Place -> set of versions
        public Map<String, Map<Integer, Set<String>>> placeToVersionTransitions = new HashMap<>();
        public int sharedServiceSamples = 0;
        public ArrayList<ContentionPoint> sharedServiceContentionPoints = new ArrayList<>();
        public ArrayList<PriorityInversion> sharedServiceInversions = new ArrayList<>();
        public double sharedServiceEffectiveness = 0;
        public double sharedServiceQueueTimeAdvantage = 0;
        
        @Override
        public String toString() {
            return "PriorityAnalysis[samples=" + totalSamples + 
                   ", rootTokens=" + rootTokenSamples +
                   ", forkedTokens=" + forkedTokenSamples +
                   ", contentionPoints=" + contentionPoints.size() +
                   ", rootContentionPoints=" + rootTokenContentionPoints.size() +
                   ", sharedServiceContentionPoints=" + sharedServiceContentionPoints.size() +
                   ", inversions=" + priorityInversions.size() +
                   ", rootInversions=" + rootTokenInversions.size() +
                   ", sharedServiceInversions=" + sharedServiceInversions.size() +
                   ", effectiveness=" + String.format("%.1f%%", sharedServiceEffectiveness * 100) + "]";
        }
    }
    

    // =============================================================================
    // CANONICAL WORKFLOW RECONSTRUCTION
    // =============================================================================
    
    /**
     * Reconstruct logical workflow instances from the event stream.
     *
     * workflowBase identifies the deployed version range, not an individual
     * business transaction. A workflow instance is rooted at a GENERATED token.
     * Fork descendants are mapped back to that root through explicit genealogy.
     *
     * This is the authoritative Stage-1 correctness view. BUFFERED is queue state,
     * ENTER is one logical place execution, JOIN_CONSUMED is a consumed branch,
     * and workflow completion requires an explicit business TERMINATE.
     * Monitor acknowledgements are observations only.
     */
    public CanonicalWorkflowAnalysis analyzeCanonicalWorkflows(int workflowBase) {
        CanonicalWorkflowAnalysis analysis = new CanonicalWorkflowAnalysis();
        analysis.workflowBase = workflowBase;
        
        Map<Integer, Integer> parentByChild = new HashMap<>();
        Map<Integer, Set<Integer>> childrenByParent = new HashMap<>();
        Map<Integer, Set<String>> enterTransitionsByToken = new HashMap<>();
        Map<Integer, Set<String>> consumedTransitionsByToken = new HashMap<>();
        Map<Integer, Long> generatedAt = new TreeMap<>();
        
        try (Connection conn = getConnection()) {
            // 1. Workflow instances are born at GENERATED events.
            String generatedSql =
                "SELECT tokenId, MIN(timestamp) AS generatedAt " +
                "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? AND eventType = 'GENERATED' " +
                "GROUP BY tokenId ORDER BY tokenId";
            try (PreparedStatement pstmt = conn.prepareStatement(generatedSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int root = rs.getInt("tokenId");
                    long timestamp = rs.getLong("generatedAt");
                    generatedAt.put(root, timestamp);
                    analysis.generatedRoots.add(root);
                    WorkflowInstanceSummary instance = new WorkflowInstanceSummary();
                    instance.rootTokenId = root;
                    instance.generatedAt = timestamp;
                    instance.members.add(root);
                    analysis.instances.put(root, instance);
                }
            }
            
            // 2. Explicit fork genealogy defines family membership. DISTINCT is
            // required because more than one collector may observe the same relation.
            try {
                String genealogySql =
                    "SELECT DISTINCT parentTokenId, childTokenId " +
                    "FROM CONSOLIDATED_TOKEN_GENEALOGY " +
                    "WHERE workflowBase = ?";
                try (PreparedStatement pstmt = conn.prepareStatement(genealogySql)) {
                    pstmt.setInt(1, workflowBase);
                    ResultSet rs = pstmt.executeQuery();
                    while (rs.next()) {
                        int parent = rs.getInt("parentTokenId");
                        int child = rs.getInt("childTokenId");
                        parentByChild.put(child, parent);
                        childrenByParent.computeIfAbsent(parent, k -> new HashSet<>()).add(child);
                    }
                }
            } catch (SQLException e) {
                logger.warn("Canonical reconstruction: genealogy table unavailable: " + e.getMessage());
            }
            
            Set<Integer> distinctChildren = new HashSet<>();
            for (Map.Entry<Integer, Set<Integer>> entry : childrenByParent.entrySet()) {
                distinctChildren.addAll(entry.getValue());
                int root = resolveRootToken(entry.getKey(), parentByChild);
                WorkflowInstanceSummary instance = analysis.instances.get(root);
                for (int child : entry.getValue()) {
                    int childRoot = resolveRootToken(child, parentByChild);
                    if (childRoot != root || !analysis.generatedRoots.contains(childRoot)) {
                        analysis.orphanForkChildren++;
                    } else if (instance != null) {
                        instance.members.add(child);
                    }
                }
            }
            analysis.forkFamilies = childrenByParent.size();
            analysis.forkChildren = distinctChildren.size();
            
            // 3. ENTER, not BUFFERED, is one logical service/place execution.
            // SELECT DISTINCT protects the reconstruction if a collector payload
            // is accidentally ingested more than once.
            Set<String> seenVisits = new HashSet<>();
            String enterSql =
                "SELECT DISTINCT tokenId, toPlace, transitionId, timestamp " +
                "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? AND eventType = 'ENTER' " +
                "ORDER BY timestamp";
            try (PreparedStatement pstmt = conn.prepareStatement(enterSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int tokenId = rs.getInt("tokenId");
                    String place = rs.getString("toPlace");
                    String transition = rs.getString("transitionId");
                    long timestamp = rs.getLong("timestamp");
                    
                    enterTransitionsByToken.computeIfAbsent(tokenId, k -> new HashSet<>()).add(transition);
                    
                    String visitKey = tokenId + "|" + place + "|" + timestamp;
                    if (!seenVisits.add(visitKey)) {
                        continue;
                    }
                    
                    // Keep observed visits even when root provenance was not collected.
                    analysis.placeExecutions.put(place,
                        analysis.placeExecutions.getOrDefault(place, 0) + 1);
                    int root = resolveRootToken(tokenId, parentByChild);
                    WorkflowInstanceSummary instance = analysis.instances.get(root);
                    if (instance == null) {
                        analysis.unassignedPlaceVisits++;
                        continue;
                    }
                    
                    instance.members.add(tokenId);
                    instance.placeExecutions.put(place,
                        instance.placeExecutions.getOrDefault(place, 0) + 1);
                }
            }
            
            // 4. Count each observed join transition, including partial joins of a
            // larger fork family. JOIN_CONSUMED plus a continuation ENTER
            // accounts for the participating branches, not every original sibling.
            String consumedSql =
                "SELECT DISTINCT tokenId, transitionId " +
                "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? AND eventType = 'JOIN_CONSUMED'";
            try (PreparedStatement pstmt = conn.prepareStatement(consumedSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int tokenId = rs.getInt("tokenId");
                    String transition = rs.getString("transitionId");
                    consumedTransitionsByToken.computeIfAbsent(tokenId, k -> new HashSet<>()).add(transition);
                }
            }
            
            Set<String> completedJoinKeys = new HashSet<>();
            for (Map.Entry<Integer, Set<Integer>> fork : childrenByParent.entrySet()) {
                int parent = fork.getKey();
                Set<Integer> children = fork.getValue();
                Set<String> candidateJoinTransitions = new HashSet<>();
                for (int child : children) {
                    Set<String> transitions = consumedTransitionsByToken.get(child);
                    if (transitions != null) {
                        candidateJoinTransitions.addAll(transitions);
                    }
                }
                
                for (String transition : candidateJoinTransitions) {
                    int accountedChildren = 0;
                    boolean continuationObserved = false;
                    Set<Integer> participantRoots = new HashSet<>();
                    
                    for (int child : children) {
                        boolean consumed = consumedTransitionsByToken
                            .getOrDefault(child, Collections.emptySet()).contains(transition);
                        boolean entered = enterTransitionsByToken
                            .getOrDefault(child, Collections.emptySet()).contains(transition);
                        if (consumed || entered) {
                            accountedChildren++;
                            participantRoots.add(resolveRootToken(child, parentByChild));
                        }
                        if (entered) {
                            continuationObserved = true;
                        }
                    }
                    
                    boolean parentEntered = enterTransitionsByToken.getOrDefault(parent, Collections.emptySet()).contains(transition);
                    if (parentEntered) {
                        continuationObserved = true;
                        participantRoots.add(resolveRootToken(parent, parentByChild));
                    }
                    
                    if (participantRoots.size() > 1) {
                        analysis.joinFamilyViolations++;
                    }
                    
                    int participants = accountedChildren + (parentEntered ? 1 : 0);
                    String joinKey = resolveRootToken(parent, parentByChild) + "|" + transition;
                    if (participants >= 2 && continuationObserved && participantRoots.size() == 1
                            && completedJoinKeys.add(joinKey)) {
                        analysis.successfulJoins++;
                    }
                }
            }
            
            // 5. Record business hand-off to the Monitor separately from actual
            // acknowledgement. An EXIT to Monitor proves publication intent; the
            // service timing row proves acknowledgeTokenArrival actually executed.
            String handoffSql =
                "SELECT DISTINCT tokenId FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? AND eventType = 'EXIT' AND toPlace = 'MonitorService'";
            try (PreparedStatement pstmt = conn.prepareStatement(handoffSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int tokenId = rs.getInt("tokenId");
                    int root = resolveRootToken(tokenId, parentByChild);
                    WorkflowInstanceSummary instance = analysis.instances.get(root);
                    if (instance != null) {
                        instance.monitorHandoff = true;
                        analysis.monitorHandoffRoots.add(root);
                    }
                }
            }
            
            // SERVICEMEASUREMENTS is local to MonitorService and includes the
            // operation name, so it cleanly excludes writeCollectorData/admin traffic.
            String ackSql =
                "SELECT sequenceID, MIN(arrivalTime) AS arrivalTime " +
                "FROM SERVICEMEASUREMENTS " +
                "WHERE serviceName = 'MonitorService' " +
                "  AND operation = 'acknowledgeTokenArrival' " +
                "GROUP BY sequenceID";
            try (PreparedStatement pstmt = conn.prepareStatement(ackSql)) {
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int tokenId = rs.getInt("sequenceID");
                    int root = resolveRootToken(tokenId, parentByChild);
                    WorkflowInstanceSummary instance = analysis.instances.get(root);
                    if (instance != null) {
                        instance.monitorAcknowledged = true;
                        analysis.monitorAcknowledgedRoots.add(root);
                    }
                }
            } catch (SQLException e) {
                logger.warn("Canonical reconstruction: Monitor acknowledgement timing unavailable: " + e.getMessage());
            }
            
            // Explicit business TerminateNode paths are valid completion boundaries
            // for workflows such as invalid/declined branches.
            String terminateSql =
                "SELECT tokenId, MIN(timestamp) AS terminatedAt " +
                "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? " +
                "  AND (eventType = 'TERMINATE' OR toPlace = 'TERMINATE') " +
                "GROUP BY tokenId";
            try (PreparedStatement pstmt = conn.prepareStatement(terminateSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    int root = resolveRootToken(rs.getInt("tokenId"), parentByChild);
                    WorkflowInstanceSummary instance = analysis.instances.get(root);
                    if (instance != null) {
                        instance.businessTerminated = true;
                        long completedAt = rs.getLong("terminatedAt");
                        if (completedAt > 0 && (instance.completedAt == 0 || completedAt < instance.completedAt)) {
                            instance.completedAt = completedAt;
                        }
                        analysis.businessTerminatedRoots.add(root);
                    }
                }
            }
            
            // A token that failed at a place (FAILED) ends its workflow there, with the reason the host recorded.
            String failedSql =
                "SELECT * FROM CONSOLIDATED_TRANSITION_FIRINGS " +   // detail is absent from databases written before it was recorded
                "WHERE workflowBase = ? AND eventType = 'FAILED' ORDER BY timestamp";
            try (PreparedStatement pstmt = conn.prepareStatement(failedSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                boolean hasDetail = false;
                java.sql.ResultSetMetaData meta = rs.getMetaData();
                for (int c = 1; c <= meta.getColumnCount(); c++)
                    if ("DETAIL".equalsIgnoreCase(meta.getColumnName(c))) hasDetail = true;
                Set<Integer> counted = new HashSet<>();
                while (rs.next()) {
                    int tokenId = rs.getInt("tokenId");
                    if (!counted.add(tokenId)) continue;   // the same failure reported by more than one collector
                    int root = resolveRootToken(tokenId, parentByChild);
                    String place = rs.getString("fromPlace");
                    String reason = hasDetail ? rs.getString("detail") : null;
                    if (reason == null || reason.isEmpty()) reason = "see the host's log";
                    analysis.failures.computeIfAbsent(place == null ? "?" : place, k -> new TreeMap<>()).merge(reason, 1, Integer::sum);
                    analysis.failureRoots.computeIfAbsent(place == null ? "?" : place, k -> new TreeMap<>())
                        .computeIfAbsent(reason, k -> new java.util.TreeSet<>()).add(root);
                    // A workflow dropped as it arrived at its first place (its queue full, or its lifetime run out) was
                    // generated, though no place recorded it: count it as generated, and failed.
                    if (!analysis.instances.containsKey(root) && tokenId == root && tokenId % TOKEN_INCREMENT == 0) {
                        WorkflowInstanceSummary instance = new WorkflowInstanceSummary();
                        instance.rootTokenId = root;
                        instance.generatedAt = rs.getLong("timestamp");
                        instance.members.add(root);
                        analysis.instances.put(root, instance);
                        analysis.generatedRoots.add(root);
                    }
                    if (analysis.instances.containsKey(root)) analysis.failedRoots.add(root);
                }
            } catch (SQLException e) {
                logger.warn("Canonical reconstruction: failed tokens unavailable: " + e.getMessage());
            }

            // Admission/refusal and successful reroute are observations, not Place
            // executions or terminal failures. Count distinct recorded events.
            try (PreparedStatement pstmt = conn.prepareStatement(
                    "SELECT eventType, COUNT(*) AS n FROM (SELECT DISTINCT eventType, tokenId, timestamp, fromPlace, toPlace "
                    + "FROM CONSOLIDATED_TRANSITION_FIRINGS WHERE workflowBase = ? AND eventType IN "
                    + "('BUFFER_FULL', 'SERVICE_UNAVAILABLE', 'SERVICE_TIMEOUT', 'INVOCATION_FAILED', 'REROUTED')) AS events GROUP BY eventType")) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) analysis.infrastructureEvents.put(rs.getString("eventType"), rs.getInt("n"));
            } catch (SQLException e) {
                logger.warn("Canonical reconstruction: infrastructure events unavailable: " + e.getMessage());
            }

            // Duplicate token numbers a place resolved: a different token renamed, or a repeat delivery discarded.
            String numbersSql =
                "SELECT DISTINCT tokenId, fromPlace, detail, eventType FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? AND eventType IN ('RENAMED', 'REPEAT_DISCARDED') ORDER BY tokenId";
            try (PreparedStatement pstmt = conn.prepareStatement(numbersSql)) {
                pstmt.setInt(1, workflowBase);
                ResultSet rs = pstmt.executeQuery();
                while (rs.next()) {
                    String place = rs.getString("fromPlace");
                    if ("RENAMED".equals(rs.getString("eventType"))) {
                        // detail: "renamed from <old number>: ..."
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("renamed from (\\d+)")
                            .matcher(String.valueOf(rs.getString("detail")));
                        String from = m.find() ? m.group(1) : "?";
                        analysis.renamedTokens.add(from + " -> " + rs.getInt("tokenId") + " at " + place);
                    } else {
                        analysis.repeatDeliveries.add(rs.getInt("tokenId") + " at " + place);
                    }
                }
            } catch (SQLException e) {
                logger.warn("Canonical reconstruction: renamed tokens unavailable: " + e.getMessage());
            }
            
        } catch (SQLException e) {
            logger.error("Error reconstructing canonical workflows for workflowBase=" + workflowBase, e);
        }
        
        analysis.generatedWorkflows = analysis.generatedRoots.size();
        analysis.monitorHandoffs = analysis.monitorHandoffRoots.size();
        analysis.monitorAcknowledgements = analysis.monitorAcknowledgedRoots.size();
        analysis.businessTerminations = analysis.businessTerminatedRoots.size();
        
        analysis.completedRoots.addAll(analysis.businessTerminatedRoots);
        analysis.completedWorkflows = analysis.completedRoots.size();
        
        analysis.failedRoots.removeAll(analysis.completedRoots);
        analysis.failedWorkflows = analysis.failedRoots.size();
        analysis.incompleteRoots.addAll(analysis.generatedRoots);
        analysis.incompleteRoots.removeAll(analysis.completedRoots);
        analysis.incompleteRoots.removeAll(analysis.failedRoots);
        analysis.incompleteWorkflows = analysis.incompleteRoots.size();
        classifyAdmission(analysis, workflowBase, parentByChild);

        logger.info("Canonical reconstruction: generated=" + analysis.generatedWorkflows +
            ", completed=" + analysis.completedWorkflows +
            ", monitorAck=" + analysis.monitorAcknowledgements +
            ", forks=" + analysis.forkFamilies +
            ", joins=" + analysis.successfulJoins +
            ", orphanChildren=" + analysis.orphanForkChildren);
        
        return analysis;
    }
    
    private int resolveRootToken(int tokenId, Map<Integer, Integer> parentByChild) {
        int current = tokenId;
        Set<Integer> seen = new HashSet<>();
        while (parentByChild.containsKey(current) && seen.add(current)) {
            current = parentByChild.get(current);
        }
        return current;
    }
    
    // =============================================================================
    // SUMMARY REPORTS
    // =============================================================================
    
    /**
     * Generate comprehensive workflow analysis report
     */
    /**
     * A closed net: the run started from an initial marking (its generated tokens are base + 1, + 2, ..., not workflow
     * roots ending 00), so its tokens circulate until they expire and no workflow is expected to complete.
     */
    public boolean isClosedNet(int workflowBase) {
        try (Connection conn = getConnection()) { return isClosedNet(conn, workflowBase); }
        catch (SQLException e) { return false; }
    }
    private boolean isClosedNet(Connection conn, int workflowBase) throws SQLException {
        boolean any = false;
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT DISTINCT tokenId FROM CONSOLIDATED_TRANSITION_FIRINGS WHERE workflowBase = ? AND eventType = 'GENERATED'")) {
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            while (rs.next()) { any = true; if (rs.getInt("tokenId") % 100 == 0) return false; }
        }
        return any;
    }

    /** Each place's service intervals (ENTER to the next EXIT or TERMINATE there), for which places ran together. */
    private Map<String, List<long[]>> placeIntervals(Connection conn, int workflowBase) throws SQLException {
        Map<String, List<long[]>> intervals = new TreeMap<>();
        Map<String, Long> open = new HashMap<>();
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT timestamp, placeName, eventType FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                "WHERE workflowBase = ? AND eventType IN ('ENTER', 'EXIT', 'TERMINATE') ORDER BY timestamp")) {
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            while (rs.next()) {
                String place = rs.getString("placeName");
                if (place == null) continue;
                long at = rs.getLong("timestamp");
                if ("ENTER".equals(rs.getString("eventType"))) open.put(place, at);
                else { Long from = open.remove(place); if (from != null) intervals.computeIfAbsent(place, k -> new ArrayList<>()).add(new long[] {from, at}); }
            }
        }
        return intervals;
    }

    /** Section 1 for a closed net: rounds per place, how the run ended, and which places ran at the same time. */
    private void appendClosedNetSummary(StringBuilder report, int workflowBase, CanonicalWorkflowAnalysis canonical, ServiceDisplayNames names) {
        report.append("1. CLOSED NET (initial marking)\n");
        report.append("   Marked tokens:             ").append(canonical.generatedWorkflows).append("\n");
        report.append("   A closed net circulates its tokens until they expire: no workflow completes, and that is expected.\n");
        int min = Integer.MAX_VALUE, max = 0;
        report.append("   Rounds per place:\n");
        for (Map.Entry<String, Integer> e : canonical.placeExecutions.entrySet()) {
            report.append("     ").append(names.describe(workflowBase, e.getKey())).append(": ").append(e.getValue()).append("\n");
            min = Math.min(min, e.getValue()); max = Math.max(max, e.getValue());
        }
        if (max > 0) report.append("   Fairness:                  ").append(min).append(" to ").append(max).append(" rounds per place")
                           .append(max - min <= 1 ? " (even)" : "").append("\n");
        int expired = 0, other = 0;
        for (Map<String, Integer> byReason : canonical.failures.values())
            for (Map.Entry<String, Integer> r : byReason.entrySet()) if (r.getKey().startsWith("expired")) expired += r.getValue(); else other += r.getValue();
        report.append("   Ended:                     ").append(expired > 0 ? expired + " token(s) expired when their lifetime ran out" : "no token expired before collection").append("\n");
        if (other > 0)
            for (Map.Entry<String, Map<String, Integer>> place : canonical.failures.entrySet())
                for (Map.Entry<String, Integer> reason : place.getValue().entrySet())
                    if (!reason.getKey().startsWith("expired"))
                        report.append("     ").append(reason.getValue()).append(" failed at ").append(names.describe(workflowBase, place.getKey()))
                              .append(": ").append(reason.getKey()).append("\n")
                              .append(failedNumbers(canonical, place.getKey(), reason.getKey()));
        try (Connection conn = getConnection()) {
            Map<String, List<long[]>> intervals = placeIntervals(conn, workflowBase);
            List<String> places = new ArrayList<>(intervals.keySet());
            List<String> together = new ArrayList<>();
            for (int i = 0; i < places.size(); i++)
                for (int j = i + 1; j < places.size(); j++) {
                    int overlaps = 0;
                    for (long[] a : intervals.get(places.get(i))) for (long[] b : intervals.get(places.get(j))) if (a[0] < b[1] && b[0] < a[1]) overlaps++;
                    if (overlaps > 0) together.add(places.get(i).replace("_Place", "") + "+" + places.get(j).replace("_Place", "") + " (" + overlaps + "x)");
                }
            report.append("   Ran at the same time:      ").append(together.isEmpty() ? "none" : String.join(", ", together)).append("\n");
        } catch (SQLException e) {
            report.append("   Ran at the same time:      unavailable (").append(e.getMessage()).append(")\n");
        }
        report.append("   Observed join sites:        ").append(canonical.successfulJoins).append("\n");
        report.append("   Join-family violations:    ").append(canonical.joinFamilyViolations).append("\n");
        VersionIsolation isolation = versionIsolation(workflowBase);
        report.append(isolation.describe());
        report.append("   Structural result:         ").append(canonical.joinFamilyViolations != 0 || other != 0 || !isolation.holds() ? "[CHECK]"
                  : notCollected().isEmpty() ? "[OK]" : "[INCOMPLETE]").append("\n\n");
    }

    /** "[OK] BOUNDED: peak queue 3 of capacity 3": the capacity is the one the place recorded when it refused. */
    static String queueBound(PlaceAdmission queue) {
        if (queue.capacity < 0)
            return "[OK] BOUNDED: peak queue " + queue.peakQueue + ", capacity never reached (no refusal recorded)";
        boolean bounded = queue.peakQueue <= queue.capacity;
        return (bounded ? "[OK] BOUNDED" : "[FAIL] EXCEEDED") + ": peak queue " + queue.peakQueue
               + " of capacity " + queue.capacity + " (recorded at refusal)";
    }

    /** What happened to every generated workflow, and what each place's T_in admitted, refused and passed on. */
    private void appendAdmission(StringBuilder report, int workflowBase, CanonicalWorkflowAnalysis canonical, ServiceDisplayNames names) {
        report.append("ADMISSION AND OVERFLOW (recorded infrastructure outcomes)\n");
        report.append("   Workflow outcomes (each generated workflow counted once):\n");
        int accounted = 0;
        for (Map.Entry<String, Integer> outcome : canonical.outcomes.entrySet()) {
            accounted += outcome.getValue();
            report.append(String.format("     %-62s %5d", outcome.getKey() + ":", outcome.getValue()));
            if (OUTCOME_LOST.equals(outcome.getKey()) && outcome.getValue() > 0) report.append("  [CHECK]");
            report.append("\n");
        }
        report.append(String.format("     %-62s %s%n", "Accounted:", accounted + " of " + canonical.generatedWorkflows
                + (accounted == canonical.generatedWorkflows ? "" : "  [CHECK]")));
        if (!canonical.lostRoots.isEmpty())
            report.append("     A place records a token arriving when it takes it from its queue or refuses it: a lost\n")
                  .append("     token was dropped on the way, or was still queued when the records were collected.\n");
        report.append("   Per place:\n");
        for (Map.Entry<String, PlaceAdmission> entry : canonical.admission.entrySet()) {
            PlaceAdmission p = entry.getValue();
            int arrivals = p.firstArrivals + p.reroutedIn + p.fromEarlierPlace;
            if (arrivals == 0 && p.neverArrived == 0 && p.refused == 0) continue;
            report.append("     ").append(names.describe(workflowBase, entry.getKey())).append(":\n");
            report.append("       Arrivals:                            ").append(arrivals)
                  .append(" (first place reached ").append(p.firstArrivals)
                  .append(", rerouted here ").append(p.reroutedIn);
            if (p.fromEarlierPlace > 0) report.append(", from an earlier place ").append(p.fromEarlierPlace);
            report.append(")\n");
            if (p.neverArrived > 0)
                report.append("       Sent here, never recorded arriving:  ").append(p.neverArrived).append("  [CHECK]\n");
            report.append("       Refused, queue full:                 ").append(p.refused).append("\n");
            report.append("       Rerouted elsewhere after refusal:    ").append(p.reroutedOut).append("\n");
            report.append("       Dropped here:                        ").append(p.dropped).append("\n");
            report.append("       Entered the place:                   ").append(p.entered).append("\n");
            if (p.peakQueue >= 0)
                report.append("       Peak queue observed:                 ").append(p.peakQueue)
                      .append(p.capacity >= 0 ? " of capacity " + p.capacity : " (capacity never reached)").append("\n");
        }
        report.append("\n");
    }

    /** The hosts whose records the last collection ended without, each with the reason (the launcher left the list). */
    private static List<String> notCollected() {
        try {
            return org.btsn.deployment.CollectionReceipts.notCollected(
                java.nio.file.Path.of(org.btsn.deployment.CollectionReceipts.FOLDER));
        } catch (java.io.IOException e) {
            logger.warn("Could not read which hosts were not collected: " + e.getMessage());
            return List.of();
        }
    }

    /**
     * Version isolation, from what the hosts did: each place event of a version's tokens carries the version named in
     * the rules the host used for it. Hosts that did not record it (an older capture) leave it unrecorded, not wrong.
     */
    static final class VersionIsolation {
        final String version;
        int own, unrecorded;
        final List<String> others = new ArrayList<>();

        VersionIsolation(String version) { this.version = version; }

        boolean holds() { return others.isEmpty(); }

        String describe() {
            int recorded = own + others.size();
            StringBuilder text = new StringBuilder("   Version isolation:         ");
            if (recorded == 0) return text.append("not recorded by the hosts\n").toString();
            text.append(own).append(" of ").append(recorded).append(" place events used the rules of ").append(version)
                .append(unrecorded > 0 ? " (" + unrecorded + " more did not record it)" : "")
                .append(holds() ? " [OK]\n" : " [CHECK]\n");
            for (String other : others.subList(0, Math.min(10, others.size()))) text.append("     ").append(other).append("\n");
            if (others.size() > 10) text.append("     and ").append(others.size() - 10).append(" more\n");
            return text.toString();
        }
    }

    private VersionIsolation versionIsolation(int workflowBase) {
        VersionIsolation result = new VersionIsolation(VersionConstants.getVersionFromSequenceId(workflowBase));
        String sql = "SELECT * FROM CONSOLIDATED_TRANSITION_FIRINGS "   // rulesApplied is absent from older databases
            + "WHERE tokenId >= ? AND tokenId < ? AND eventType IN ('ENTER', 'EXIT', 'TERMINATE') ORDER BY timestamp";
        try (Connection conn = getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, workflowBase);
            ps.setLong(2, VersionConstants.getVersionRangeEnd(workflowBase));
            try (ResultSet rs = ps.executeQuery()) {
                boolean column = false;
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++)
                    column |= "rulesApplied".equalsIgnoreCase(rs.getMetaData().getColumnName(i));
                while (rs.next()) {
                    String applied = column ? rs.getString("rulesApplied") : null;
                    if (applied == null || applied.isEmpty()) result.unrecorded++;
                    else if (applied.equals(result.version)) result.own++;
                    else result.others.add("token " + rs.getLong("tokenId") + " " + rs.getString("eventType") + " at "
                        + rs.getString("placeName") + ": rules of " + applied);
                }
            }
        } catch (SQLException e) {
            logger.warn("Could not read which rules the hosts applied: " + e.getMessage());
        }
        return result;
    }

    public String generateWorkflowReport(int workflowBase) {
        ServiceDisplayNames names = getServiceDisplayNames();
        StringBuilder report = new StringBuilder();
        CanonicalWorkflowAnalysis canonical = analyzeCanonicalWorkflows(workflowBase);
        
        report.append("=== PETRI NET ANALYSIS REPORT ===\n");
        report.append("Workflow Base: ").append(workflowBase).append("\n\n");
        List<String> notCollected = notCollected();
        if (!notCollected.isEmpty()) {
            report.append("INCOMPLETE COLLECTION: this report has no records from\n");
            for (String host : notCollected) report.append("   ").append(host).append("\n");
            report.append("What those hosts did is unknown, not zero: a token sent to one shows below as never arriving.\n\n");
        }
        
        boolean closedNet = isClosedNet(workflowBase);
        if (closedNet) appendClosedNetSummary(report, workflowBase, canonical, names);
        else {
        report.append("1. CANONICAL WORKFLOW RECONSTRUCTION\n");
        report.append("   Generated workflows:       ").append(canonical.generatedWorkflows).append("\n");
        report.append("   Completed workflows:       ").append(canonical.completedWorkflows).append("\n");
        if (canonical.failedWorkflows > 0 || !canonical.failures.isEmpty()) {
            report.append("   Failed workflows:          ").append(canonical.failedWorkflows).append("\n");
            for (Map.Entry<String, Map<String, Integer>> place : canonical.failures.entrySet())
                for (Map.Entry<String, Integer> reason : place.getValue().entrySet())
                    report.append("     ").append(reason.getValue()).append(" failed at ")
                          .append(names.describe(workflowBase, place.getKey())).append(": ").append(reason.getKey()).append("\n")
                          .append(failedNumbers(canonical, place.getKey(), reason.getKey()));
        }
        if (!canonical.renamedTokens.isEmpty()) {
            report.append("   Duplicate numbers renamed: ").append(canonical.renamedTokens.size())
                  .append(" (a fork needed more token numbers than it held)\n");
            for (String rename : canonical.renamedTokens) report.append("     ").append(rename).append("\n");
        }
        if (!canonical.repeatDeliveries.isEmpty()) {
            report.append("   Repeat deliveries discarded: ").append(canonical.repeatDeliveries.size()).append("\n");
            for (String repeat : canonical.repeatDeliveries) report.append("     ").append(repeat).append("\n");
        }
        report.append("   Monitor handoffs:          ").append(canonical.monitorHandoffs).append("\n");
        report.append("   Monitor acknowledgements:  ").append(canonical.monitorAcknowledgements).append("\n");
        report.append("   Business terminations:     ").append(canonical.businessTerminations).append("\n");
        report.append("   Fork families:             ").append(canonical.forkFamilies).append("\n");
        report.append("   Fork children:             ").append(canonical.forkChildren).append("\n");
        report.append("   Observed join sites:        ").append(canonical.successfulJoins).append("\n");
        report.append("   Orphan fork children:      ").append(canonical.orphanForkChildren).append("\n");
        report.append("   Unassigned place visits:   ").append(canonical.unassignedPlaceVisits).append("\n");
        report.append("   Join-family violations:    ").append(canonical.joinFamilyViolations).append("\n");
        report.append("   Roots without business termination: ").append(canonical.incompleteWorkflows).append("\n");
        if (!canonical.lostRoots.isEmpty()) {
            report.append("     Lost in transit (sent, never recorded arriving): ").append(canonical.lostRoots.size())
                  .append(" ").append(canonical.lostRoots).append("\n");
        }
        Set<Integer> stillOpen = new java.util.TreeSet<>(canonical.incompleteRoots);
        stillOpen.removeAll(canonical.lostRoots);
        if (!stillOpen.isEmpty()) {
            report.append("     Roots still open at capture: ").append(stillOpen).append("\n");
        }

        VersionIsolation isolation = versionIsolation(workflowBase);
        report.append(isolation.describe());
        boolean canonicalOk = canonical.generatedWorkflows > 0 &&
                              canonical.orphanForkChildren == 0 &&
                              canonical.unassignedPlaceVisits == 0 &&
                              canonical.joinFamilyViolations == 0 &&
                              canonical.lostRoots.isEmpty() && isolation.holds();
        report.append("   Structural result:         ")
              .append(canonical.generatedWorkflows == 0 ? "[UNAVAILABLE: no GENERATED provenance]"
                  : !canonicalOk ? "[CHECK]" : notCollected.isEmpty() ? "[OK]" : "[INCOMPLETE]")
              .append("\n\n");
        
        if (canonical.generatedWorkflows == 0) {
            report.append("   Root provenance: unavailable; recorded place visits remain measurable.\n\n");
        }
        }
        if (!canonical.infrastructureEvents.isEmpty()) {
            report.append("INFRASTRUCTURE ROUTING OUTCOMES (not Place executions)\n");
            for (Map.Entry<String, Integer> event : canonical.infrastructureEvents.entrySet())
                report.append("   ").append(event.getKey()).append(": ").append(event.getValue()).append("\n");
            report.append("\n");
        }
        if (!closedNet && canonical.admissionActivity) appendAdmission(report, workflowBase, canonical, names);
        report.append("2. LOGICAL PLACE EXECUTIONS\n");
        if (canonical.placeExecutions.isEmpty()) {
            report.append("   No ENTER events recorded\n");
        } else {
            for (Map.Entry<String, Integer> entry : canonical.placeExecutions.entrySet()) {
                report.append("   ").append(names.describe(workflowBase, entry.getKey())).append(": ")
                      .append(entry.getValue()).append(" executions\n");
            }
        }
        report.append("\n");
        
        ForkJoinAnalysis forkJoin = analyzeForkJoin(workflowBase);
        report.append("3. FORK/JOIN DETAIL\n");
        report.append("   Forks detected (legacy cross-check): ").append(forkJoin.totalForks).append("\n");
        report.append("   Joined fork families (legacy cross-check): ").append(forkJoin.successfulJoins).append("\n");
        for (ForkGroup group : forkJoin.forkGroups) {
            report.append("   Fork from ").append(group.parentTokenId)
                  .append(" -> ").append(group.childTokenIds)
                  .append(group.joinSuccessful ? " [JOINED]" : " [INCOMPLETE]").append("\n");
        }
        report.append("\n");
        
        // Event pairing is an instrumentation-quality diagnostic only. It does
        // not decide logical workflow completion.
        ArrayList<TokenPath> unpaired = verifyTokenCompleteness(workflowBase);
        report.append("4. INSTRUMENTATION CONSISTENCY\n");
        report.append("   Unpaired place ENTER events: ").append(unpaired.size()).append("\n");
        for (TokenPath path : unpaired) {
            report.append("     - Token ").append(path.tokenId)
                  .append(" entered ").append(names.describe(workflowBase, path.placeName))
                  .append(" without a same-token EXIT/TERMINATE\n");
        }
        report.append("\n");
        
        report.append("5. PLACE RESIDENCE SAMPLES\n");
        ArrayList<String> places = getAllPlaces(workflowBase);
        for (String place : places) {
            PlaceStatistics stats = getPlaceStatistics(place, workflowBase);
            int logicalExecutions = canonical.placeExecutions.getOrDefault(place, 0);
            report.append("   Service/place: ").append(names.describe(workflowBase, place)).append("\n");
            report.append("     Logical executions: ").append(logicalExecutions).append("\n");
            report.append("     Paired timing samples: ").append(stats.tokenCount).append("\n");
            if (stats.tokenCount > 0) {
                report.append("     Avg residence: ").append(String.format("%.1f", stats.avgResidenceTime)).append("ms\n");
                report.append("     Min/Max: ").append(stats.minResidenceTime)
                      .append("/").append(stats.maxResidenceTime).append("ms\n");
            }
            // A call that failed at the place has no residence time: it is listed under Failed workflows above.
            int failedCalls = failedCalls(canonical).getOrDefault(place, 0);
            if (failedCalls > 0)
                report.append("     Failed calls: ").append(failedCalls).append(" (no residence time; see Failed workflows above)\n");
            if (stats.tokenCount > logicalExecutions || stats.tokenCount < logicalExecutions - failedCalls) {
                report.append("     [WARN] execution/timing-sample mismatch - inspect token identity\n");
            }
        }
        report.append("\n");
        
        report.append("6. CAPACITY VERIFICATION\n");
        for (String place : places) {
            PlaceAdmission queue = canonical.admission.get(place);
            report.append("   ").append(names.describe(workflowBase, place)).append(": ");
            if (queue != null && queue.peakQueue >= 0) {
                report.append(queueBound(queue)).append("\n");
                logger.info("Capacity verification for " + place + ": " + queueBound(queue));
            } else {
                // Older captures record no queue lengths: fall back to the place marking.
                boolean bounded = verifyBoundedCapacity(place, workflowBase, 50);
                report.append(bounded ? "[OK] BOUNDED" : "[FAIL] EXCEEDED").append(" (no queue lengths recorded)\n");
            }
        }
        
        report.append("\n7. DATA QUALITY\n");
        ArrayList<TokenPath> allPaths = getTokenPaths(workflowBase);
        long negativePaths = allPaths.stream().filter(p -> p.residenceTime < 0).count();
        report.append("   Reconstructed place paths: ").append(allPaths.size()).append("\n");
        if (negativePaths == 0) {
            report.append("   [OK] All paired residence times are non-negative\n");
        } else {
            report.append("   [WARN] ").append(negativePaths)
                  .append(" paths have negative residence time\n");
        }
        report.append("   NOTE: temporal distributions and canonical throughput are reported in Stage 2.\n");
        if (names.inferredExecutions() > 0) {
            report.append("   NOTE: older records lack captured business identities; unambiguous operation names are resolved from available catalogues.\n");
        }
        
        report.append("\n=== END REPORT ===\n");
        return report.toString();
    }
    
 // =============================================================================
 // TOKEN GENEALOGY ANALYSIS
 // =============================================================================

 /**
  * Analyze complete token genealogy (multi-generation lineage)
  * 
  * Tracks:
  * - Parent-child relationships across all generations
  * - Token family trees
  * - Generation depth
  * - Lineage paths from root to leaves
  * 
  * @param workflowBase Workflow base ID
  * @return Complete genealogy analysis
  */
 public GenealogyAnalysis analyzeGenealogy(int workflowBase) {
     GenealogyAnalysis genealogy = new GenealogyAnalysis();
     
     try (Connection conn = getConnection();
          Statement stmt = conn.createStatement()) {
         
         // Get all tokens in workflow
         String sql = "SELECT DISTINCT tokenId FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                      "WHERE workflowBase = " + workflowBase + " " +
                      "ORDER BY tokenId";
         
         ResultSet rs = stmt.executeQuery(sql);
         Set<Integer> allTokens = new HashSet<>();
         
         while (rs.next()) {
             allTokens.add(rs.getInt("tokenId"));
         }
         
         logger.info("GENEALOGY: Found " + allTokens.size() + " tokens for workflow " + workflowBase);
         
         // Build genealogy tree
         Map<Integer, TokenNode> tokenNodes = new HashMap<>();
         
         for (int tokenId : allTokens) {
             TokenNode node = new TokenNode();
             node.tokenId = tokenId;
             
             // NEW ENCODING: childTokenId = parentTokenId + branchNumber
             // branchNumber is tokenId % 100 (1, 2, 3... for branches, 0 for parent)
             int branchNumber = tokenId % 100;
             
             if (branchNumber >= 1) {
                 // This is a forked token
                 int parentId = tokenId - branchNumber;
                 node.parentTokenId = parentId;
                 node.generation = 1;  // Will be updated if parent is also forked
                 
                 // Extract fork info - with new encoding, we don't have joinCount embedded
                 // Just store the branch number
                 node.joinCount = 0;  // Will be computed from sibling count if needed
                 node.branchNumber = branchNumber;
                 
                 genealogy.forkedTokens.add(tokenId);
             } else {
                 // Base token (root of family tree)
                 node.parentTokenId = -1;
                 node.generation = 0;
                 genealogy.rootTokens.add(tokenId);
             }
             
             tokenNodes.put(tokenId, node);
         }
         
         // Build parent-child links
         for (TokenNode node : tokenNodes.values()) {
             if (node.parentTokenId != -1 && tokenNodes.containsKey(node.parentTokenId)) {
                 TokenNode parent = tokenNodes.get(node.parentTokenId);
                 parent.children.add(node.tokenId);
                 node.generation = parent.generation + 1;
                 genealogy.maxGeneration = Math.max(genealogy.maxGeneration, node.generation);
             }
         }
         
         // Build lineage paths for each token
         for (int tokenId : allTokens) {
             ArrayList<Integer> lineage = buildLineage(tokenId, tokenNodes);
             genealogy.lineages.put(tokenId, lineage);
             
             TokenNode node = tokenNodes.get(tokenId);
             if (node != null) {
                 genealogy.tokensByGeneration.computeIfAbsent(node.generation, k -> new ArrayList<>()).add(tokenId);
             }
         }
         
         // Identify complete families
         for (int rootId : genealogy.rootTokens) {
             TokenFamily family = buildFamily(rootId, tokenNodes);
             genealogy.families.add(family);
         }
         
         genealogy.totalTokens = allTokens.size();
         genealogy.tokenNodes = tokenNodes;
         
         logger.info("GENEALOGY: " + genealogy.rootTokens.size() + " root tokens, " +
                    genealogy.forkedTokens.size() + " forked tokens, " +
                    genealogy.maxGeneration + " max generation depth");
         
     } catch (SQLException e) {
         logger.error("Error analyzing genealogy for workflow " + workflowBase, e);
     }
     
     return genealogy;
 }

 /**
  * Build lineage path from token back to root
  * Returns: [root, parent, grandparent, ..., token]
  */
 private ArrayList<Integer> buildLineage(int tokenId, Map<Integer, TokenNode> nodes) {
     ArrayList<Integer> lineage = new ArrayList<>();
     int currentId = tokenId;
     
     while (currentId != -1) {
         lineage.add(0, currentId);  // Add at beginning
         TokenNode node = nodes.get(currentId);
         if (node == null || node.parentTokenId == -1) {
             break;
         }
         currentId = node.parentTokenId;
     }
     
     return lineage;
 }

 /**
  * Build complete family tree starting from a root token
  */
 private TokenFamily buildFamily(int rootId, Map<Integer, TokenNode> nodes) {
     TokenFamily family = new TokenFamily();
     family.rootTokenId = rootId;
     
     // Traverse tree depth-first
     Set<Integer> visited = new HashSet<>();
     collectDescendants(rootId, nodes, visited, family);
     
     family.totalMembers = visited.size();
     
     return family;
 }

 /**
  * Recursively collect all descendants
  */
 private void collectDescendants(int tokenId, Map<Integer, TokenNode> nodes, 
                                  Set<Integer> visited, TokenFamily family) {
     if (visited.contains(tokenId)) {
         return;
     }
     
     visited.add(tokenId);
     family.allMembers.add(tokenId);
     
     TokenNode node = nodes.get(tokenId);
     if (node != null && !node.children.isEmpty()) {
         for (int childId : node.children) {
             family.descendants.add(childId);
             collectDescendants(childId, nodes, visited, family);
         }
     }
 }

 /**
  * Get siblings of a token (tokens with same parent)
  */
 public ArrayList<Integer> getSiblings(int tokenId, GenealogyAnalysis genealogy) {
     ArrayList<Integer> siblings = new ArrayList<>();
     
     TokenNode node = genealogy.tokenNodes.get(tokenId);
     if (node == null || node.parentTokenId == -1) {
         return siblings;  // No siblings (root token or not found)
     }
     
     TokenNode parent = genealogy.tokenNodes.get(node.parentTokenId);
     if (parent != null) {
         for (int siblingId : parent.children) {
             if (siblingId != tokenId) {
                 siblings.add(siblingId);
             }
         }
     }
     
     return siblings;
 }

 /**
  * Get all ancestors of a token
  */
 public ArrayList<Integer> getAncestors(int tokenId, GenealogyAnalysis genealogy) {
     ArrayList<Integer> ancestors = new ArrayList<>();
     
     TokenNode node = genealogy.tokenNodes.get(tokenId);
     while (node != null && node.parentTokenId != -1) {
         ancestors.add(node.parentTokenId);
         node = genealogy.tokenNodes.get(node.parentTokenId);
     }
     
     return ancestors;
 }

 /**
  * Get all descendants of a token
  */
 public ArrayList<Integer> getDescendants(int tokenId, GenealogyAnalysis genealogy) {
     ArrayList<Integer> descendants = new ArrayList<>();
     Set<Integer> visited = new HashSet<>();
     
     collectAllDescendants(tokenId, genealogy.tokenNodes, visited, descendants);
     
     return descendants;
 }

 private void collectAllDescendants(int tokenId, Map<Integer, TokenNode> nodes,
                                    Set<Integer> visited, ArrayList<Integer> descendants) {
     TokenNode node = nodes.get(tokenId);
     if (node == null || visited.contains(tokenId)) {
         return;
     }
     
     visited.add(tokenId);
     
     for (int childId : node.children) {
         descendants.add(childId);
         collectAllDescendants(childId, nodes, visited, descendants);
     }
 }

 /**
  * Print genealogy report
  */
 public void printGenealogyReport(int workflowBase) {
     GenealogyAnalysis genealogy = analyzeGenealogy(workflowBase);
     
     System.out.println("\n=== TOKEN GENEALOGY REPORT ===");
     System.out.println("Workflow Base: " + workflowBase);
     System.out.println("Total Tokens: " + genealogy.totalTokens);
     System.out.println("Root Tokens: " + genealogy.rootTokens.size());
     System.out.println("Forked Tokens: " + genealogy.forkedTokens.size());
     System.out.println("Max Generation Depth: " + genealogy.maxGeneration);
     System.out.println("Total Families: " + genealogy.families.size());
     
     // Print generation distribution
     System.out.println("\n--- Generation Distribution ---");
     for (int gen = 0; gen <= genealogy.maxGeneration; gen++) {
         ArrayList<Integer> tokens = genealogy.tokensByGeneration.get(gen);
         if (tokens != null) {
             System.out.println("Generation " + gen + ": " + tokens.size() + " tokens");
         }
     }
     
     // Print family trees
     System.out.println("\n--- Family Trees ---");
     for (TokenFamily family : genealogy.families) {
         System.out.println("\nFamily rooted at " + family.rootTokenId + ":");
         System.out.println("  Total members: " + family.totalMembers);
         System.out.println("  Direct descendants: " + family.descendants.size());
         
         // Print lineages for this family
         for (int memberId : family.allMembers) {
             ArrayList<Integer> lineage = genealogy.lineages.get(memberId);
             if (lineage.size() > 1) {  // Skip root (no lineage)
                 System.out.print("  Lineage: ");
                 for (int i = 0; i < lineage.size(); i++) {
                     System.out.print(lineage.get(i));
                     if (i < lineage.size() - 1) {
                         System.out.print(" -> ");
                     }
                 }
                 
                 TokenNode node = genealogy.tokenNodes.get(memberId);
                 if (node != null && node.generation > 0) {
                     System.out.print(" [Gen " + node.generation + 
                                    ", Fork " + node.joinCount + 
                                    ", Branch " + node.branchNumber + "]");
                 }
                 System.out.println();
             }
         }
     }
 }

 // =============================================================================
 // DATA CLASSES FOR GENEALOGY
 // =============================================================================

 /**
  * Complete genealogy analysis results
  */
 public static class GenealogyAnalysis {
     public int totalTokens;
     public int maxGeneration;
     public Set<Integer> rootTokens = new HashSet<>();
     public Set<Integer> forkedTokens = new HashSet<>();
     public Map<Integer, ArrayList<Integer>> tokensByGeneration = new HashMap<>();
     public Map<Integer, ArrayList<Integer>> lineages = new HashMap<>();
     public ArrayList<TokenFamily> families = new ArrayList<>();
     public Map<Integer, TokenNode> tokenNodes = new HashMap<>();
     
     @Override
     public String toString() {
         return "GenealogyAnalysis[tokens=" + totalTokens + 
                ", roots=" + rootTokens.size() + 
                ", forked=" + forkedTokens.size() + 
                ", maxGen=" + maxGeneration + 
                ", families=" + families.size() + "]";
     }
 }

 /**
  * A token in the genealogy tree
  */
 public static class TokenNode {
     public int tokenId;
     public int parentTokenId = -1;
     public int generation = 0;
     public int joinCount = 0;
     public int branchNumber = 0;
     public ArrayList<Integer> children = new ArrayList<>();
     
     @Override
     public String toString() {
         return "TokenNode[id=" + tokenId + 
                ", parent=" + (parentTokenId != -1 ? parentTokenId : "root") + 
                ", gen=" + generation + 
                ", children=" + children.size() + "]";
     }
 }

 /**
  * A complete family tree (root + all descendants)
  */
 public static class TokenFamily {
     public int rootTokenId;
     public int totalMembers;
     public ArrayList<Integer> allMembers = new ArrayList<>();
     public ArrayList<Integer> descendants = new ArrayList<>();
     
     @Override
     public String toString() {
         return "TokenFamily[root=" + rootTokenId + 
                ", members=" + totalMembers + 
                ", descendants=" + descendants.size() + "]";
     }
 }
    
    /**
     * Print workflow report to console
     */
    public void printWorkflowReport(int workflowBase) {
        String report = generateWorkflowReport(workflowBase);
        System.out.println(report);
        logger.info("Generated workflow report for workflowBase=" + workflowBase);
    }
    
    // =============================================================================
    // HELPER METHODS
    // =============================================================================
    
    public ArrayList<String> getAllPlaces(int workflowBase) {
        ArrayList<String> places = new ArrayList<>();
        
        String sql = 
            "SELECT DISTINCT toPlace " +
            "FROM CONSOLIDATED_TRANSITION_FIRINGS " +
            "WHERE workflowBase = ? " +
            "  AND toPlace IS NOT NULL AND toPlace != '' " +
            "  AND eventType IN ('ENTER', 'BUFFERED') " +
            "ORDER BY toPlace";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            
            while (rs.next()) {
                places.add(rs.getString("toPlace"));
            }
            
        } catch (SQLException e) {
            logger.error("Error getting places", e);
        }
        
        return places;
    }
    
    private Connection getConnection() throws SQLException {
        return DriverManager.getConnection(DB_URL);
    }
    
    // =============================================================================
    // DATA CLASSES
    // =============================================================================
    
    public static class CanonicalWorkflowAnalysis {
        public int workflowBase;
        public int generatedWorkflows;
        public int completedWorkflows;
        public int incompleteWorkflows;
        public int monitorHandoffs;
        public int monitorAcknowledgements;
        public int businessTerminations;
        public int forkFamilies;
        public int forkChildren;
        public int successfulJoins;
        public int orphanForkChildren;
        public int unassignedPlaceVisits;
        public int joinFamilyViolations;
        public Map<String, Integer> placeExecutions = new TreeMap<>();
        public Map<Integer, WorkflowInstanceSummary> instances = new TreeMap<>();
        public Set<Integer> generatedRoots = new HashSet<>();
        public Set<Integer> monitorHandoffRoots = new HashSet<>();
        public Set<Integer> monitorAcknowledgedRoots = new HashSet<>();
        public Set<Integer> businessTerminatedRoots = new HashSet<>();
        public Set<Integer> completedRoots = new HashSet<>();
        public Set<Integer> incompleteRoots = new HashSet<>();
        /** Roots whose token stopped at a place (FAILED): service call failed, or no arc for its routing value. */
        public Set<Integer> failedRoots = new HashSet<>();
        public int failedWorkflows;
        /** place -> reason -> tokens that failed there for that reason */
        public Map<String, Map<String, Integer>> failures = new TreeMap<>();
        /** place -> reason -> the workflows those tokens belong to, to look each one up by its number */
        public Map<String, Map<String, Set<Integer>>> failureRoots = new TreeMap<>();
        public Map<String, Integer> infrastructureEvents = new TreeMap<>();
        /** Duplicate numbers renamed at a place ("02 -> 04 at P3_Place"), and repeat deliveries discarded. */
        public List<String> renamedTokens = new ArrayList<>();
        public List<String> repeatDeliveries = new ArrayList<>();
        /** Open roots (a subset of incompleteRoots) with a send that the receiving place never recorded arriving. */
        public Set<Integer> lostRoots = new java.util.TreeSet<>();
        /** Each generated root counted once, in report order (labels are the OUTCOME_* constants). */
        public Map<String, Integer> outcomes = new java.util.LinkedHashMap<>();
        /** place -> what its T_in admitted, refused and passed on. */
        public Map<String, PlaceAdmission> admission = new TreeMap<>();
        /** A refusal, a reroute or a lost send was recorded: the admission section is reported. */
        public boolean admissionActivity;
    }

    public static final String OUTCOME_COMPLETED = "Completed without being rerouted";
    public static final String OUTCOME_COMPLETED_REROUTED = "Completed after being rerouted";
    public static final String OUTCOME_NO_ROUTE = "Dropped: refused, and the model has no BUFFER_FULL route";
    public static final String OUTCOME_EXHAUSTED = "Dropped: refused at every place the model routes it to";
    public static final String OUTCOME_ROUTE_UNUSABLE = "Dropped: refused, and its BUFFER_FULL route could not be used";
    public static final String OUTCOME_EXPIRED = "Dropped: lifetime expired";
    public static final String OUTCOME_OTHER_FAILURE = "Failed for another reason (see Failed workflows above)";
    public static final String OUTCOME_LOST = "Lost in transit (sent, never recorded arriving)";
    public static final String OUTCOME_OPEN = "Still open at capture";

    /** What one place's T_in did with the tokens sent to it. Counts are recorded events, not inferences. */
    public static class PlaceAdmission {
        public int firstArrivals;          // the first place the token reached (GENERATED there)
        public int reroutedIn;             // arrived after a refusal elsewhere rerouted it here
        public int fromEarlierPlace;       // arrived from an earlier place's ordinary T_out
        public int neverArrived;           // sent here (EXIT or REROUTED) with no arrival record here
        public int refused;                // BUFFER_FULL: queue full on arrival
        public int reroutedOut;            // REROUTED from here after a refusal
        public int dropped;                // tokens that FAILED here
        public int entered;                // ENTER: the place took the token
        public int peakQueue = -1;         // largest queue observed; -1 when no arrival recorded a queue length
        public int capacity = -1;          // largest capacity recorded with a refusal; -1 when it never refused
    }

    private static final java.util.regex.Pattern RECORDED_CAPACITY = java.util.regex.Pattern.compile("\\(capacity (\\d+)\\)");

    /** The outcome a failure reason records: the host writes the refusal and how its routing ended. */
    static String failureOutcome(String reason) {
        if (reason == null) return OUTCOME_OTHER_FAILURE;
        if (reason.startsWith("expired") || reason.endsWith("; EXPIRED")) return OUTCOME_EXPIRED;
        if (!reason.contains("queue was full")) return OUTCOME_OTHER_FAILURE;
        if (reason.endsWith("; EXHAUSTED")) return OUTCOME_EXHAUSTED;
        if (reason.endsWith(")") || reason.endsWith("; NO_EXPLICIT_GUARD")) return OUTCOME_NO_ROUTE;
        return OUTCOME_ROUTE_UNUSABLE;
    }

    /**
     * Admission, refusal and rerouting per place, and one outcome per generated root. Reads only recorded events.
     * A token is recorded arriving at a place when the place takes it from its queue (BUFFERED, stamped with the time
     * it was queued) or refuses it (BUFFER_FULL). A send with no such record was lost on the way, or the token was
     * still queued when the records were collected; either way it is reported, and the structural result is CHECK.
     */
    private void classifyAdmission(CanonicalWorkflowAnalysis analysis, int workflowBase, Map<Integer, Integer> parentByChild) {
        // root -> place -> {arrivals, generatedThere, reroutedHere, exitedHere}
        Map<Integer, Map<String, int[]>> traffic = new HashMap<>();
        Map<Integer, String> lastFailure = new HashMap<>();
        Set<Integer> reroutedRoots = new HashSet<>();
        Set<String> knownPlaces = new HashSet<>();
        Map<String, Set<Integer>> droppedTokens = new HashMap<>();
        List<String[]> exits = new ArrayList<>();
        boolean arrivalsRecorded = false;
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(
                 "SELECT DISTINCT tokenId, timestamp, eventType, fromPlace, toPlace, placeName, bufferSize, detail "
                 + "FROM CONSOLIDATED_TRANSITION_FIRINGS WHERE workflowBase = ? AND eventType IN "
                 + "('GENERATED', 'BUFFERED', 'BUFFER_FULL', 'REROUTED', 'EXIT', 'ENTER', 'FAILED') ORDER BY timestamp")) {
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            while (rs.next()) {
                int token = rs.getInt("tokenId");
                int root = resolveRootToken(token, parentByChild);
                String type = rs.getString("eventType");
                String place = rs.getString("placeName");
                String to = rs.getString("toPlace");
                switch (type) {
                    case "GENERATED":
                        if (to == null) break;
                        knownPlaces.add(to);
                        int[] first = traffic.computeIfAbsent(root, k -> new HashMap<>()).computeIfAbsent(to, k -> new int[4]);
                        if (first[1] == 0) { first[1] = 1; place(analysis, to).firstArrivals++; }
                        break;
                    case "BUFFERED":
                    case "BUFFER_FULL":
                        if (place == null) break;
                        arrivalsRecorded = true;
                        knownPlaces.add(place);
                        traffic.computeIfAbsent(root, k -> new HashMap<>()).computeIfAbsent(place, k -> new int[4])[0]++;
                        PlaceAdmission at = place(analysis, place);
                        int waiting = rs.getInt("bufferSize");
                        if ("BUFFERED".equals(type)) {
                            // Recorded as the place takes it: bufferSize is what still waits behind it.
                            if (waiting >= 0) at.peakQueue = Math.max(at.peakQueue, waiting + 1);
                        } else {
                            at.refused++;
                            if (waiting >= 0) at.peakQueue = Math.max(at.peakQueue, waiting);
                            java.util.regex.Matcher m = RECORDED_CAPACITY.matcher(String.valueOf(rs.getString("detail")));
                            if (m.find()) at.capacity = Math.max(at.capacity, Integer.parseInt(m.group(1)));
                        }
                        break;
                    case "REROUTED":
                        String from = place != null ? place : rs.getString("fromPlace");
                        if (from != null) place(analysis, from).reroutedOut++;
                        if (to != null) traffic.computeIfAbsent(root, k -> new HashMap<>()).computeIfAbsent(to, k -> new int[4])[2]++;
                        reroutedRoots.add(root);
                        break;
                    case "EXIT":
                        if (to != null) exits.add(new String[] {Integer.toString(root), to});
                        break;
                    case "ENTER":
                        if (place != null) { knownPlaces.add(place); place(analysis, place).entered++; }
                        break;
                    case "FAILED":
                        String failedAt = rs.getString("fromPlace");
                        if (failedAt != null) droppedTokens.computeIfAbsent(failedAt, k -> new HashSet<>()).add(token);
                        String detail = rs.getString("detail");
                        if (detail != null && !detail.isEmpty()) lastFailure.put(root, detail);
                        break;
                    default:
                }
            }
        } catch (SQLException e) {
            logger.warn("Admission analysis unavailable: " + e.getMessage());
            return;
        }
        // An ordinary T_out send counts only when it names a place that recorded something in this run.
        for (String[] exit : exits)
            if (knownPlaces.contains(exit[1]))
                traffic.computeIfAbsent(Integer.parseInt(exit[0]), k -> new HashMap<>()).computeIfAbsent(exit[1], k -> new int[4])[3]++;
        for (Map.Entry<String, Set<Integer>> drop : droppedTokens.entrySet()) place(analysis, drop.getKey()).dropped = drop.getValue().size();

        for (Map.Entry<Integer, Map<String, int[]>> family : traffic.entrySet()) {
            int root = family.getKey();
            for (Map.Entry<String, int[]> visit : family.getValue().entrySet()) {
                int[] t = visit.getValue();
                int laterArrivals = Math.max(0, t[0] - t[1]);
                int rerouted = Math.min(t[2], laterArrivals);
                PlaceAdmission at = place(analysis, visit.getKey());
                at.reroutedIn += rerouted;
                at.fromEarlierPlace += laterArrivals - rerouted;
                // Without arrival records (older captures) a missing arrival proves nothing.
                int missing = arrivalsRecorded ? Math.max(0, t[2] + t[3] - laterArrivals) : 0;
                at.neverArrived += missing;
                if (missing > 0 && analysis.incompleteRoots.contains(root)) analysis.lostRoots.add(root);
            }
        }

        for (String label : new String[] {OUTCOME_COMPLETED, OUTCOME_COMPLETED_REROUTED, OUTCOME_NO_ROUTE, OUTCOME_EXHAUSTED,
                OUTCOME_ROUTE_UNUSABLE, OUTCOME_EXPIRED, OUTCOME_OTHER_FAILURE, OUTCOME_LOST, OUTCOME_OPEN})
            analysis.outcomes.put(label, 0);
        for (int root : analysis.generatedRoots) {
            String outcome;
            if (analysis.completedRoots.contains(root))
                outcome = reroutedRoots.contains(root) ? OUTCOME_COMPLETED_REROUTED : OUTCOME_COMPLETED;
            else if (analysis.failedRoots.contains(root)) outcome = failureOutcome(lastFailure.get(root));
            else if (analysis.lostRoots.contains(root)) outcome = OUTCOME_LOST;
            else outcome = OUTCOME_OPEN;
            analysis.outcomes.merge(outcome, 1, Integer::sum);
        }
        boolean refusals = analysis.admission.values().stream().anyMatch(p -> p.refused > 0 || p.reroutedOut > 0);
        analysis.admissionActivity = refusals || !analysis.lostRoots.isEmpty();
    }

    private static PlaceAdmission place(CanonicalWorkflowAnalysis analysis, String place) {
        return analysis.admission.computeIfAbsent(place, k -> new PlaceAdmission());
    }
    
    public static class WorkflowInstanceSummary {
        public int rootTokenId;
        public long generatedAt;
        public long completedAt;
        public boolean monitorHandoff;
        public boolean monitorAcknowledged;
        public boolean businessTerminated;
        public Set<Integer> members = new HashSet<>();
        public Map<String, Integer> placeExecutions = new TreeMap<>();
    }
    
    public static class TimingDistribution {
        public int samples;
        public int invalidSamples;
        public double avgMs;
        public long p50Ms;
        public long p95Ms;
        public long minMs;
        public long maxMs;
    }

    public static class ServiceTimingSummary {
        public String placeName;
        public TimingDistribution queueTime = new TimingDistribution();
        public TimingDistribution serviceTime = new TimingDistribution();
        public TimingDistribution totalTime = new TimingDistribution();
    }

    public static class JoinTimingSummary {
        public String transitionId;
        public String placeName;
        public TimingDistribution synchronizationWait = new TimingDistribution();
        public TimingDistribution arrivalSkew = new TimingDistribution();
    }

    public static class TemporalAnalysis {
        public int workflowBase;
        public int expectedCompletedWorkflows;
        public long observationWindowMs;
        public double completionThroughputPerSecond;
        public int unmatchedServiceTimingSamples;
        public int serviceTimingCountMismatches;
        public TimingDistribution workflowLatency = new TimingDistribution();
        public TimingDistribution generationInterArrival = new TimingDistribution();
        public Map<String, Integer> expectedPlaceExecutions = new TreeMap<>();
        /** Calls that failed at each place: entered, but with no result to time. */
        public Map<String, Integer> failedPlaceExecutions = new TreeMap<>();
        public Map<String, TimingDistribution> placeResidence = new TreeMap<>();
        public Map<String, ServiceTimingSummary> serviceTiming = new TreeMap<>();
        public Map<String, JoinTimingSummary> joinTiming = new TreeMap<>();
        /** Bounds on the offset between the clocks of two places' hosts, from tokens sent between them. */
        public Map<String, ClockOffsetBound> clockOffsets = new TreeMap<>();
        /** Each other host's clock relative to ip0, estimated from clockOffsets; used to align replays. */
        public ClockAlignment clockAlignment = ClockAlignment.none();
    }

    private final Map<Integer, ClockAlignment> clockAlignments = new HashMap<>();

    /** The alignment the temporal analysis found for this workflow base (computing it if not yet analysed). */
    public ClockAlignment clockAlignment(int workflowBase) {
        ClockAlignment alignment = clockAlignments.get(workflowBase);
        return alignment != null ? alignment : analyzeTemporal(workflowBase).clockAlignment;
    }

    /**
     * clock(placeB) - clock(placeA) lies between lower and upper (either may be open). Every timestamp is taken by the
     * host that records it, so a hop A -> B whose arrival is stamped d ms after its send says the offset is at most d,
     * and a hop B -> A says it is at least -d: a token cannot arrive before it was sent.
     */
    public static class ClockOffsetBound {
        public String placeA, placeB;
        public Long lower, upper;
        public int hopsAtoB, hopsBtoA;
        public boolean contradictory() { return lower != null && upper != null && lower > upper; }
        public String describe() {
            String range = lower != null && upper != null ? "between " + lower + " and " + upper + " ms"
                : upper != null ? "at most " + upper + " ms" : "at least " + lower + " ms";
            return "clock(" + placeB + ") - clock(" + placeA + ") " + range + " (" + hopsAtoB + " hops " + placeA + "->" + placeB
                + ", " + hopsBtoA + " back)" + (contradictory() ? " [CHECK] no single offset fits these timestamps" : "");
        }
    }

    /** A token leaving one place for another (sendAt by the sender's clock) or arriving at a place (by the receiver's clock). */
    public static final class Hop {
        public final int token; public final String from, to; public final long at;
        public Hop(int token, String from, String to, long at) { this.token = token; this.from = from; this.to = to; this.at = at; }
    }

    /**
     * Offset bounds between the hosts of each pair of places a token travelled between. Each send is paired with the
     * same token's arrival at the destination nearest to it in time (the visit it started); arrivals carry from = null.
     */
    public static Map<String, ClockOffsetBound> clockOffsetBounds(List<Hop> sends, List<Hop> arrivals) {
        Map<String, List<Long>> arrivalsAt = new HashMap<>();
        for (Hop a : arrivals) arrivalsAt.computeIfAbsent(a.token + "|" + a.to, k -> new ArrayList<>()).add(a.at);
        Map<String, ClockOffsetBound> bounds = new TreeMap<>();
        // A token reaches a place once per send there: when it is sent to the same place again (a closed net's tokens
        // circulate), only arrivals between its previous send and its next one can be this visit.
        Map<String, List<Long>> sendsTo = new HashMap<>();
        for (Hop s : sends) if (s.to != null) sendsTo.computeIfAbsent(s.token + "|" + s.to, k -> new ArrayList<>()).add(s.at);
        for (List<Long> times : sendsTo.values()) Collections.sort(times);
        for (Hop s : sends) {
            if (s.from == null || s.to == null || s.from.equals(s.to)) continue;
            List<Long> candidates = arrivalsAt.get(s.token + "|" + s.to);
            if (candidates == null || candidates.isEmpty()) continue;
            List<Long> times = sendsTo.get(s.token + "|" + s.to);
            int at = times.indexOf(s.at);
            long after = at > 0 ? times.get(at - 1) + (s.at - times.get(at - 1)) / 2 : Long.MIN_VALUE;
            long before = at >= 0 && at + 1 < times.size() ? s.at + (times.get(at + 1) - s.at) / 2 : Long.MAX_VALUE;
            Long nearest = null;
            for (long candidate : candidates)
                if (candidate > after && candidate < before && (nearest == null || Math.abs(candidate - s.at) < Math.abs(nearest - s.at))) nearest = candidate;
            if (nearest == null) continue;
            long delta = nearest - s.at;
            boolean forward = s.from.compareTo(s.to) < 0;
            String a = forward ? s.from : s.to, b = forward ? s.to : s.from;
            ClockOffsetBound bound = bounds.computeIfAbsent(a + " / " + b, k -> new ClockOffsetBound());
            bound.placeA = a; bound.placeB = b;
            if (forward) { bound.upper = bound.upper == null ? delta : Math.min(bound.upper, delta); bound.hopsAtoB++; }
            else { bound.lower = bound.lower == null ? -delta : Math.max(bound.lower, -delta); bound.hopsBtoA++; }
        }
        return bounds;
    }

    /**
     * Prefer the individual token's BUFFERED record. A service timing row at a join
     * names the surviving token, but its arrival time can belong to the last input,
     * not that survivor. Mixing both sources can match a send to the wrong visit.
     * Retain service timing only as a legacy fallback for identities without BUFFERED records.
     */
    public static List<Hop> hopArrivals(List<Hop> buffered, List<Hop> serviceArrivals) {
        Set<String> recorded = new HashSet<>();
        List<Hop> result = new ArrayList<>(buffered);
        for (Hop hop : buffered) recorded.add(hop.token + "|" + hop.to);
        for (Hop hop : serviceArrivals)
            if (!recorded.contains(hop.token + "|" + hop.to)) result.add(hop);
        return result;
    }

    /** Sends are EXIT records toward another place; arrivals prefer individual BUFFERED records. */
    private Map<String, ClockOffsetBound> clockOffsetBounds(Connection conn, int workflowBase,
                                                          List<ServiceContribution> contributions) throws SQLException {
        List<Hop> sends = new ArrayList<>(), arrivals = new ArrayList<>();
        String sql = "SELECT tokenId, timestamp, placeName, toPlace, eventType FROM CONSOLIDATED_TRANSITION_FIRINGS " +
                     "WHERE workflowBase = ? AND eventType IN ('EXIT', 'BUFFERED', 'BUFFER_FULL', 'REROUTED')";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, workflowBase);
            ResultSet rs = pstmt.executeQuery();
            while (rs.next()) {
                String to = rs.getString("toPlace");
                if (to == null || !to.endsWith("_Place")) continue;
                int token = rs.getInt("tokenId");
                long at = rs.getLong("timestamp");
                if ("EXIT".equals(rs.getString("eventType")) || "REROUTED".equals(rs.getString("eventType")))
                    sends.add(new Hop(token, rs.getString("placeName"), to, at));
                else arrivals.add(new Hop(token, null, to, at));
            }
        }
        List<Hop> serviceArrivals = new ArrayList<>();
        for (ServiceContribution sc : contributions)
            if (sc.placeName != null && sc.arrivalTime > 0) serviceArrivals.add(new Hop(sc.sequenceId, null, sc.placeName, sc.arrivalTime));
        return clockOffsetBounds(sends, hopArrivals(arrivals, serviceArrivals));
    }

    private static class JoinTemporalAccumulator {
        public String transitionId;
        public String placeName;
        public long firstBuffered = Long.MAX_VALUE;
        public long lastBuffered = Long.MIN_VALUE;
        public long enterAt;
        public int consumedCount;
        public Set<Integer> bufferedTokens = new HashSet<>();
    }

    public static class TokenPath {
        public int tokenId;
        public String placeName;
        public long entryTime;
        public long exitTime;
        public long residenceTime;
        
        @Override
        public String toString() {
            return "Token " + tokenId + " at " + placeName + 
                   ": entry=" + entryTime + ", exit=" + exitTime + 
                   ", residence=" + residenceTime + "ms";
        }
    }
    
    public static class PlaceStatistics {
        public String placeName;
        public int tokenCount;
        public double avgResidenceTime;
        public long minResidenceTime;
        public long maxResidenceTime;
        
        @Override
        public String toString() {
            return placeName + ": " + tokenCount + " tokens, " +
                   "avg=" + String.format("%.1f", avgResidenceTime) + "ms, " +
                   "min=" + minResidenceTime + "ms, max=" + maxResidenceTime + "ms";
        }
    }
    
    public static class MarkingSnapshot {
        public int tokenId;
        public long timestamp;
        public int marking;
        public int bufferSize;
        public String toPlace;       // Destination place (for exits)
        public String transitionId;  // T_in_X or T_out_X
        public String eventType;     // ENTER, EXIT, FORK_CONSUMED, TERMINATE
        public String arcValue;      // guard value taken (tells which terminate node a token reached)
    }
    
    public static class InterArrival {
        public int tokenId;
        public long timestamp;
        public long interArrivalTime;
    }
    
    /**
     * Fork/Join analysis results
     */
    public static class ForkJoinAnalysis {
        public int totalForks = 0;
        public int successfulJoins = 0;
        public Set<Integer> baseTokens = new HashSet<>();
        public Set<Integer> forkedTokens = new HashSet<>();
        public ArrayList<ForkGroup> forkGroups = new ArrayList<>();
        
        @Override
        public String toString() {
            return "ForkJoinAnalysis[forks=" + totalForks + ", joins=" + successfulJoins + 
                   ", forkedTokens=" + forkedTokens.size() + "]";
        }
    }
    
    /**
     * A group of sibling tokens from a single fork
     */
    public static class ForkGroup {
        public int parentTokenId;
        public ArrayList<Integer> childTokenIds = new ArrayList<>();
        public int expectedCount;
        public ArrayList<Integer> completedChildren = new ArrayList<>();  // Exited workflow
        public ArrayList<Integer> joinedChildren = new ArrayList<>();      // Consumed by join
        public boolean joinSuccessful = false;
        
        @Override
        public String toString() {
            return "ForkGroup[parent=" + parentTokenId + ", children=" + childTokenIds + 
                   ", joined=" + joinSuccessful + "]";
        }
    }
    
    
    // =============================================================================
    // MAIN - FOR TESTING
    // =============================================================================
    
    /**
     * Get all distinct workflowBase values from the database
     */
    public ArrayList<Integer> getAllWorkflowBases() {
        ArrayList<Integer> workflowBases = new ArrayList<>();
        
        String sql = "SELECT DISTINCT workflowBase FROM CONSOLIDATED_TRANSITION_FIRINGS ORDER BY workflowBase";
        
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            
            while (rs.next()) {
                workflowBases.add(rs.getInt("workflowBase"));
            }
            
            logger.info("Found " + workflowBases.size() + " distinct workflowBases: " + workflowBases);
            
        } catch (SQLException e) {
            logger.error("Error getting workflow bases", e);
        }
        
        return workflowBases;
    }
    
    public static void main(String[] args) {
        PetriNetAnalyzer analyzer = new PetriNetAnalyzer();
        
        // Check for --all flag to analyze all workflow bases
        boolean analyzeAll = false;
        int specificWorkflowBase = -1;
        
        for (String arg : args) {
            if ("--all".equals(arg) || "-a".equals(arg)) {
                analyzeAll = true;
            } else {
                try {
                    specificWorkflowBase = Integer.parseInt(arg);
                } catch (NumberFormatException e) {
                    // Ignore invalid numbers
                }
            }
        }
        
        ArrayList<Integer> workflowBases;
        
        if (analyzeAll) {
            // Analyze all workflow bases found in database
            workflowBases = analyzer.getAllWorkflowBases();
            if (workflowBases.isEmpty()) {
                System.err.println("No workflow bases found in database");
                return;
            }
            System.out.println("Analyzing ALL " + workflowBases.size() + " workflow bases: " + workflowBases);
        } else if (specificWorkflowBase > 0) {
            // Use specified workflow base
            workflowBases = new ArrayList<>();
            workflowBases.add(specificWorkflowBase);
        } else {
            // Default: analyze all workflow bases
            workflowBases = analyzer.getAllWorkflowBases();
            if (workflowBases.isEmpty()) {
                // Fallback to legacy default using VersionConstants
                workflowBases = new ArrayList<>();
                workflowBases.add(VersionConstants.V001_BASE);
                System.out.println("No workflow bases found, using default: " + VersionConstants.V001_BASE);
            } else {
                System.out.println("Auto-detected " + workflowBases.size() + " workflow bases: " + workflowBases);
            }
        }
        
        // Print report for each workflow base
        for (int workflowBase : workflowBases) {
            String versionStr = VersionConstants.getVersionString(workflowBase);
            System.out.println("\n" + "=".repeat(80));
            System.out.println("WORKFLOW BASE: " + workflowBase + " (" + versionStr + ")");
            System.out.println("=".repeat(80));
            
            // Print full report (now includes fork/join analysis)
            analyzer.printWorkflowReport(workflowBase);
            analyzer.printGenealogyReport(workflowBase);
            System.out.println("\n" + analyzer.generateTemporalReport(workflowBase));
            
            // Get detailed token paths
            System.out.println("\n=== TOKEN PATHS ===");
            ServiceDisplayNames names = analyzer.getServiceDisplayNames();
            ArrayList<TokenPath> paths = analyzer.getTokenPaths(workflowBase);
            for (TokenPath path : paths) {
                System.out.println("Token " + path.tokenId + " at " + names.describe(workflowBase, path.placeName) +
                                 ": residence=" + path.residenceTime + "ms");
            }
            
            // Get marking evolution for ALL places (legacy format)
            System.out.println("\n=== MARKING EVOLUTION ===");
            ClockAlignment alignment = analyzer.clockAlignment(workflowBase);
            if (alignment.shiftsAnything()) {
                System.out.println("Times are on the ip0 clock; each other host's own timestamps are shifted by its estimated offset:");
                for (ClockAlignment.Channel c : alignment.channels()) System.out.println("  " + c.describe());
            }
            
            // First, output GENERATED events from Event Generator
            // These are needed by TokenAnimator to know when child tokens were created
            ArrayList<MarkingSnapshot> generatedEvents = analyzer.getGeneratedEvents(workflowBase);
            for (MarkingSnapshot snap : generatedEvents) {
                // Output in same format as other marking events, with Place= showing destination
                System.out.println("Time=" + snap.timestamp + 
                                 " Token=" + snap.tokenId + 
                                 " Place=" + snap.toPlace +  // Destination place
                                 " Marking=" + snap.marking + 
                                 " Buffer=" + snap.bufferSize +
                                 " ToPlace=" + (snap.toPlace != null ? snap.toPlace : "") +
                                 " TransitionId=" + (snap.transitionId != null ? snap.transitionId : "") +
                                 " EventType=" + (snap.eventType != null ? snap.eventType : ""));
            }
            
            // Then output marking evolution for each place
            ArrayList<String> allPlaces = analyzer.getAllPlaces(workflowBase);
            for (String placeName : allPlaces) {
                ArrayList<MarkingSnapshot> markings = analyzer.getMarkingEvolution(placeName, workflowBase);
                for (MarkingSnapshot snap : markings) {
                    System.out.println("Time=" + alignment.toReference(placeName, snap.timestamp) + 
                                     " Token=" + snap.tokenId + 
                                     " Place=" + placeName +
                                     " Marking=" + snap.marking + 
                                     " Buffer=" + snap.bufferSize +
                                     " ToPlace=" + (snap.toPlace != null ? snap.toPlace : "") +
                                     " TransitionId=" + (snap.transitionId != null ? snap.transitionId : "") +
                                     " EventType=" + (snap.eventType != null ? snap.eventType : "") +
                                     (snap.arcValue != null && !snap.arcValue.isEmpty()
                                         ? " Arc=" + snap.arcValue : ""));
                }
            }
        }
        
        // Print priority analysis (cross-version comparison) - only once at end
        System.out.println("\n" + "=".repeat(80));
        System.out.println("CROSS-VERSION PRIORITY ANALYSIS");
        System.out.println("=".repeat(80));
        analyzer.printPriorityReport();
    }
}