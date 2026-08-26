package com.recon.validation.hop2;

import com.recon.model.hop1.enums.Hop1Status;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Status;

/**
 * Step 2.10 Combined Status Assignment — joins one record's {@link Hop1Status} and
 * its settlement group's {@link Hop2Status} into a single {@link CombinedStatus}.
 *
 * <p>Reporting the two hop statuses separately lets a real problem hide: a
 * fee-mismatched record whose payout arrived on time looks clean in Hop 2, and a
 * perfectly-priced record whose money never came looks clean in Hop 1. The join is
 * what answers the only question a business user actually asks — "is this
 * transaction done?"
 *
 * <p>The table below is the architecture's, verbatim:
 * <pre>
 *   CLEAN_VERIFIED   + CLEAN_VERIFIED     → FULLY_RECONCILED
 *   CLEAN_VERIFIED   + CLEAN_UNVERIFIED   → RECONCILED_WITH_TOLERANCE
 *   CLEAN_UNVERIFIED + CLEAN_VERIFIED     → RECONCILED_UNVERIFIED_FEES
 *   CLEAN_UNVERIFIED + CLEAN_UNVERIFIED   → RECONCILED_UNVERIFIED
 *   CLEAN (either)   + PENDING_SETTLEMENT → PENDING_SETTLEMENT
 *   CLEAN (either)   + OVERDUE_SETTLEMENT → OVERDUE_SETTLEMENT
 *   CLEAN (either)   + EXCEPTION          → SETTLEMENT_EXCEPTION
 *   CLEAN (either)   + NOT_APPLICABLE     → PARTIALLY_RECONCILED
 *   EXCEPTION        + CLEAN (either)     → MATCHED_WITH_EXCEPTIONS
 *   EXCEPTION        + EXCEPTION          → MULTIPLE_EXCEPTIONS
 *   EXCEPTION        + PENDING/OVERDUE    → EXCEPTION_AND_PENDING
 *   UNMATCHED        + NOT_APPLICABLE     → UNMATCHED
 * </pre>
 *
 * <p>Two combinations the table leaves out are handled explicitly below rather than
 * left to fall through to a default — see {@link #assign(Hop1Status, Hop2Status)}.
 */
public class CombinedStatusAssigner {

    /**
     * Join the two hop verdicts.
     *
     * <p><b>Gaps in the spec's table, and how they are filled.</b> Both are resolved
     * toward the more severe reading, so the combined status never understates what
     * the individual hops found:
     * <ul>
     *   <li>{@code EXCEPTION + NOT_APPLICABLE} — not in the table, and unreachable in
     *       practice: a paired record that cannot be grouped gets Hop 2 EXCEPTION via
     *       {@code NO_SETTLEMENT_ID}, never NOT_APPLICABLE. Mapped to
     *       {@code MATCHED_WITH_EXCEPTIONS} because the Hop 1 exception is real and
     *       must be reported whatever Hop 2 did or did not do.</li>
     *   <li>{@code UNMATCHED + anything other than NOT_APPLICABLE} — unreachable by
     *       construction (Step 2.5: only PAIRED records enter Hop 2, so an UNMATCHED
     *       record can only carry NOT_APPLICABLE). Mapped to {@code UNMATCHED}: with
     *       no gateway counterpart there is nothing for Hop 2 to have verified, so
     *       the Hop 1 verdict stands.</li>
     * </ul>
     */
    public CombinedStatus assign(Hop1Status hop1Status, Hop2Status hop2Status) {
        return switch (hop1Status) {
            case CLEAN_VERIFIED -> switch (hop2Status) {
                case CLEAN_VERIFIED -> CombinedStatus.FULLY_RECONCILED;
                case CLEAN_UNVERIFIED -> CombinedStatus.RECONCILED_WITH_TOLERANCE;
                case PENDING_SETTLEMENT -> CombinedStatus.PENDING_SETTLEMENT;
                case OVERDUE_SETTLEMENT -> CombinedStatus.OVERDUE_SETTLEMENT;
                case EXCEPTION -> CombinedStatus.SETTLEMENT_EXCEPTION;
                case NOT_APPLICABLE -> CombinedStatus.PARTIALLY_RECONCILED;
            };
            case CLEAN_UNVERIFIED -> switch (hop2Status) {
                case CLEAN_VERIFIED -> CombinedStatus.RECONCILED_UNVERIFIED_FEES;
                case CLEAN_UNVERIFIED -> CombinedStatus.RECONCILED_UNVERIFIED;
                case PENDING_SETTLEMENT -> CombinedStatus.PENDING_SETTLEMENT;
                case OVERDUE_SETTLEMENT -> CombinedStatus.OVERDUE_SETTLEMENT;
                case EXCEPTION -> CombinedStatus.SETTLEMENT_EXCEPTION;
                case NOT_APPLICABLE -> CombinedStatus.PARTIALLY_RECONCILED;
            };
            case EXCEPTION -> switch (hop2Status) {
                case CLEAN_VERIFIED, CLEAN_UNVERIFIED -> CombinedStatus.MATCHED_WITH_EXCEPTIONS;
                case EXCEPTION -> CombinedStatus.MULTIPLE_EXCEPTIONS;
                case PENDING_SETTLEMENT, OVERDUE_SETTLEMENT -> CombinedStatus.EXCEPTION_AND_PENDING;
                // Gap: see the method note. The Hop 1 exception is reported regardless.
                case NOT_APPLICABLE -> CombinedStatus.MATCHED_WITH_EXCEPTIONS;
            };
            // A Hop 1 UNMATCHED record never enters Hop 2, so its Hop 2 status is
            // always NOT_APPLICABLE; the Hop 1 verdict is the whole story.
            case UNMATCHED -> CombinedStatus.UNMATCHED;
        };
    }
}
