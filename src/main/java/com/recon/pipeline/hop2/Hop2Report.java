package com.recon.pipeline.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.hop2.CombinedResult;
import com.recon.model.hop2.Hop2OrphanResult;
import com.recon.model.hop2.Hop2Result;
import com.recon.model.hop2.UnbatchedRecordResult;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Status;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The aggregate output of a Hop 2 run: one {@link Hop2Result} per settlement group
 * (Steps 2.5 – 2.8), the captures awaiting a payout batch, the gateway records that
 * could not be grouped at all, the unmatched bank credits (Step 2.9), and the
 * per-record Step 2.10 {@link CombinedResult}s. Mirrors
 * {@link com.recon.pipeline.hop1.Hop1Report Hop1Report}.
 *
 * <p><b>Match rate is per group, not per record.</b> A group is the unit Hop 2
 * verifies, so the rate answers "what fraction of payouts were confirmed?" Only
 * CLEAN_VERIFIED and CLEAN_UNVERIFIED count as matched: a payout that is still
 * PENDING has not been confirmed yet, and one that is OVERDUE or an EXCEPTION has
 * not been confirmed at all. Counting pending batches as successes would make the
 * rate rise simply by running the report earlier in the day.
 *
 * <p>For the same reason the unbatched captures are counted <b>separately</b> and are
 * absent from {@link #getStatusCounts()}, {@link #getTotalGroups()} and
 * {@link #getMatchRate()}: they are records, not groups, and folding a per-record
 * count into a per-group denominator would produce a rate that means neither thing.
 */
public class Hop2Report {

    private final List<Hop2Result> results;
    private final List<UnbatchedRecordResult> unbatchedResults;
    private final List<CanonicalRecord> ungroupableRecords;
    private final List<Hop2OrphanResult> orphans;
    private final List<CombinedResult> combinedResults;
    private final Map<Hop2Status, Integer> statusCounts;
    private final Map<Hop2Status, Integer> unbatchedStatusCounts;
    private final Map<CombinedStatus, Integer> combinedStatusCounts;

    public Hop2Report(List<Hop2Result> results,
                      List<UnbatchedRecordResult> unbatchedResults,
                      List<CanonicalRecord> ungroupableRecords,
                      List<Hop2OrphanResult> orphans,
                      List<CombinedResult> combinedResults) {
        this.results = List.copyOf(results);
        this.unbatchedResults = List.copyOf(unbatchedResults);
        this.ungroupableRecords = List.copyOf(ungroupableRecords);
        this.orphans = List.copyOf(orphans);
        this.combinedResults = List.copyOf(combinedResults);
        this.statusCounts = computeStatusCounts(this.results);
        this.unbatchedStatusCounts = computeUnbatchedStatusCounts(this.unbatchedResults);
        this.combinedStatusCounts = computeCombinedStatusCounts(this.combinedResults);
    }

    /**
     * Pre-seeded with every enum value at 0 so the report prints a complete,
     * fixed-order breakdown even when a status never occurred — a missing line would
     * be indistinguishable from a forgotten one.
     */
    private static Map<Hop2Status, Integer> computeStatusCounts(List<Hop2Result> results) {
        Map<Hop2Status, Integer> counts = new EnumMap<>(Hop2Status.class);
        for (Hop2Status status : Hop2Status.values()) {
            counts.put(status, 0);
        }
        for (Hop2Result r : results) {
            counts.merge(r.getStatus(), 1, Integer::sum);
        }
        return counts;
    }

    /** Same pre-seeding rule, kept in its own map — see the class note on why. */
    private static Map<Hop2Status, Integer> computeUnbatchedStatusCounts(List<UnbatchedRecordResult> unbatched) {
        Map<Hop2Status, Integer> counts = new EnumMap<>(Hop2Status.class);
        for (Hop2Status status : Hop2Status.values()) {
            counts.put(status, 0);
        }
        for (UnbatchedRecordResult r : unbatched) {
            counts.merge(r.getStatus(), 1, Integer::sum);
        }
        return counts;
    }

    private static Map<CombinedStatus, Integer> computeCombinedStatusCounts(List<CombinedResult> combined) {
        Map<CombinedStatus, Integer> counts = new EnumMap<>(CombinedStatus.class);
        for (CombinedStatus status : CombinedStatus.values()) {
            counts.put(status, 0);
        }
        for (CombinedResult r : combined) {
            counts.merge(r.getCombinedStatus(), 1, Integer::sum);
        }
        return counts;
    }

    /**
     * One result per settlement group, in the grouping's first-appearance order.
     */
    public List<Hop2Result> getResults() {
        return results;
    }

    /**
     * The per-record Step 2.8 verdicts for captures whose {@code settlement_id} is a
     * placeholder such as {@code PENDING_SETTLEMENT} — the gateway says no payout batch
     * has been assigned yet. Judged individually by age, so unlike
     * {@link #getUngroupableRecords()} each carries its own status.
     */
    public List<UnbatchedRecordResult> getUnbatchedResults() {
        return unbatchedResults;
    }

    /**
     * Hop-1-paired gateway records with no {@code settlement_id}. Each is an
     * EXCEPTION carrying {@code NO_SETTLEMENT_ID} (Step 2.5) — reported separately
     * from {@link #getResults()} because they never became part of any group.
     */
    public List<CanonicalRecord> getUngroupableRecords() {
        return ungroupableRecords;
    }

    public List<Hop2OrphanResult> getOrphans() {
        return orphans;
    }

    /**
     * The Step 2.10 verdict for every Hop 1 result — including Hop 1 UNMATCHED
     * records, which carry {@code NOT_APPLICABLE} on the Hop 2 side.
     */
    public List<CombinedResult> getCombinedResults() {
        return combinedResults;
    }

    public Map<Hop2Status, Integer> getStatusCounts() {
        return Collections.unmodifiableMap(statusCounts);
    }

    /**
     * The status breakdown of the unbatched captures only. A separate map rather than
     * entries folded into {@link #getStatusCounts()}, because these are records and
     * those are groups — one number covering both would be a count of nothing in
     * particular.
     */
    public Map<Hop2Status, Integer> getUnbatchedStatusCounts() {
        return Collections.unmodifiableMap(unbatchedStatusCounts);
    }

    public Map<CombinedStatus, Integer> getCombinedStatusCounts() {
        return Collections.unmodifiableMap(combinedStatusCounts);
    }

    public int getTotalGroups() {
        return results.size();
    }

    public int getTotalGroupedRecords() {
        int total = 0;
        for (Hop2Result r : results) {
            total += (r.getGroup() == null) ? 0 : r.getGroup().getRecordCount();
        }
        return total;
    }

    public int getUngroupableCount() {
        return ungroupableRecords.size();
    }

    public int getUnbatchedCount() {
        return unbatchedResults.size();
    }

    /**
     * How many settlement groups contain at least one capture Hop 1 could not pair —
     * batches whose total ties to the bank only in part on the gateway's own figure.
     */
    public int getGroupsWithUnreconciledMembersCount() {
        int total = 0;
        for (Hop2Result r : results) {
            if (r.getGroup() != null && r.getGroup().hasUnreconciledMembers()) {
                total++;
            }
        }
        return total;
    }

    public int getCleanCount() {
        return statusCounts.getOrDefault(Hop2Status.CLEAN_VERIFIED, 0)
                + statusCounts.getOrDefault(Hop2Status.CLEAN_UNVERIFIED, 0);
    }

    public int getExceptionCount() {
        return statusCounts.getOrDefault(Hop2Status.EXCEPTION, 0);
    }

    public int getPendingCount() {
        return statusCounts.getOrDefault(Hop2Status.PENDING_SETTLEMENT, 0);
    }

    public int getOverdueCount() {
        return statusCounts.getOrDefault(Hop2Status.OVERDUE_SETTLEMENT, 0);
    }

    /**
     * @return clean groups (verified + unverified) / total groups, or 0.0 when there
     *         are no groups. See the class note on why pending and overdue count as
     *         not matched.
     */
    public double getMatchRate() {
        int total = getTotalGroups();
        return total == 0 ? 0.0 : (double) getCleanCount() / total;
    }
}
