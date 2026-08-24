package com.recon.model.enums;

/**
 * The role a source plays in the reconciliation chain.
 * For Hop 1 we need at least one INTERNAL_LEDGER and one PAYMENT_GATEWAY.
 */
public enum SourceType {
    INTERNAL_LEDGER,
    PAYMENT_GATEWAY,
    BANK_STATEMENT,
    MARKETPLACE,
    ERP_EXPORT,
    OTHER
}
