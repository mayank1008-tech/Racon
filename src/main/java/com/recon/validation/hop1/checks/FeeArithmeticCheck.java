package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.validation.hop1.FeeMath;
import com.recon.validation.hop1.ValidationCheck;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Check 2 (Step 2.3) — Fee Arithmetic Validation with 5 sub-checks:
 * <ul>
 *   <li>2a MDR vs contracted rate (over/undercharge).</li>
 *   <li>2b GST on the gateway's ACTUAL MDR.</li>
 *   <li>2c TDS vs contracted rate on gross.</li>
 *   <li>2d Net vs CONTRACTED expectation (gross − contractedMdr − contractedGst − contractedTds).</li>
 *   <li>2e Internal consistency of the gateway's OWN reported numbers.</li>
 * </ul>
 * Each sub-check independently emits PASS/FAIL/UNAVAILABLE. All arithmetic is
 * integer paise via {@link FeeMath}.
 */
@Component
public class FeeArithmeticCheck implements ValidationCheck {

    @Override
    public int order() {
        return 2;
    }

    @Override
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        List<Evidence> evidence = new ArrayList<>();
        Long gross = gateway.getGrossAmount();

        evidence.add(checkMdr(gateway, gross, config));
        evidence.add(checkGst(gateway, config));
        evidence.add(checkTds(gateway, gross, config));
        evidence.add(checkNetVsContract(gateway, gross, config));
        evidence.add(checkInternalConsistency(gateway, config));

        return evidence;
    }

    /** 2a — MDR vs contracted rate. */
    private Evidence checkMdr(CanonicalRecord gateway, Long gross, ReconConfig config) {
        if (gateway.getMdrFee() == null || gross == null) {
            return Evidence.of(EvidenceType.MDR_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        long expected = FeeMath.computeExpectedMdr(gross, config, gateway.getPaymentMethod());
        long actual = gateway.getMdrFee();
        if (FeeMath.withinFeeTolerance(actual, expected, config)) {
            return Evidence.of(EvidenceType.MDR_VALID, EvidenceCategory.PASS)
                    .detail("expected", expected).detail("actual", actual).build();
        }
        EvidenceType type = actual > expected ? EvidenceType.MDR_OVERCHARGE : EvidenceType.MDR_UNDERCHARGE;
        return Evidence.of(type, EvidenceCategory.FAIL)
                .detail("expected", expected)
                .detail("actual", actual)
                .detail("delta", actual - expected)
                .build();
    }

    /** 2b — GST on the gateway's ACTUAL MDR. */
    private Evidence checkGst(CanonicalRecord gateway, ReconConfig config) {
        if (gateway.getGstOnMdr() == null) {
            return Evidence.of(EvidenceType.GST_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        if (gateway.getMdrFee() == null) {
            // Can't compute expected GST without the actual MDR it is charged on.
            return Evidence.of(EvidenceType.GST_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE)
                    .detail("reason", "MDR fee absent; cannot derive expected GST").build();
        }
        long expected = FeeMath.computeGstOnMdr(gateway.getMdrFee(), config);
        long actual = gateway.getGstOnMdr();
        if (FeeMath.withinFeeTolerance(actual, expected, config)) {
            return Evidence.of(EvidenceType.GST_VALID, EvidenceCategory.PASS)
                    .detail("expected", expected).detail("actual", actual).build();
        }
        return Evidence.of(EvidenceType.GST_MISMATCH, EvidenceCategory.FAIL)
                .detail("expected", expected)
                .detail("actual", actual)
                .detail("delta", actual - expected)
                .build();
    }

    /** 2c — TDS vs contracted rate on gross. */
    private Evidence checkTds(CanonicalRecord gateway, Long gross, ReconConfig config) {
        if (gateway.getTdsDeducted() == null || gross == null) {
            return Evidence.of(EvidenceType.TDS_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        long expected = FeeMath.computeTds(gross, config);
        long actual = gateway.getTdsDeducted();
        if (FeeMath.withinFeeTolerance(actual, expected, config)) {
            return Evidence.of(EvidenceType.TDS_VALID, EvidenceCategory.PASS)
                    .detail("expected", expected).detail("actual", actual).build();
        }
        return Evidence.of(EvidenceType.TDS_MISMATCH, EvidenceCategory.FAIL)
                .detail("expected", expected)
                .detail("actual", actual)
                .detail("delta", actual - expected)
                .detail("section", config.getTdsSection())
                .build();
    }

    /** 2d — Net vs CONTRACTED expectation. */
    private Evidence checkNetVsContract(CanonicalRecord gateway, Long gross, ReconConfig config) {
        if (gateway.getNetAmount() == null || gross == null) {
            return Evidence.of(EvidenceType.NET_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        long contractedMdr = FeeMath.computeExpectedMdr(gross, config, gateway.getPaymentMethod());
        long contractedGst = FeeMath.computeGstOnMdr(contractedMdr, config);
        long contractedTds = FeeMath.computeTds(gross, config);
        long contractedNet = gross - contractedMdr - contractedGst - contractedTds;
        long actual = gateway.getNetAmount();
        if (FeeMath.withinFeeTolerance(actual, contractedNet, config)) {
            return Evidence.of(EvidenceType.NET_VS_CONTRACT_VALID, EvidenceCategory.PASS)
                    .detail("expected", contractedNet).detail("actual", actual).build();
        }
        return Evidence.of(EvidenceType.NET_VS_CONTRACT_MISMATCH, EvidenceCategory.FAIL)
                .detail("expected", contractedNet)
                .detail("actual", actual)
                .detail("delta", actual - contractedNet)
                .build();
    }

    /** 2e — Internal consistency of the gateway's OWN reported numbers. */
    private Evidence checkInternalConsistency(CanonicalRecord gateway, ReconConfig config) {
        if (gateway.getGrossAmount() == null
                || gateway.getMdrFee() == null
                || gateway.getNetAmount() == null) {
            return Evidence.of(EvidenceType.INTERNAL_CONSISTENCY_CHECK_SKIPPED, EvidenceCategory.UNAVAILABLE)
                    .build();
        }
        long computedNet = gateway.getGrossAmount()
                - gateway.getMdrFee()
                - (gateway.getGstOnMdr() != null ? gateway.getGstOnMdr() : 0L)
                - (gateway.getTdsDeducted() != null ? gateway.getTdsDeducted() : 0L);
        long reported = gateway.getNetAmount();
        if (FeeMath.withinFeeTolerance(computedNet, reported, config)) {
            return Evidence.of(EvidenceType.FEE_INTERNALLY_CONSISTENT, EvidenceCategory.PASS)
                    .detail("computed", computedNet).detail("reported", reported).build();
        }
        return Evidence.of(EvidenceType.FEE_INTERNALLY_INCONSISTENT, EvidenceCategory.FAIL)
                .detail("computed", computedNet)
                .detail("reported", reported)
                .detail("delta", reported - computedNet)
                .build();
    }
}
