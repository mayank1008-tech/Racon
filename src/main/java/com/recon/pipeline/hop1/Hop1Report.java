package com.recon.pipeline.hop1;

import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.OrphanResult;
import com.recon.model.hop1.enums.Hop1Status;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The aggregate output of a Hop 1 run: every ledger record's {@link Hop1Result},
 * the gateway {@link OrphanResult}s, and convenience roll-ups (status counts,
 * match rate) for reporting.
 *
 * <p>"Match rate" here is the fraction of ledger records that were paired AND
 * clean (CLEAN_VERIFIED + CLEAN_UNVERIFIED). EXCEPTION and UNMATCHED are counted
 * honestly as not-matched, in keeping with Track 04's throughput + measured
 * accuracy + real exception list requirement.
 */
public class Hop1Report {

    private final List<Hop1Result> results;
    private final List<OrphanResult> orphans;
    private final Map<Hop1Status, Integer> statusCounts;

    public Hop1Report(List<Hop1Result> results, List<OrphanResult> orphans) {
        this.results = List.copyOf(results);
        this.orphans = List.copyOf(orphans);
        this.statusCounts = computeStatusCounts(results);
    }

    private static Map<Hop1Status, Integer> computeStatusCounts(List<Hop1Result> results) {
        Map<Hop1Status, Integer> counts = new EnumMap<>(Hop1Status.class);
        for (Hop1Status status : Hop1Status.values()) {
            counts.put(status, 0);
        }
        for (Hop1Result r : results) {
            counts.merge(r.getStatus(), 1, Integer::sum);
        }
        return counts;
    }

    public List<Hop1Result> getResults() {
        return results;
    }

    public List<OrphanResult> getOrphans() {
        return orphans;
    }

    public Map<Hop1Status, Integer> getStatusCounts() {
        return Collections.unmodifiableMap(statusCounts);
    }

    public int getTotalLedgerRecords() {
        return results.size();
    }

    public int getCleanCount() {
        return statusCounts.getOrDefault(Hop1Status.CLEAN_VERIFIED, 0)
                + statusCounts.getOrDefault(Hop1Status.CLEAN_UNVERIFIED, 0);
    }

    public int getExceptionCount() {
        return statusCounts.getOrDefault(Hop1Status.EXCEPTION, 0);
    }

    public int getUnmatchedCount() {
        return statusCounts.getOrDefault(Hop1Status.UNMATCHED, 0);
    }

    /**
     * @return clean (verified + unverified) / total, or 0.0 when there are no
     *         ledger records.
     */
    public double getMatchRate() {
        int total = getTotalLedgerRecords();
        return total == 0 ? 0.0 : (double) getCleanCount() / total;
    }
}
