package com.recon.eval;

import java.util.List;

/**
 * The engine's measured accuracy against {@link GroundTruth} — the answer to "how often is
 * it right", as distinct from a match rate, which only says how often it found *something*.
 *
 * <p>Reported as a confusion matrix over <b>rows</b>, where the positive class is "this row
 * is an anomaly":
 * <ul>
 *   <li><b>TP</b> — seeded anomaly, engine raised an exception naming an acceptable code.</li>
 *   <li><b>FN</b> — seeded anomaly the engine passed as clean, or flagged with a code that
 *       does not describe the seeded fault. Both are misses; {@link #misdiagnosed} counts
 *       the second kind separately, because "found a problem but named it wrong" is a
 *       materially different failure from "saw nothing".</li>
 *   <li><b>FP</b> — clean row the engine flagged. The number that matters most in practice:
 *       a reconciler that cries wolf on good rows is unusable regardless of its recall.</li>
 *   <li><b>TN</b> — clean row the engine passed.</li>
 * </ul>
 *
 * <p>Precision, recall and F1 are computed from those four, and every figure is a ratio of
 * counted rows — no threshold, no weighting, nothing tuned. When a feed contains no seeded
 * anomalies at all the report is {@link #applicable()} {@code false} with a stated reason,
 * rather than a vacuous 100%.
 */
public record EvaluationReport(boolean applicable,
                               String inapplicableReason,
                               int truePositives,
                               int falseNegatives,
                               int falsePositives,
                               int trueNegatives,
                               int misdiagnosed,
                               List<CaseOutcome> outcomes) {

    /** One scored row. */
    public record CaseOutcome(String orderId,
                              String sourceName,
                              Integer sourceRowNumber,
                              String expectedDescription,
                              List<String> expectedCodes,
                              List<String> actualCodes,
                              Verdict verdict) {
    }

    public enum Verdict {
        /** Seeded anomaly, correctly identified. */
        TRUE_POSITIVE,
        /** Seeded anomaly the engine passed as clean. */
        MISSED,
        /** Seeded anomaly flagged, but with a code that does not describe the seeded fault. */
        MISDIAGNOSED,
        /** Clean row the engine wrongly flagged. */
        FALSE_POSITIVE
    }

    public static EvaluationReport notApplicable(String reason) {
        return new EvaluationReport(false, reason, 0, 0, 0, 0, 0, List.of());
    }

    /** Seeded anomalies present in the feed. */
    public int labelledAnomalies() {
        return truePositives + falseNegatives;
    }

    /** Rows expected to be clean. */
    public int labelledClean() {
        return trueNegatives + falsePositives;
    }

    public int totalScored() {
        return labelledAnomalies() + labelledClean();
    }

    /**
     * Of the rows flagged, the share that were genuinely anomalous. Zero when nothing was
     * flagged — vacuously perfect precision would be the wrong thing to display.
     */
    public double precision() {
        int flagged = truePositives + falsePositives;
        return flagged == 0 ? 0.0 : (double) truePositives / flagged;
    }

    /** Of the seeded anomalies, the share the engine caught. */
    public double recall() {
        int anomalies = labelledAnomalies();
        return anomalies == 0 ? 0.0 : (double) truePositives / anomalies;
    }

    public double f1() {
        double p = precision();
        double r = recall();
        return (p + r) == 0.0 ? 0.0 : 2 * p * r / (p + r);
    }

    /**
     * Share of all scored rows classified correctly. Reported alongside precision and
     * recall rather than instead of them: with anomalies a small minority of any realistic
     * feed, accuracy alone stays high even for an engine that finds nothing.
     */
    public double accuracy() {
        int total = totalScored();
        return total == 0 ? 0.0 : (double) (truePositives + trueNegatives) / total;
    }

    public List<CaseOutcome> outcomesWith(Verdict verdict) {
        return outcomes.stream().filter(o -> o.verdict() == verdict).toList();
    }
}
