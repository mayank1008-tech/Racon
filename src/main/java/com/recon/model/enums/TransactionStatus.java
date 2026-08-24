package com.recon.model.enums;

/**
 * Normalized transaction status across all sources.
 * UNKNOWN is used when a source status cannot be mapped to a known value
 * (never fabricated to a "reasonable" default).
 */
public enum TransactionStatus {
    CAPTURED,
    REFUNDED,
    FAILED,
    DISPUTED,
    PENDING,
    UNKNOWN
}
