package com.recon.ai.model;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Locale;

/**
 * The candidate root causes the architecture's Step 3.1 asks the model to choose from.
 *
 * <p>A closed vocabulary rather than free text, so the same underlying problem is named
 * the same way every time and Phase 4 can count them. Free-form causes would produce
 * "gateway fee issue", "MDR problem" and "fee mismatch" for one cause and make any
 * frequency table meaningless.
 *
 */
public enum RootCauseCategory {

    /** The gateway charged something other than the contracted rate card. */
    GATEWAY_FEE_ERROR,

    /** Nothing is wrong with the money; the two systems recorded it at different times. */
    TIMING_LAG,

    /** A human or an integration wrote the wrong value into one of the sources. */
    DATA_ENTRY_ERROR,

    /** A retried payment recorded more than once, or matched to the wrong attempt. */
    PAYMENT_RETRY,

    /** A refund for part of the original amount. */
    PARTIAL_REFUND,

    /** A refund deducted from a payout batch rather than debited separately. */
    REFUND_NETTING,

    /** A reproducible defect in one of the systems, not a one-off data problem. */
    SYSTEM_BUG,

    /** The pattern is not explainable as an error and warrants a human look. */
    POSSIBLE_FRAUD,

    /** Fees consistent with a rate card other than the one configured. */
    RATE_CARD_CHANGE,

    /** No category fits, or the model returned nothing usable. */
    UNKNOWN;

    /** Lenient parse — see {@link AiSeverity#fromJson(String)} for the reasoning. */
    @JsonCreator
    public static RootCauseCategory fromJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }
}
