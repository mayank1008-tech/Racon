package com.recon.matching.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.RefundLinkage;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.TransactionType;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.OrphanResult;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.SettlementGrouping;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.util.DateUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Step 2.5 — Settlement Grouping. Turns Hop 1's output into the batch-level
 * aggregates Hop 2 works on.
 *
 * <p><b>A settlement batch is a gateway-side fact.</b> Its members are every gateway
 * row the gateway says it paid out under that {@code settlement_id} — which is not
 * the same set as "the rows Hop 1 managed to pair". Two passes are therefore needed:
 * <ol>
 *   <li>every record PAIRED in Hop 1, <b>regardless of its hop1_status</b>: even a
 *       fee-mismatched record still needs its settlement verified, because "did the
 *       gateway charge correctly?" and "did the bank actually pay?" are independent
 *       questions, and skipping the second for records that failed the first would
 *       hide missing money behind a fee error;</li>
 *   <li>every gateway record Hop 1 could <b>not</b> pair (its orphans). The bank
 *       credits the whole batch whether or not our ledger knows about a capture, so
 *       leaving these out would understate {@code expected} by exactly their nets and
 *       report the batch as short-paid money the bank did send. They are tracked as
 *       {@link SettlementGroup#getUnreconciledMembers()} so the batch can never be
 *       called fully verified — the break itself stays Hop 1's to report, as a gateway
 *       orphan, and is not double-counted here.</li>
 * </ol>
 *
 * <p>Hop 1 UNMATCHED results are ledger rows with no gateway counterpart at all, so
 * there is nothing to group and they never enter Hop 2.
 *
 * <p>Pass 2 reads {@link Hop1Report#getOrphans()} rather than the raw gateway pool
 * deliberately: {@link com.recon.matching.hop1.OrphanDetector OrphanDetector} has
 * already dropped terminal FAILED rows (a failed charge is never paid out) and linked
 * refund children (they net inside their parent's group via Check 1b), and claimed
 * records are excluded by definition — so no member can be added twice.
 *
 * <p>Grouping is by {@code settlement_id} into a {@link LinkedHashMap}, giving
 * first-appearance order and hence identical output across runs.
 */
public class SettlementGrouper {

    private static final Logger log = LoggerFactory.getLogger(SettlementGrouper.class);

    /**
     * What a record's {@code settlement_id} field actually tells us. Three outcomes,
     * not two: "awaiting a batch" is a statement by the gateway and gets a
     * time-based verdict, whereas an empty field is a data defect.
     */
    private enum IdKind {
        /** A real batch identifier — bucket the record. */
        BATCH,
        /** A placeholder such as {@code PENDING_SETTLEMENT} — no batch assigned yet. */
        SENTINEL,
        /** Null or blank — the gateway never said which payout this went into. */
        ABSENT
    }

    /**
     * @param hop1Report     the completed Hop 1 run — the source of both the paired
     *                       gateway records and the unreconciled ones (its orphans)
     * @param gatewayLinkage gateway refund linkage (Step 1.6), used for
     *                       {@code refunds_in_batch} / {@code refund_sum_in_batch}
     * @param config         supplies the T+N settlement window for a derived expected
     *                       date, and the sentinel tokens that are not batch ids
     */
    public SettlementGrouping group(Hop1Report hop1Report,
                                    RefundLinkage gatewayLinkage,
                                    ReconConfig config) {

        Map<String, List<CanonicalRecord>> buckets = new LinkedHashMap<>();
        List<CanonicalRecord> unbatched = new ArrayList<>();
        List<CanonicalRecord> ungrouped = new ArrayList<>();

        // Identity-based: two gateway rows can be field-for-field equal and still be
        // distinct records, and CanonicalRecord keeps JVM identity equality.
        Set<CanonicalRecord> unreconciled = Collections.newSetFromMap(new IdentityHashMap<>());

        // --- Pass 1: the records Hop 1 paired. ---
        for (Hop1Result result : hop1Report.getResults()) {
            if (result.getPairing() == null || !result.getPairing().isPaired()) {
                continue; // UNMATCHED in Hop 1 → hop2_status NOT_APPLICABLE, does not enter Hop 2
            }
            file(result.getPairing().getGatewayRecord(), buckets, unbatched, ungrouped, config);
        }

        // --- Pass 2: the records Hop 1 could not pair, but the bank still paid. ---
        for (OrphanResult orphan : hop1Report.getOrphans()) {
            CanonicalRecord gateway = orphan.getGatewayRecord();
            if (gateway == null || isRefundLike(gateway)) {
                // A refund's money leaves the batch rather than adding to it, and that
                // deduction is already Check 1b's job via refund_sum_in_batch. Adding it
                // to expected as well would count the same rupees twice, in opposite
                // directions.
                continue;
            }
            // A batch whose every member is unreconciled is still a real batch the bank
            // paid, so Pass 2 may create a bucket Pass 1 never saw.
            if (file(gateway, buckets, unbatched, ungrouped, config) == IdKind.BATCH) {
                unreconciled.add(gateway);
            }
        }

        List<SettlementGroup> groups = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<CanonicalRecord>> entry : buckets.entrySet()) {
            groups.add(buildGroup(entry.getKey(), entry.getValue(), unreconciled, gatewayLinkage, config));
        }

        log.info("Step 2.5: {} settlement groups covering {} gateway records "
                        + "({} unreconciled in {} groups), {} awaiting a batch, {} ungroupable (no settlement_id)",
                groups.size(), countMembers(groups), unreconciled.size(),
                countGroupsWithUnreconciled(groups), unbatched.size(), ungrouped.size());
        return new SettlementGrouping(groups, unbatched, ungrouped);
    }

    /**
     * Routes one gateway record to its bucket or to one of the two unbucketable
     * lists, and reports which. Shared by both passes so a settlement id can never be
     * classified one way for a paired record and another way for an orphan.
     */
    private IdKind file(CanonicalRecord gateway,
                        Map<String, List<CanonicalRecord>> buckets,
                        List<CanonicalRecord> unbatched,
                        List<CanonicalRecord> ungrouped,
                        ReconConfig config) {
        String settlementId = gateway.getSettlementId();
        IdKind kind = classify(settlementId, config);
        switch (kind) {
            case BATCH -> buckets.computeIfAbsent(settlementId.trim(), k -> new ArrayList<>()).add(gateway);
            case SENTINEL -> unbatched.add(gateway);
            case ABSENT -> ungrouped.add(gateway);
        }
        return kind;
    }

    private static IdKind classify(String settlementId, ReconConfig config) {
        if (settlementId == null || settlementId.isBlank()) {
            return IdKind.ABSENT;
        }
        return config.isSettlementIdSentinel(settlementId) ? IdKind.SENTINEL : IdKind.BATCH;
    }

    /**
     * Refunds and chargebacks are handled by Check 1b's netting path, never by the
     * expected-sum path — see the call site for why counting them twice would be wrong.
     */
    private static boolean isRefundLike(CanonicalRecord gateway) {
        TransactionType type = gateway.getTransactionType();
        return type == TransactionType.REFUND || type == TransactionType.CHARGEBACK;
    }

    private static int countMembers(List<SettlementGroup> groups) {
        int total = 0;
        for (SettlementGroup group : groups) {
            total += group.getRecordCount();
        }
        return total;
    }

    private static int countGroupsWithUnreconciled(List<SettlementGroup> groups) {
        int total = 0;
        for (SettlementGroup group : groups) {
            if (group.hasUnreconciledMembers()) {
                total++;
            }
        }
        return total;
    }

    private SettlementGroup buildGroup(String settlementId,
                                       List<CanonicalRecord> members,
                                       Set<CanonicalRecord> unreconciled,
                                       RefundLinkage gatewayLinkage,
                                       ReconConfig config) {

        // expected_settlement_amount = SUM(gateway.net_amount) over every member,
        // unreconciled ones included. A single missing net amount makes the whole sum
        // unknowable rather than merely smaller — a partial sum would read as a
        // shortfall the gateway never caused.
        Long expectedAmount = 0L;
        for (CanonicalRecord member : members) {
            if (member.getNetAmount() == null) {
                expectedAmount = null;
                break;
            }
            expectedAmount += member.getNetAmount();
        }

        // The members Hop 1 never reconciled, in member order so the reported subset
        // reads in the same sequence as the batch itself.
        List<CanonicalRecord> unreconciledMembers = new ArrayList<>();
        for (CanonicalRecord member : members) {
            if (unreconciled.contains(member)) {
                unreconciledMembers.add(member);
            }
        }

        // refunds_in_batch / refund_sum_in_batch — every refund child linked to a
        // member. TransactionGroup.totalRefundAmountPaise() already computes
        // SUM(abs(child.gross)) and returns null on missing data.
        List<CanonicalRecord> refundsInBatch = new ArrayList<>();
        Long refundSum = 0L;
        for (CanonicalRecord member : members) {
            TransactionGroup txnGroup = (gatewayLinkage == null)
                    ? null
                    : gatewayLinkage.getGroupForCapture(member);
            if (txnGroup == null || !txnGroup.hasRefundChildren()) {
                continue;
            }
            refundsInBatch.addAll(txnGroup.getRefundChildren());
            Long memberRefundSum = txnGroup.totalRefundAmountPaise();
            if (memberRefundSum == null) {
                refundSum = null;
            } else if (refundSum != null) {
                refundSum += memberRefundSum;
            }
        }

        // expected_settlement_date = MAX(settlement_date) if the gateway supplied
        // any, else MAX(transaction_date) + T+N business days.
        LocalDate maxSettlementDate = null;
        LocalDate maxTransactionDate = null;
        for (CanonicalRecord member : members) {
            maxSettlementDate = laterOf(maxSettlementDate, member.getSettlementDate());
            maxTransactionDate = laterOf(maxTransactionDate, member.getTransactionDate());
        }
        LocalDate expectedDate;
        boolean derived;
        if (maxSettlementDate != null) {
            expectedDate = maxSettlementDate;
            derived = false;
        } else {
            expectedDate = DateUtils.addBusinessDays(
                    maxTransactionDate, config.getSettlementWindowBusinessDays());
            derived = (expectedDate != null);
        }

        // The batch UTR, as the gateway states it. Members disagreeing means we do
        // not know which is authoritative, so the group carries none — Check 3 then
        // reports UTR_DATA_UNAVAILABLE instead of asserting a mismatch on a guess.
        String utr = null;
        boolean conflicting = false;
        for (CanonicalRecord member : members) {
            String memberUtr = member.getUtr();
            if (memberUtr == null || memberUtr.isBlank()) {
                continue;
            }
            if (utr == null) {
                utr = memberUtr;
            } else if (!utr.equals(memberUtr)) {
                conflicting = true;
            }
        }
        if (conflicting) {
            utr = null;
        }

        return new SettlementGroup(settlementId, members, unreconciledMembers, refundsInBatch,
                expectedAmount, refundSum, expectedDate, derived, utr, conflicting);
    }

    private static LocalDate laterOf(LocalDate current, LocalDate candidate) {
        if (candidate == null) {
            return current;
        }
        return (current == null || candidate.isAfter(current)) ? candidate : current;
    }
}
