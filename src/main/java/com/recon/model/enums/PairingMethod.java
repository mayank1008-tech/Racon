package com.recon.model.enums;

/**
 * How a left-side record was paired to a right-side record during Stage A.
 * NONE means the record remained unpaired.
 *
 * <p>Shared by both hops. Hop 1 (Step 2.1) pairs ledger → gateway; Hop 2
 * (Step 2.6) pairs settlement <b>group</b> → bank credit and reuses
 * {@code UTR_MATCH} for its Attempt 2 and {@code AMOUNT_DATE_FUZZY} for its
 * Attempt 3 fallback, adding only {@code SETTLEMENT_ID_PARSED} for Attempt 1's
 * settlement-ID search inside the bank narration.
 */
public enum PairingMethod {
    EXACT_KEY,            // order_id / payment_id exact match (Hop 1 Sources 1, 2)
    UTR_MATCH,            // UTR exact match (Hop 1 Source 3; Hop 2 Attempt 2)
    SETTLEMENT_ID_PARSED, // settlement_id parsed out of the bank narration (Hop 2 Attempt 1)
    AMOUNT_DATE_FUZZY,    // fuzzy amount + date within window (Hop 1 Source 4; Hop 2 Attempt 3)
    TEXT_FUZZY,           // description similarity (Hop 1 Source 5)
    NONE                  // unpaired
}
