package com.recon.model.hop1.enums;

/**
 * Final per-record status after Hop 1 (Step 2.4).
 */
public enum Hop1Status {
    CLEAN_VERIFIED,   // paired; every check ran and passed
    CLEAN_UNVERIFIED, // paired; all runnable checks passed but some were UNAVAILABLE
    EXCEPTION,        // paired; at least one check FAILED
    UNMATCHED         // no gateway counterpart
}
