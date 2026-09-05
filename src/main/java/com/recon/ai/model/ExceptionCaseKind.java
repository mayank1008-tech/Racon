package com.recon.ai.model;

/**
 * Which of the three exception sources a case came from.
 *
 * <p>The three are genuinely different shapes, not one shape with missing fields: a
 * non-reconciled record has both hops' verdicts, a gateway orphan has no ledger row to
 * compare against, and a bank orphan has no gateway row. Naming the kind lets the
 * printer and the impact rules branch on a fact rather than on which reference happens
 * to be null.
 */
public enum ExceptionCaseKind {

    /** A gateway record whose Step 2.10 combined status is not FULLY_RECONCILED. */
    NON_RECONCILED_RECORD,

    GATEWAY_ORPHAN,

    BANK_ORPHAN
}
