package com.recon.model.enums;

/**
 * The specific finding produced by a validation check (Step 2.3).
 * Grouped by originating check. Every type referenced in the spec is present.
 */
public enum EvidenceType {
    // Check 1 — Gross amount
    AMOUNT_EXACT,
    AMOUNT_MISMATCH,

    // Check 2a — MDR
    MDR_VALID,
    MDR_OVERCHARGE,
    MDR_UNDERCHARGE,
    MDR_DATA_UNAVAILABLE,

    // Check 2b — GST on MDR
    GST_VALID,
    GST_MISMATCH,
    GST_DATA_UNAVAILABLE,

    // Check 2c — TDS
    TDS_VALID,
    TDS_MISMATCH,
    TDS_DATA_UNAVAILABLE,

    // Check 2d — Net vs contracted expectation
    NET_VS_CONTRACT_VALID,
    NET_VS_CONTRACT_MISMATCH,
    NET_DATA_UNAVAILABLE,

    // Check 2e — Internal consistency (gateway's own math)
    FEE_INTERNALLY_CONSISTENT,
    FEE_INTERNALLY_INCONSISTENT,
    INTERNAL_CONSISTENCY_CHECK_SKIPPED,

    // Check 3 — Date alignment
    DATE_EXACT,
    DATE_CLOSE,
    DATE_DRIFT,
    DATE_DISTANT,

    // Check 4 — Status agreement
    STATUS_AGREE,
    STATUS_AGREE_WITH_REFUND,
    STATUS_CONFLICT,
    STATUS_CONFLICT_STALE_LEDGER,

    // Check 5 — Payment method
    PAYMENT_METHOD_MATCH,
    PAYMENT_METHOD_MISMATCH,
    PAYMENT_METHOD_DATA_UNAVAILABLE,

    // Check 6 — Refund group
    REFUND_MISSING_IN_GATEWAY,
    REFUND_MISSING_IN_LEDGER,
    REFUND_AMOUNT_MATCH,
    REFUND_AMOUNT_MISMATCH,

    // --- Hop 2 CHECK 1 + 1b — Settlement sum match / refund netting (Step 2.7) ---
    SETTLEMENT_SUM_EXACT,
    SETTLEMENT_SUM_CLOSE,
    SETTLEMENT_SUM_MISMATCH,
    SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS,
    SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS,
    SETTLEMENT_SUM_DATA_UNAVAILABLE,

    // --- Hop 2 CHECK 2 — Settlement date (business days) ---
    SETTLEMENT_DATE_VALID,
    SETTLEMENT_SLIGHTLY_DELAYED,
    SETTLEMENT_SIGNIFICANTLY_DELAYED,
    SETTLEMENT_DATE_DATA_UNAVAILABLE,

    // --- Hop 2 CHECK 3 — UTR cross-confirmation ---
    UTR_CONFIRMED,
    UTR_MISMATCH,
    UTR_DATA_UNAVAILABLE,

    // --- Hop 2 CHECK 4 — Batch completeness ---
    SETTLEMENT_BATCH_FULLY_RECONCILED,
    SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES
}
