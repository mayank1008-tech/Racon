package com.recon.validation.hop2.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.hop2.SettlementGroup;
import com.recon.util.DateUtils;
import com.recon.validation.hop2.Hop2ValidationCheck;

import java.util.ArrayList;
import java.util.List;

/**
 * CHECK 2 (Step 2.7) — Date Check: was the bank credit within the expected
 * settlement window?
 *
 * <p>Measured in <b>business</b> days, because a settlement window is a banking
 * window: a Friday capture settling on Tuesday is on time at T+2, and counting the
 * weekend would report it as two days late. See
 * {@link DateUtils#businessDaysBetween(java.time.LocalDate, java.time.LocalDate)}.
 *
 * <ul>
 *   <li>on or before the expected date → {@code SETTLEMENT_DATE_VALID} (PASS)</li>
 *   <li>late but within {@code settlementSlightDelayBusinessDays} →
 *       {@code SETTLEMENT_SLIGHTLY_DELAYED(days)} (PASS — the money arrived; the
 *       delay is worth a note, not an exception)</li>
 *   <li>later still → {@code SETTLEMENT_SIGNIFICANTLY_DELAYED(days)} (FAIL)</li>
 * </ul>
 *
 * <p>A credit arriving <i>early</i> is a PASS. It is not a discrepancy: the money is
 * there, in full, ahead of the promise.
 */
public class SettlementDateCheck implements Hop2ValidationCheck {

    @Override
    public int order() {
        return 2;
    }

    @Override
    public List<Evidence> validate(SettlementGroup group, CanonicalRecord bank, ReconConfig config) {
        List<Evidence> evidence = new ArrayList<>();

        if (group.getExpectedSettlementDate() == null || bank.getTransactionDate() == null) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_DATE_DATA_UNAVAILABLE,
                            EvidenceCategory.UNAVAILABLE)
                    .detail("reason", group.getExpectedSettlementDate() == null
                            ? "no expected settlement date could be established for the batch"
                            : "bank row has no date")
                    .build());
            return evidence;
        }

        long daysLate = DateUtils.businessDaysBetween(
                group.getExpectedSettlementDate(), bank.getTransactionDate());

        if (daysLate <= 0L) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_DATE_VALID, EvidenceCategory.PASS)
                    .detail("expected_settlement_date", group.getExpectedSettlementDate())
                    .detail("bank_date", bank.getTransactionDate())
                    .detail("expected_date_derived", group.isExpectedDateDerived())
                    .build());
            return evidence;
        }

        if (daysLate <= config.getSettlementSlightDelayBusinessDays()) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SLIGHTLY_DELAYED, EvidenceCategory.PASS)
                    .detail("expected_settlement_date", group.getExpectedSettlementDate())
                    .detail("bank_date", bank.getTransactionDate())
                    .detail("business_days_late", daysLate)
                    .detail("expected_date_derived", group.isExpectedDateDerived())
                    .build());
            return evidence;
        }

        evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SIGNIFICANTLY_DELAYED, EvidenceCategory.FAIL)
                .detail("expected_settlement_date", group.getExpectedSettlementDate())
                .detail("bank_date", bank.getTransactionDate())
                .detail("business_days_late", daysLate)
                .detail("threshold", config.getSettlementSlightDelayBusinessDays())
                .detail("expected_date_derived", group.isExpectedDateDerived())
                .build());
        return evidence;
    }
}
