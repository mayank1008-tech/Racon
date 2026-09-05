package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.enums.TransactionStatus;
import com.recon.model.enums.TransactionType;
import com.recon.validation.hop1.ValidationCheck;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Check 6 (Step 2.3) — Refund Group Validation.
 *
 * <p>Runs only when there is refund involvement on either side:
 * <ul>
 *   <li>Existence: ledger REFUNDED but no gateway refund child →
 *       REFUND_MISSING_IN_GATEWAY (FAIL); gateway refund child but ledger not
 *       REFUNDED → REFUND_MISSING_IN_LEDGER (FAIL).</li>
 *   <li>Amount (when both sides have refund data): ledger refund amount vs the
 *       sum of abs(child.grossAmount) across gateway refund children →
 *       REFUND_AMOUNT_MATCH (PASS) / REFUND_AMOUNT_MISMATCH (FAIL).</li>
 * </ul>
 *
 * <p>The {@link ValidationCheck} contract only provides the GATEWAY group, so
 * the ledger-side refund amount is taken from the ledger record's
 * {@code adjustmentAmount} when present (the canonical field that carries a
 * ledger refund/adjustment figure). If it is absent, the amount sub-check is
 * simply not run (no fabricated value).
 */
@Component
public class RefundGroupCheck implements ValidationCheck {

    @Override
    public int order() {
        return 6;
    }

    @Override
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        boolean refundOnLedger = ledger.getStatus() == TransactionStatus.REFUNDED;
        // We assumed that gateway will always create a separate row refunds,
        // but it may not be true because what if refund status was updated in the capture itself?
        // So we have to check transaction type and transaction status as well
        boolean refundOnGateway = (gatewayGroup != null && gatewayGroup.hasRefundChildren())
                || (gateway != null && gateway.getTransactionType() == TransactionType.REFUND
                || (gateway != null && gateway.getStatus() == TransactionStatus.REFUNDED));

        // No refund involvement on either side → skip (no evidence).
        if (!refundOnLedger && !refundOnGateway) {
            return List.of();
        }

        List<Evidence> evidence = new ArrayList<>();

        // Existence checks.
        if (refundOnLedger && !refundOnGateway) {
            evidence.add(Evidence.of(EvidenceType.REFUND_MISSING_IN_GATEWAY, EvidenceCategory.FAIL)
                    .detail("note", "Ledger marks REFUNDED but no refund row linked in gateway group")
                    .build());
        }
        if (refundOnGateway && !refundOnLedger) {
            evidence.add(Evidence.of(EvidenceType.REFUND_MISSING_IN_LEDGER, EvidenceCategory.FAIL)
                    .detail("note", "Gateway has a refund child but ledger is not marked REFUNDED")
                    .build());
        }

        // Amount check (only if both sides have refund data available).
        Long ledgerRefundAmount = ledgerRefundAmount(ledger);
        Long gatewayRefundAmount = gatewayRefundAmount(gateway, gatewayGroup);

        if (ledgerRefundAmount != null && gatewayRefundAmount != null) {
            if (ledgerRefundAmount.equals(gatewayRefundAmount)) {
                evidence.add(Evidence.of(EvidenceType.REFUND_AMOUNT_MATCH, EvidenceCategory.PASS)
                        .detail("amount", gatewayRefundAmount)
                        .build());
            } else {
                evidence.add(Evidence.of(EvidenceType.REFUND_AMOUNT_MISMATCH, EvidenceCategory.FAIL)
                        .detail("ledger", ledgerRefundAmount)
                        .detail("gateway", gatewayRefundAmount)
                        .detail("delta", gatewayRefundAmount - ledgerRefundAmount)
                        .build());
            }
        }

        return evidence;
    }

    /**
     * Ledger-side refund amount, in paise, if the ledger carries one via
     * adjustmentAmount. Absolute value; null when absent (never fabricated).
     *
     * <p>When the ledger row <i>is</i> the refund, its own gross is the refund amount —
     * a refund row does not carry itself as an adjustment.
     */
    private Long ledgerRefundAmount(CanonicalRecord ledger) {
        if (ledger.getTransactionType() == TransactionType.REFUND && ledger.getGrossAmount() != null) {
            return Math.abs(ledger.getGrossAmount());
        }
        Long adjustment = ledger.getAdjustmentAmount();
        return adjustment == null ? null : Math.abs(adjustment);
    }

    /**
     * Gateway-side refund amount, in paise. The group's linked children when there are
     * any, otherwise the paired row's own gross when that row is itself the refund.
     * Null when neither applies (never fabricated).
     */
    private Long gatewayRefundAmount(CanonicalRecord gateway, TransactionGroup gatewayGroup) {
        if (gatewayGroup != null && gatewayGroup.hasRefundChildren()) {
            return gatewayGroup.totalRefundAmountPaise();
        }
        if (gateway != null
                && gateway.getTransactionType() == TransactionType.REFUND
                && gateway.getGrossAmount() != null) {
            return Math.abs(gateway.getGrossAmount());
        }
        return null;
    }
}
