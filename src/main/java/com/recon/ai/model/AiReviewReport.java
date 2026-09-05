package com.recon.ai.model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The complete output of Phase 3: every exception case in financial-impact order, each
 * with its review status and optional explanation, plus the batch-level narrative.
 */
public class AiReviewReport {

    private final List<AiCaseReview> caseReviews;
    private final BatchSummary batchSummary;        // nullable
    private final AiReviewStatus batchSummaryStatus;

    private final boolean aiReviewEnabled;
    private final boolean llmConfigured;
    private final String modelName;
    private final int requestedCaseLimit;
    private final String skipReason;                // nullable

    private final Map<AiReviewStatus, Integer> reviewStatusCounts;

    public AiReviewReport(List<AiCaseReview> caseReviews,
                          BatchSummary batchSummary,
                          AiReviewStatus batchSummaryStatus,
                          boolean aiReviewEnabled,
                          boolean llmConfigured,
                          String modelName,
                          int requestedCaseLimit,
                          String skipReason) {
        this.caseReviews = (caseReviews == null) ? List.of() : List.copyOf(caseReviews);
        this.batchSummary = batchSummary;
        this.batchSummaryStatus = batchSummaryStatus;
        this.aiReviewEnabled = aiReviewEnabled;
        this.llmConfigured = llmConfigured;
        this.modelName = modelName;
        this.requestedCaseLimit = requestedCaseLimit;
        this.skipReason = skipReason;
        this.reviewStatusCounts = computeReviewStatusCounts(this.caseReviews);
    }

    /**
     * Pre-seeded with every status at 0, matching
     * {@link com.recon.pipeline.hop1.Hop1Report Hop1Report}'s rule: an absent line is
     * indistinguishable from a forgotten one.
     */
    private static Map<AiReviewStatus, Integer> computeReviewStatusCounts(List<AiCaseReview> reviews) {
        Map<AiReviewStatus, Integer> counts = new EnumMap<>(AiReviewStatus.class);
        for (AiReviewStatus status : AiReviewStatus.values()) {
            counts.put(status, 0);
        }
        for (AiCaseReview review : reviews) {
            counts.merge(review.getReviewStatus(), 1, Integer::sum);
        }
        return counts;
    }

    /**
     * Every case, ranked by financial impact descending under
     * {@link com.recon.ai.ExceptionCaseAssembler#BY_FINANCIAL_IMPACT}. The full list, not
     * the explained slice.
     */
    public List<AiCaseReview> getCaseReviews() {
        return caseReviews;
    }

    /** Null when Step 3.3 was disabled, unconfigured, or failed. */
    public BatchSummary getBatchSummary() {
        return batchSummary;
    }

    /** Why {@link #getBatchSummary()} is or is not present. */
    public AiReviewStatus getBatchSummaryStatus() {
        return batchSummaryStatus;
    }

    public boolean isAiReviewEnabled() {
        return aiReviewEnabled;
    }

    public boolean isLlmConfigured() {
        return llmConfigured;
    }

    /** The model that was called, or would have been. Provenance for the report. */
    public String getModelName() {
        return modelName;
    }

    /**
     * The configured cap on individually explained cases. Reported next to the achieved
     * count so a reader can see whether coverage was limited by the cap or by the number
     * of exceptions actually found.
     */
    public int getRequestedCaseLimit() {
        return requestedCaseLimit;
    }

    /**
     * Plain-language reason the AI layer produced nothing, or null when it ran. Stated in
     * the report rather than only logged: a silent absence reads as "no problems found".
     */
    public String getSkipReason() {
        return skipReason;
    }

    public Map<AiReviewStatus, Integer> getReviewStatusCounts() {
        return Collections.unmodifiableMap(reviewStatusCounts);
    }

    public int getCaseCount() {
        return caseReviews.size();
    }

    public int getExplainedCount() {
        return reviewStatusCounts.getOrDefault(AiReviewStatus.GENERATED, 0);
    }

    public int getFailedCount() {
        return reviewStatusCounts.getOrDefault(AiReviewStatus.FAILED, 0);
    }

    /**
     * Total quantified exposure across every case, in paise.
     *
     * <p>A sum of per-case magnitudes, so it answers "how much money is in question?" and
     * not "how much have we lost". Group-level impacts appear once per member record, so
     * this deliberately over-counts a shared settlement break rather than apportioning it
     * — see {@link com.recon.ai.FinancialImpactCalculator FinancialImpactCalculator}.
     */
    public long getTotalImpactPaise() {
        long total = 0;
        for (AiCaseReview review : caseReviews) {
            total += review.getExceptionCase().getFinancialImpactPaise();
        }
        return total;
    }

    @Override
    public String toString() {
        return "AiReviewReport{cases=" + getCaseCount()
                + ", explained=" + getExplainedCount()
                + ", model=" + modelName + "}";
    }
}
