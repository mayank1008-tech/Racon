package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.util.DateUtils;
import com.recon.validation.hop1.ValidationCheck;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Check 3 (Step 2.3) — Date Alignment. Buckets the absolute day gap between
 * ledger and gateway transaction dates:
 * <ul>
 *   <li>0 → DATE_EXACT (PASS)</li>
 *   <li>1 → DATE_CLOSE (PASS, gap)</li>
 *   <li>2–3 → DATE_DRIFT (PASS, gap — noted but tolerated)</li>
 *   <li>&gt;3 → DATE_DISTANT (FAIL, gap)</li>
 * </ul>
 */
@Component
public class DateAlignmentCheck implements ValidationCheck {

    @Override
    public int order() {
        return 3;
    }

    @Override
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        if (ledger.getTransactionDate() == null || gateway.getTransactionDate() == null) {
            return List.of(Evidence.of(EvidenceType.DATE_EXACT, EvidenceCategory.UNAVAILABLE)
                    .detail("reason", "missing transaction date on "
                            + (ledger.getTransactionDate() == null ? "ledger" : "gateway"))
                    .build());
        }

        long gap = DateUtils.absDaysBetween(ledger.getTransactionDate(), gateway.getTransactionDate());

        if (gap == 0) {
            return List.of(Evidence.of(EvidenceType.DATE_EXACT, EvidenceCategory.PASS).build());
        }
        if (gap == 1) {
            return List.of(Evidence.of(EvidenceType.DATE_CLOSE, EvidenceCategory.PASS)
                    .detail("gap", gap).build());
        }
        if (gap <= 3) {
            return List.of(Evidence.of(EvidenceType.DATE_DRIFT, EvidenceCategory.PASS)
                    .detail("gap", gap).build());
        }
        return List.of(Evidence.of(EvidenceType.DATE_DISTANT, EvidenceCategory.FAIL)
                .detail("gap", gap).build());
    }
}
