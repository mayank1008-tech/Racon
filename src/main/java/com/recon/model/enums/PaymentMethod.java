package com.recon.model.enums;

/**
 * Normalized payment instrument. OTHER is used when a source value cannot be
 * mapped to a known instrument (never fabricated).
 */
public enum PaymentMethod {
    UPI,
    CREDIT_CARD,
    DEBIT_CARD,
    NET_BANKING,
    WALLET,
    NEFT,
    RTGS,
    IMPS,
    OTHER
}
