package com.recon.model.enums;

/**
 * Flags attached to a candidate/paired result during Step 2.1 pairing.
 */
public enum PairingFlag {
    MULTIPLE_CAPTURES_SAME_ORDER,   // >1 CAPTURED gateway rows for the same order_id
    AMBIGUOUS_PAIR,                 // confidence capped due to ambiguity
    PAYMENT_RETRY_AMBIGUITY,        // surfaced into Hop1Exception at Step 2.4
    MULTIPLE_BANK_CREDITS_SAME_UTR  // Hop 2: >1 bank credit shares one settlement UTR
}
