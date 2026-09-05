package com.recon.validation.hop1.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.enums.TransactionType;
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
 *
 * <p><b>Refunds follow the same five sub-checks under their own two conventions</b>
 * (see {@link #isRefund}), rather than being skipped:
 * <ul>
 *   <li><i>No fresh rate card.</i> MDR and TDS are levied once, on the capture. A
 *       reversal is not a second sale, so the contracted expectation for 2a and 2c is
 *       <b>zero</b> — which also means a gateway that <i>does</i> levy MDR on a
 *       reversal still fails 2a, as it should.</li>
 *   <li><i>Net is an outflow.</i> The settled amount is negative: money leaves. 2d and
 *       2e therefore compare against {@code -(gross - mdr - gst - tds)}.</li>
 * </ul>
 * Applying the capture conventions to a refund made every one of 2a, 2c, 2d and 2e
 * fail on a correct refund row — a contracted MDR and TDS the gateway rightly did not
 * charge, and a sign flip on both net comparisons. Sub-check 2b needed no change: GST
 * is computed on the gateway's <i>actual</i> MDR, so on a fee-free refund it expects
 * zero and passes.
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
        boolean refund = isRefund(gateway);

        evidence.add(checkMdr(gateway, gross, config, refund));
        evidence.add(checkGst(gateway, config));
        evidence.add(checkTds(gateway, gross, config, refund));
        evidence.add(checkNetVsContract(gateway, gross, config, refund));
        evidence.add(checkInternalConsistency(gateway, config, refund));

        return evidence;
    }

    /**
     * Whether this gateway row is a reversal rather than a sale. Drives both refund
     * conventions described in the class javadoc.
     */
    private static boolean isRefund(CanonicalRecord gateway) {
        return gateway.getTransactionType() == TransactionType.REFUND;
    }

    /** 2a — MDR vs contracted rate; zero is the contracted rate on a reversal. */
    private Evidence checkMdr(CanonicalRecord gateway, Long gross, ReconConfig config, boolean refund) {
        if (gateway.getMdrFee() == null || gross == null) {
            return Evidence.of(EvidenceType.MDR_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        long expected = refund ? 0L : FeeMath.computeExpectedMdr(gross, config, gateway.getPaymentMethod());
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

    /** 2c — TDS vs contracted rate on gross; zero is the contracted rate on a reversal. */
    private Evidence checkTds(CanonicalRecord gateway, Long gross, ReconConfig config, boolean refund) {
        if (gateway.getTdsDeducted() == null || gross == null) {
            return Evidence.of(EvidenceType.TDS_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        long expected = refund ? 0L : FeeMath.computeTds(gross, config);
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

    /** 2d — Net vs CONTRACTED expectation, negated for a reversal. Basically config ke rates use kare
     * yaha check karne ke liye.*/
    private Evidence checkNetVsContract(CanonicalRecord gateway, Long gross, ReconConfig config, boolean refund) {
        if (gateway.getNetAmount() == null || gross == null) {
            return Evidence.of(EvidenceType.NET_DATA_UNAVAILABLE, EvidenceCategory.UNAVAILABLE).build();
        }
        long contractedMdr = refund ? 0L : FeeMath.computeExpectedMdr(gross, config, gateway.getPaymentMethod());
        long contractedGst = FeeMath.computeGstOnMdr(contractedMdr, config);
        long contractedTds = refund ? 0L : FeeMath.computeTds(gross, config);
        long contractedMagnitude = gross - contractedMdr - contractedGst - contractedTds;
        long contractedNet = refund ? -contractedMagnitude : contractedMagnitude;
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

    /** 2e — Internal consistency of the gateway's OWN reported numbers, negated for a reversal.
     *  kahi tum madarchod jo rates likh rahe ho uski math mai to chod bhangra nhi hai? */
    private Evidence checkInternalConsistency(CanonicalRecord gateway, ReconConfig config, boolean refund) {
        if (gateway.getGrossAmount() == null
                || gateway.getMdrFee() == null
                || gateway.getNetAmount() == null) {
            return Evidence.of(EvidenceType.INTERNAL_CONSISTENCY_CHECK_SKIPPED, EvidenceCategory.UNAVAILABLE)
                    .build();
        }
        long computedMagnitude = gateway.getGrossAmount()
                - gateway.getMdrFee()
                - (gateway.getGstOnMdr() != null ? gateway.getGstOnMdr() : 0L)
                - (gateway.getTdsDeducted() != null ? gateway.getTdsDeducted() : 0L);
        long computedNet = refund ? -computedMagnitude : computedMagnitude;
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
