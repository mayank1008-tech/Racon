package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.validation.hop1.ValidationCheck;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Check 1 (Step 2.3) — Gross Amount Match. Compares ledger vs gateway gross
 * amount (integer paise). Equal → AMOUNT_EXACT (PASS); different → AMOUNT_MISMATCH
 * (FAIL, with delta). If either side lacks a gross amount, the check cannot run.
 */
@Component
public class AmountCheck implements ValidationCheck {

    @Override
    public int order() {
        return 1;
    }

    @Override
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        Long ledgerGross = ledger.getGrossAmount();
        Long gatewayGross = gateway.getGrossAmount();

        if (ledgerGross == null || gatewayGross == null) {
            return List.of(Evidence.of(EvidenceType.AMOUNT_EXACT, EvidenceCategory.UNAVAILABLE)
                    .detail("reason", "missing gross amount on "
                            + (ledgerGross == null ? "ledger" : "gateway"))
                    .build());
        }

        long delta = gatewayGross - ledgerGross;
        if (Math.abs(delta) <= config.getAmountTolerancePaise()) {
            return List.of(Evidence.of(EvidenceType.AMOUNT_EXACT, EvidenceCategory.PASS)
                    .detail("amount", gatewayGross)
                    .build());
        }

        return List.of(Evidence.of(EvidenceType.AMOUNT_MISMATCH, EvidenceCategory.FAIL)
                .detail("ledger", ledgerGross)
                .detail("gateway", gatewayGross)
                .detail("delta", delta)
                .build());
    }
}
