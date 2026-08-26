package com.recon.validation.hop2.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.hop2.SettlementGroup;
import com.recon.validation.hop2.Hop2ValidationCheck;

import java.util.ArrayList;
import java.util.List;

/**
 * CHECK 1 + CHECK 1b (Step 2.7) — Settlement Sum Match and Refund Netting.
 *
 * <p>Compares the group's {@code expected_settlement_amount} (=
 * {@code SUM(gateway.net_amount)}) against the bank credit:
 * <pre>
 *   delta = expected_settlement_amount - bank.credit_amount
 * </pre>
 * <ul>
 *   <li>{@code delta == 0} → {@code SETTLEMENT_SUM_EXACT} (PASS)</li>
 *   <li>{@code |delta| <= tolerance} → {@code SETTLEMENT_SUM_CLOSE(delta)} (PASS)</li>
 *   <li>otherwise → Check 1b runs <b>before</b> anything is flagged</li>
 * </ul>
 *
 * <p><b>Check 1b — refund netting.</b> A gateway commonly nets refunds out of the
 * payout, so the bank credit is legitimately smaller than the sum of the captures.
 * If the shortfall equals {@code refund_sum_in_batch} within tolerance, that is
 * {@code SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS} — a <b>PASS</b>, explicitly not an
 * exception. Flagging it would generate a false shortfall on every batch containing
 * a refund, which is most of them.
 *
 * <p>If refunds explain only part of the gap, both
 * {@code SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS} and {@code SETTLEMENT_SUM_MISMATCH}
 * are emitted (the spec emits both), carrying the remaining unexplained amount.
 *
 * <p>Checks 1 and 1b live in one class on purpose: 1b <i>is</i> the else-branch of 1
 * and needs the same {@code delta}. Splitting them would compute the same delta in
 * two places with two chances to drift.
 *
 * <p>Per the spec's closing note, no attempt is made to guess which individual row
 * inside the batch caused an unexplained delta. The batch is flagged at group level
 * with the aggregate delta reported — attributing it to a row would be a fabricated
 * accusation against a specific transaction.
 */
public class SettlementSumCheck implements Hop2ValidationCheck {

    @Override
    public int order() {
        return 1;
    }

    @Override
    public List<Evidence> validate(SettlementGroup group, CanonicalRecord bank, ReconConfig config) {
        List<Evidence> evidence = new ArrayList<>();

        Long expected = group.getExpectedSettlementAmountPaise();
        Long credited = bank.getGrossAmount();
        if (expected == null || credited == null) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_DATA_UNAVAILABLE,
                            EvidenceCategory.UNAVAILABLE)
                    .detail("reason", expected == null
                            ? "at least one gateway record in the batch has no net_amount"
                            : "bank row has no credit amount")
                    .detail("record_count", group.getRecordCount())
                    .build());
            return evidence;
        }

        long delta = expected - credited;
        long tolerance = config.getSettlementTolerancePaise();

        if (delta == 0L) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_EXACT, EvidenceCategory.PASS)
                    .detail("expected", expected)
                    .detail("actual", credited)
                    .detail("record_count", group.getRecordCount())
                    .build());
            return evidence;
        }

        if (Math.abs(delta) <= tolerance) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_CLOSE, EvidenceCategory.PASS)
                    .detail("expected", expected)
                    .detail("actual", credited)
                    .detail("delta", delta)
                    .detail("tolerance", tolerance)
                    .build());
            return evidence;
        }

        // --- CHECK 1b — the delta exceeds tolerance; can refunds explain it? ---
        Long refundSum = group.getRefundSumInBatchPaise();

        // Netting only ever makes the payout SMALLER than the captures. A bank that
        // credited MORE than expected (delta < 0) cannot be explained by refunds at
        // all, so Check 1b is skipped rather than run into a nonsensical
        // "partially explained" verdict with a negative remainder.
        if (delta < 0L) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_MISMATCH, EvidenceCategory.FAIL)
                    .detail("expected", expected)
                    .detail("actual", credited)
                    .detail("delta", delta)
                    .detail("note", "bank credited more than the batch total; refund netting does not apply")
                    .build());
            return evidence;
        }

        if (refundSum == null) {
            // Refunds exist in the batch but at least one has no amount, so we
            // cannot tell whether they explain the gap. Reporting a mismatch here
            // would accuse the batch on evidence we do not have.
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_DATA_UNAVAILABLE,
                            EvidenceCategory.UNAVAILABLE)
                    .detail("reason", "delta exceeds tolerance but a linked refund has no amount, "
                            + "so refund netting cannot be evaluated")
                    .detail("expected", expected)
                    .detail("actual", credited)
                    .detail("delta", delta)
                    .build());
            return evidence;
        }

        if (refundSum > 0L && Math.abs(delta - refundSum) <= tolerance) {
            // Fully explained: refunds were netted out of the payout. NOT an exception.
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS,
                            EvidenceCategory.PASS)
                    .detail("expected", expected)
                    .detail("actual", credited)
                    .detail("delta", delta)
                    .detail("refund_sum_in_batch", refundSum)
                    .detail("refund_count", group.getRefundsInBatch().size())
                    .build());
            return evidence;
        }

        if (refundSum > 0L) {
            // Partially explained — the remainder is still a genuine mismatch.
            long remaining = delta - refundSum;
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS,
                            EvidenceCategory.FAIL)
                    .detail("delta", delta)
                    .detail("refund_sum_in_batch", refundSum)
                    .detail("remaining_unexplained", remaining)
                    .detail("refund_count", group.getRefundsInBatch().size())
                    .build());
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_MISMATCH, EvidenceCategory.FAIL)
                    .detail("expected", expected)
                    .detail("actual", credited)
                    .detail("delta", delta)
                    .detail("remaining_unexplained", remaining)
                    .build());
            return evidence;
        }

        // No refunds in the batch, or they bear no relation to the delta — a genuine
        // unexplained shortfall (or overpayment, if delta is negative).
        evidence.add(Evidence.of(EvidenceType.SETTLEMENT_SUM_MISMATCH, EvidenceCategory.FAIL)
                .detail("expected", expected)
                .detail("actual", credited)
                .detail("delta", delta)
                .detail("record_count", group.getRecordCount())
                .build());
        return evidence;
    }
}
