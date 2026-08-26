package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.enums.TransactionStatus;
import com.recon.validation.hop1.ValidationCheck;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Check 4 (Step 2.3) — Status Agreement, refund-aware.
 *
 * <ul>
 *   <li>Equal statuses → STATUS_AGREE (PASS).</li>
 *   <li>ledger REFUNDED + gateway CAPTURED: if the gateway group has linked
 *       refund children → STATUS_AGREE_WITH_REFUND (PASS, the expected state for
 *       a refunded order); otherwise → STATUS_CONFLICT (FAIL).</li>
 *   <li>ledger CAPTURED + gateway REFUNDED → STATUS_CONFLICT_STALE_LEDGER (FAIL).</li>
 *   <li>any other disagreement → STATUS_CONFLICT (FAIL).</li>
 * </ul>
 */
@Component
public class StatusAgreementCheck implements ValidationCheck {

    @Override
    public int order() {
        return 4;
    }

    @Override
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        TransactionStatus ledgerStatus = ledger.getStatus();
        TransactionStatus gatewayStatus = gateway.getStatus();

        if (ledgerStatus == null || gatewayStatus == null) {
            return List.of(Evidence.of(EvidenceType.STATUS_AGREE, EvidenceCategory.UNAVAILABLE)
                    .detail("reason", "missing status on "
                            + (ledgerStatus == null ? "ledger" : "gateway"))
                    .build());
        }

        if (ledgerStatus == gatewayStatus) {
            return List.of(Evidence.of(EvidenceType.STATUS_AGREE, EvidenceCategory.PASS)
                    .detail("status", ledgerStatus).build());
        }

        // ledger REFUNDED, gateway CAPTURED — refund-aware.
        if (ledgerStatus == TransactionStatus.REFUNDED && gatewayStatus == TransactionStatus.CAPTURED) {
            if (gatewayGroup != null && gatewayGroup.hasRefundChildren()) {
                return List.of(Evidence.of(EvidenceType.STATUS_AGREE_WITH_REFUND, EvidenceCategory.PASS)
                        .detail("ledger", ledgerStatus)
                        .detail("gateway", gatewayStatus)
                        .detail("note", "Capture is CAPTURED; refund tracked as a linked child row.")
                        .build());
            }
            return List.of(Evidence.of(EvidenceType.STATUS_CONFLICT, EvidenceCategory.FAIL)
                    .detail("ledger", ledgerStatus)
                    .detail("gateway", gatewayStatus)
                    .detail("note", "No refund row found in gateway to explain the refunded status")
                    .build());
        }

        // ledger CAPTURED, gateway REFUNDED — stale ledger.
        if (ledgerStatus == TransactionStatus.CAPTURED && gatewayStatus == TransactionStatus.REFUNDED) {
            return List.of(Evidence.of(EvidenceType.STATUS_CONFLICT_STALE_LEDGER, EvidenceCategory.FAIL)
                    .detail("ledger", ledgerStatus)
                    .detail("gateway", gatewayStatus)
                    .detail("note", "Gateway shows refund, ledger still says captured")
                    .build());
        }

        // Any other disagreement.
        return List.of(Evidence.of(EvidenceType.STATUS_CONFLICT, EvidenceCategory.FAIL)
                .detail("ledger", ledgerStatus)
                .detail("gateway", gatewayStatus)
                .build());
    }
}
