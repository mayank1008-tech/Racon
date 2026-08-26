package com.recon.model.hop1.enums;

/**
 * Subcategorization of unclaimed gateway records (Step 2.2 Reverse Orphan
 * Detection).
 */
public enum OrphanType {
    DUPLICATE_CHARGE_SUSPECTED,   // orderId matches an already-paired ledger record (HIGH)
    ORPHAN_REFUND,                // REFUND/CHARGEBACK with no traceable parent (MEDIUM)
    UNIDENTIFIABLE_GATEWAY_RECORD,// orderId AND paymentId both null (MEDIUM)
    MISSING_IN_LEDGER             // gateway processed a payment ledger never saw (HIGH)
}
