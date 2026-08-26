package com.recon.model.hop2.enums;

/**
 * Business-facing exception categories emitted at Step 2.8, mapped from FAIL
 * evidence plus the structural failures that no check can produce (a group with
 * no bank credit, a gateway record with no settlement id, a bank credit nobody
 * claimed).
 */
public enum Hop2Exception {
    SETTLEMENT_NOT_IN_BANK,     // group unpaired; expected credit absent from the bank feed
    SETTLEMENT_OVERDUE,         // group unpaired and past its window (accompanies OVERDUE_SETTLEMENT)
    SETTLEMENT_MISSING,         // group unpaired well past its window — treated as lost
    SETTLEMENT_AMOUNT_MISMATCH, // <- SETTLEMENT_SUM_MISMATCH evidence
    SETTLEMENT_PARTIAL_MISMATCH,// <- SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS evidence
    SETTLEMENT_DELAYED,         // <- SETTLEMENT_SIGNIFICANTLY_DELAYED evidence
    UTR_IDENTITY_MISMATCH,      // <- UTR_MISMATCH evidence
    NO_SETTLEMENT_ID,           // gateway record carries no settlement_id — cannot be grouped
    SETTLEMENT_NOT_YET_BATCHED, // gateway says "awaiting payout batch", and it is now well overdue
    UNMATCHED_BANK_CREDIT,      // bank credit line claimed by no settlement group (Step 2.9)
    AMBIGUOUS_SETTLEMENT        // <- PairingFlag.AMBIGUOUS_PAIR on the winning pairing
}
