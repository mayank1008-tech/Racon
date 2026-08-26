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
 * CHECK 4 (Step 2.7) — Batch Completeness.
 *
 * <p>Asks a question the money checks cannot: <b>do we actually know what every row in
 * this batch was?</b> Step 2.5 puts every gateway record carrying the batch's
 * {@code settlement_id} into the group, including captures Hop 1 could not pair to a
 * ledger row — it has to, because the bank credits the whole batch regardless of what
 * our ledger knows, and omitting one would understate {@code expected} by its net and
 * report the batch as short-paid money the bank did send.
 *
 * <p>That correction comes at a price this check makes explicit. When an unreconciled
 * capture is a member, the batch total ties to the bank only because we trusted the
 * gateway's own figure for a row nothing else corroborates. Check 1 can then say
 * "expected equals credited" while resting part of that sum on a single-sourced
 * number.
 *
 * <p>So the evidence is {@link EvidenceCategory#UNAVAILABLE}, not FAIL:
 * <ul>
 *   <li>Nothing is provably wrong — the sum may well be right, and usually is.</li>
 *   <li>The break itself is <b>Hop 1's to report</b>, as a gateway orphan
 *       ({@code MISSING_IN_LEDGER}). Failing here would report the same missing ledger
 *       row a second time, as a settlement mismatch it did not cause.</li>
 *   <li>Under the three-tier honesty model an UNAVAILABLE caps the group at
 *       {@code CLEAN_UNVERIFIED} — "we could not fully verify this" — which is exactly
 *       true, and it sits below every FAIL branch in Step 2.8 so it can never mask a
 *       genuine mismatch.</li>
 * </ul>
 *
 * <p>A fully reconciled batch emits {@code SETTLEMENT_BATCH_FULLY_RECONCILED} (PASS) so
 * the distinction is positively recorded rather than inferred from an absence.
 */
public class SettlementCompletenessCheck implements Hop2ValidationCheck {

    /**
     * How many member payment ids to name in the evidence. A batch can contain many
     * unreconciled captures and Hop 1 already lists every one of them, so the details
     * map carries a sample plus the true count rather than an unbounded list.
     */
    private static final int SAMPLE_LIMIT = 5;

    @Override
    public int order() {
        return 4;
    }

    @Override
    public List<Evidence> validate(SettlementGroup group, CanonicalRecord bank, ReconConfig config) {
        List<Evidence> evidence = new ArrayList<>();

        if (!group.hasUnreconciledMembers()) {
            evidence.add(Evidence.of(EvidenceType.SETTLEMENT_BATCH_FULLY_RECONCILED,
                            EvidenceCategory.PASS)
                    .detail("record_count", group.getRecordCount())
                    .build());
            return evidence;
        }

        List<CanonicalRecord> unreconciled = group.getUnreconciledMembers();

        // A single missing net makes the subtotal unknowable rather than merely
        // smaller — the same rule Step 2.5 applies to the batch total, for the same
        // reason: a partial sum would read as a precise figure it is not.
        Long unreconciledAmount = 0L;
        for (CanonicalRecord member : unreconciled) {
            if (member.getNetAmount() == null) {
                unreconciledAmount = null;
                break;
            }
            unreconciledAmount += member.getNetAmount();
        }

        List<String> sample = new ArrayList<>();
        for (CanonicalRecord member : unreconciled) {
            if (sample.size() == SAMPLE_LIMIT) {
                break;
            }
            String paymentId = member.getPaymentId();
            sample.add((paymentId == null || paymentId.isBlank()) ? "(no payment_id)" : paymentId);
        }

        Evidence.Builder builder = Evidence.of(EvidenceType.SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES,
                        EvidenceCategory.UNAVAILABLE)
                .detail("reason", "the batch total includes captures Hop 1 could not pair to a "
                        + "ledger record, so part of it rests on the gateway's figure alone")
                .detail("unreconciled_count", unreconciled.size())
                .detail("record_count", group.getRecordCount())
                .detail("unreconciled_amount", unreconciledAmount)
                .detail("payment_ids", String.join(", ", sample));
        if (unreconciled.size() > sample.size()) {
            builder.detail("payment_ids_omitted", unreconciled.size() - sample.size());
        }
        evidence.add(builder.build());
        return evidence;
    }
}
