package com.recon.model.hop2.enums;

/**
 * Final per-settlement-group status after Hop 2 (Step 2.8).
 *
 * <p>The first three values mirror
 * {@link com.recon.model.hop1.enums.Hop1Status Hop1Status} so both hops report on
 * the same three-tier honesty scale. The rest exist because Hop 2 is
 * <b>time-aware</b> in a way Hop 1 is not: a settlement group with no bank credit
 * yet is not automatically wrong. Money that is still inside its contractual T+N
 * window has not failed anything — it simply has not arrived. Calling that an
 * exception would drown the real failures in noise, so age decides:
 *
 * <ul>
 *   <li>within the window → {@link #PENDING_SETTLEMENT}</li>
 *   <li>past the window but under 2×window → {@link #OVERDUE_SETTLEMENT}</li>
 *   <li>beyond that → {@link #EXCEPTION} (the money is genuinely missing)</li>
 * </ul>
 */
public enum Hop2Status {
    CLEAN_VERIFIED,     // paired to a bank credit; every check ran and passed
    CLEAN_UNVERIFIED,   // paired; all runnable checks passed but some were UNAVAILABLE
    EXCEPTION,          // a check FAILED, or the settlement is missing outright
    PENDING_SETTLEMENT, // unpaired but still inside the contractual settlement window
    OVERDUE_SETTLEMENT, // unpaired and past the window, but not yet written off
    NOT_APPLICABLE      // Hop 2 never ran for this record (unpaired in Hop 1, or no group)
}
