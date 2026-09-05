package com.recon.ai.model;

/**
 * One exception case paired with whatever the AI layer managed to say about it.
 *
 * <p>Every case gets one of these, explained or not. A case the AI never looked at still
 * appears in the report with its full deterministic content and an
 * {@link AiReviewStatus#NOT_REQUESTED} marker — the alternative, listing only the
 * explained cases, would present the top slice of a ranking as if it were the whole
 * exception list.
 */
public class AiCaseReview {

    private final ExceptionCase exceptionCase;
    private final AiReviewStatus reviewStatus;
    private final AiExplanation explanation; // nullable unless reviewStatus == GENERATED

    private AiCaseReview(ExceptionCase exceptionCase,
                         AiReviewStatus reviewStatus,
                         AiExplanation explanation) {
        this.exceptionCase = exceptionCase;
        this.reviewStatus = reviewStatus;
        this.explanation = explanation;
    }

    /** The model answered usefully. */
    public static AiCaseReview generated(ExceptionCase exceptionCase, AiExplanation explanation) {
        return new AiCaseReview(exceptionCase, AiReviewStatus.GENERATED, explanation);
    }

    /** Outside the top-N window, so no call was spent here. */
    public static AiCaseReview notRequested(ExceptionCase exceptionCase) {
        return new AiCaseReview(exceptionCase, AiReviewStatus.NOT_REQUESTED, null);
    }

    /** The AI layer was off or unconfigured, so nothing was attempted at all. */
    public static AiCaseReview unavailable(ExceptionCase exceptionCase) {
        return new AiCaseReview(exceptionCase, AiReviewStatus.UNAVAILABLE, null);
    }

    /** A call was made and produced nothing usable. */
    public static AiCaseReview failed(ExceptionCase exceptionCase) {
        return new AiCaseReview(exceptionCase, AiReviewStatus.FAILED, null);
    }

    public ExceptionCase getExceptionCase() {
        return exceptionCase;
    }

    public AiReviewStatus getReviewStatus() {
        return reviewStatus;
    }

    /** Null unless {@link #getReviewStatus()} is {@link AiReviewStatus#GENERATED}. */
    public AiExplanation getExplanation() {
        return explanation;
    }

    public boolean hasExplanation() {
        return reviewStatus == AiReviewStatus.GENERATED
                && explanation != null
                && explanation.hasContent();
    }

    @Override
    public String toString() {
        return "AiCaseReview{" + exceptionCase.getCaseId() + " " + reviewStatus + "}";
    }
}
