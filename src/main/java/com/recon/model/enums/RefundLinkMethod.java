package com.recon.model.enums;

/**
 * How a refund/chargeback child row was linked to its parent capture within a
 * single source (Step 1.6).
 */
public enum RefundLinkMethod {
    KEY_BASED,              // linked via referencePaymentId or orderId
    FUZZY_LINKED,           // linked via amount+date heuristic (Path 2.5)
    FUZZY_LINKED_AMBIGUOUS, // fuzzy linked but multiple candidates existed
    UNLINKED                // couldn't link at all
}
