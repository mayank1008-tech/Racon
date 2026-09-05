package com.recon.matching.hop1;

import com.recon.model.CanonicalRecord;
import com.recon.model.RefundLinkage;
import com.recon.model.enums.TransactionStatus;
import com.recon.model.enums.TransactionType;

/**
 * The UNIVERSAL PRE-FILTER (Step 2.1). Applied BEFORE scoring, BEFORE candidacy,
 * for EVERY candidate source (1–5). Non-negotiable — it prevents FAILED rows and
 * cross-type matches from leaking through any path.
 *
 * <p>Three rules:
 * <ol>
 *   <li>Transaction type must match (PAYMENT↔PAYMENT, REFUND↔REFUND).</li>
 *   <li>Reject terminal FAILED gateway rows unless the ledger row is also FAILED.</li>
 *   <li>Reject gateway rows that are already linked refund children of a group —
 *       unless the ledger row is itself a REFUND, which is the pairing that rule is
 *       not meant to block. See the note at rule 3.</li>
 * </ol>
 */
public class CandidateFilter {

    private final RefundLinkage gatewayLinkage;

    /**
     * @param gatewayLinkage the gateway pool's refund linkage (Step 1.6 output),
     *                       used for rule 3; may be null if refund linking wasn't
     *                       run (in which case rule 3 is a no-op)
     */
    public CandidateFilter(RefundLinkage gatewayLinkage) {
        this.gatewayLinkage = gatewayLinkage;
    }

    public boolean isValidCandidate(CanonicalRecord ledgerRecord, CanonicalRecord gatewayCandidate) {
        // Rule 1 — transaction type must match for PAYMENT and REFUND.
        TransactionType ledgerType = ledgerRecord.getTransactionType();
        TransactionType gatewayType = gatewayCandidate.getTransactionType();

        if (ledgerType == TransactionType.PAYMENT && gatewayType != TransactionType.PAYMENT) {
            return false;
        }
        if (ledgerType == TransactionType.REFUND && gatewayType != TransactionType.REFUND) {
            return false;
        }

        // Rule 2 — reject terminal failures unless ledger is also FAILED.
        if (gatewayCandidate.getStatus() == TransactionStatus.FAILED
                && ledgerRecord.getStatus() != TransactionStatus.FAILED) {
            return false;
        }

        // Rule 3 — reject already-linked refund children, EXCEPT when the ledger row is
        // itself the refund.

        boolean refundMatchedToItsOwnRefund =
                ledgerType == TransactionType.REFUND && gatewayType == TransactionType.REFUND;
        if (!refundMatchedToItsOwnRefund
                && gatewayLinkage != null
                && gatewayLinkage.isLinkedRefundChild(gatewayCandidate)) {
            return false;
        }

        return true;
    }
}
