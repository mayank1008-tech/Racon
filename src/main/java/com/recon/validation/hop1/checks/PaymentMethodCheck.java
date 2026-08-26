package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.enums.PaymentMethod;
import com.recon.validation.hop1.ValidationCheck;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Check 5 (Step 2.3) — Payment Method Consistency. Both present and equal →
 * PAYMENT_METHOD_MATCH (PASS); both present and differ → PAYMENT_METHOD_MISMATCH
 * (FAIL); either absent → PAYMENT_METHOD_DATA_UNAVAILABLE (UNAVAILABLE).
 */
@Component
public class PaymentMethodCheck implements ValidationCheck {

    @Override
    public int order() {
        return 5;
    }

    @Override
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        PaymentMethod ledgerMethod = ledger.getPaymentMethod();
        PaymentMethod gatewayMethod = gateway.getPaymentMethod();

        if (ledgerMethod == null || gatewayMethod == null) {
            return List.of(Evidence.of(EvidenceType.PAYMENT_METHOD_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE)
                    .build());
        }
        if (ledgerMethod == gatewayMethod) {
            return List.of(Evidence.of(EvidenceType.PAYMENT_METHOD_MATCH, EvidenceCategory.PASS)
                    .detail("method", ledgerMethod).build());
        }
        return List.of(Evidence.of(EvidenceType.PAYMENT_METHOD_MISMATCH, EvidenceCategory.FAIL)
                .detail("ledger", ledgerMethod)
                .detail("gateway", gatewayMethod)
                .build());
    }
}
