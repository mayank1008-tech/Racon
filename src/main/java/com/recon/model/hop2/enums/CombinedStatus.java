package com.recon.model.hop2.enums;

/**
 * The final per-record verdict after joining both hops (Step 2.10).
 *
 * <p>A record is only truly reconciled when <b>both</b> hops agree: Hop 1 proves
 * the gateway charged what the ledger expected, Hop 2 proves the bank actually
 * paid it. Reporting the two separately lets a fee error hide behind a clean
 * settlement (and vice versa), so the pair is collapsed into one value here.
 *
 * <p>The mapping lives in
 * {@link com.recon.validation.hop2.CombinedStatusAssigner CombinedStatusAssigner}.
 */
public enum CombinedStatus {
    FULLY_RECONCILED,          // hop1 CLEAN_VERIFIED   + hop2 CLEAN_VERIFIED
    RECONCILED_WITH_TOLERANCE, // hop1 CLEAN_VERIFIED   + hop2 CLEAN_UNVERIFIED
    RECONCILED_UNVERIFIED_FEES,// hop1 CLEAN_UNVERIFIED + hop2 CLEAN_VERIFIED
    RECONCILED_UNVERIFIED,     // hop1 CLEAN_UNVERIFIED + hop2 CLEAN_UNVERIFIED
    PENDING_SETTLEMENT,        // hop1 CLEAN (either)   + hop2 PENDING_SETTLEMENT
    OVERDUE_SETTLEMENT,        // hop1 CLEAN (either)   + hop2 OVERDUE_SETTLEMENT
    SETTLEMENT_EXCEPTION,      // hop1 CLEAN (either)   + hop2 EXCEPTION
    PARTIALLY_RECONCILED,      // hop1 CLEAN (either)   + hop2 NOT_APPLICABLE
    MATCHED_WITH_EXCEPTIONS,   // hop1 EXCEPTION        + hop2 CLEAN (either)
    MULTIPLE_EXCEPTIONS,       // hop1 EXCEPTION        + hop2 EXCEPTION
    EXCEPTION_AND_PENDING,     // hop1 EXCEPTION        + hop2 PENDING / OVERDUE
    UNMATCHED                  // hop1 UNMATCHED        + hop2 NOT_APPLICABLE
}
