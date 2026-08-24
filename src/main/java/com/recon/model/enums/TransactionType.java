package com.recon.model.enums;

/**
 * The nature of a transaction row. Drives matching (type must agree across
 * sources) and refund linking (REFUND/CHARGEBACK link to a PAYMENT parent).
 */
public enum TransactionType {
    PAYMENT,
    REFUND,
    CHARGEBACK,
    ADJUSTMENT,
    SETTLEMENT_CREDIT
}
