package com.recon.model.enums;

/**
 * How a ledger record was paired to a gateway record (Step 2.1 Stage A).
 * NONE means the record remained unpaired.
 */
public enum PairingMethod {
    EXACT_KEY,        // order_id / payment_id exact match (Sources 1, 2)
    UTR_MATCH,        // UTR exact match (Source 3)
    AMOUNT_DATE_FUZZY,// fuzzy amount + date within window (Source 4)
    TEXT_FUZZY,       // description similarity (Source 5)
    NONE              // unpaired
}
