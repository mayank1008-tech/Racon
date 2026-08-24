package com.recon.model.enums;

/**
 * The outcome bucket of a single validation Evidence item (Step 2.3).
 */
public enum EvidenceCategory {
    PASS,        // check ran and passed
    FAIL,        // check ran and found a problem
    UNAVAILABLE  // check couldn't run due to missing data
}
