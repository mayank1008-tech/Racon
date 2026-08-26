package com.recon.model.hop1.enums;

/**
 * Business-facing exception categories emitted at Step 2.4, mapped from FAIL
 * evidence (plus MISSING_IN_GATEWAY for unpaired and PAYMENT_RETRY_AMBIGUITY
 * from pairing flags).
 */
public enum Hop1Exception {
    FEE_OVERCHARGE,          // <- MDR_OVERCHARGE
    FEE_UNDERCHARGE,         // <- MDR_UNDERCHARGE
    GST_ERROR,               // <- GST_MISMATCH
    TDS_ERROR,               // <- TDS_MISMATCH
    NET_AMOUNT_ERROR,        // <- NET_VS_CONTRACT_MISMATCH
    FEE_ARITHMETIC_ERROR,    // <- FEE_INTERNALLY_INCONSISTENT
    AMOUNT_MISMATCH,         // <- AMOUNT_MISMATCH
    STATUS_CONFLICT,         // <- STATUS_CONFLICT
    STALE_LEDGER_STATUS,     // <- STATUS_CONFLICT_STALE_LEDGER
    DATE_ANOMALY,            // <- DATE_DISTANT
    PAYMENT_METHOD_MISMATCH, // <- PAYMENT_METHOD_MISMATCH
    REFUND_NOT_FOUND,        // <- REFUND_MISSING_IN_GATEWAY
    UNRECORDED_REFUND,       // <- REFUND_MISSING_IN_LEDGER
    REFUND_DISCREPANCY,      // <- REFUND_AMOUNT_MISMATCH
    PAYMENT_RETRY_AMBIGUITY, // <- pairing flag
    MISSING_IN_GATEWAY       // <- UNPAIRED ledger record
}
