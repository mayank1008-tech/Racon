package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

/**
 * One settlement batch: every gateway record that shares a {@code settlement_id},
 * plus the aggregates Hop 2 matches and validates on (Step 2.5).
 *
 * <p>This — not a single record — is Hop 2's unit of work, because settlement is
 * <b>Many:1</b>: the gateway settles N captures as one bank credit, so no
 * individual gateway row has a bank counterpart to compare against. Only the
 * batch total does.
 *
 * <p><b>Membership is a gateway-side fact, not a Hop 1 outcome.</b> A batch's
 * members are every gateway row the gateway says it paid out under that
 * {@code settlement_id} — including rows Hop 1 could not pair to a ledger record.
 * The bank credits the whole batch regardless of what our ledger knows, so
 * excluding an unreconciled capture would understate {@code expected} by exactly
 * that row's net and report the batch as short-paid money the bank actually sent.
 * Those rows are still listed separately in {@link #getUnreconciledMembers()} so a
 * batch containing them is never claimed as fully verified — the break itself stays
 * Hop 1's to report, as a gateway orphan.
 *
 * <p>Aggregates follow the codebase's never-fabricate rule: if any member is
 * missing the field an aggregate needs, the aggregate is {@code null} rather than
 * a partial sum that would silently understate the expected payout and read as a
 * shortfall.
 *
 * <p>Immutable once built by
 * {@link com.recon.matching.hop2.SettlementGrouper SettlementGrouper}. Like
 * {@link CanonicalRecord} it keeps JVM identity equality on purpose — the
 * assigner's consumed/claimed sets are identity-based.
 */
public class SettlementGroup {

    private final String settlementId;
    private final List<CanonicalRecord> members;
    private final List<CanonicalRecord> unreconciledMembers; // subset of members; Hop 1 paired none of these
    private final List<CanonicalRecord> refundsInBatch;

    private final Long expectedSettlementAmountPaise; // null if any member's netAmount is null
    private final Long refundSumInBatchPaise;         // null if any refund child's amount is null
    private final LocalDate expectedSettlementDate;   // null if no member has any usable date
    private final boolean expectedDateDerived;        // true when derived as MAX(txnDate) + T+N

    private final String utr;                         // null if no member carries one
    private final boolean conflictingUtrs;            // members disagree on the UTR

    public SettlementGroup(String settlementId,
                           List<CanonicalRecord> members,
                           List<CanonicalRecord> unreconciledMembers,
                           List<CanonicalRecord> refundsInBatch,
                           Long expectedSettlementAmountPaise,
                           Long refundSumInBatchPaise,
                           LocalDate expectedSettlementDate,
                           boolean expectedDateDerived,
                           String utr,
                           boolean conflictingUtrs) {
        this.settlementId = settlementId;
        this.members = (members == null) ? List.of() : Collections.unmodifiableList(members);
        this.unreconciledMembers = (unreconciledMembers == null)
                ? List.of()
                : Collections.unmodifiableList(unreconciledMembers);
        this.refundsInBatch = (refundsInBatch == null) ? List.of() : Collections.unmodifiableList(refundsInBatch);
        this.expectedSettlementAmountPaise = expectedSettlementAmountPaise;
        this.refundSumInBatchPaise = refundSumInBatchPaise;
        this.expectedSettlementDate = expectedSettlementDate;
        this.expectedDateDerived = expectedDateDerived;
        this.utr = utr;
        this.conflictingUtrs = conflictingUtrs;
    }

    public String getSettlementId() {
        return settlementId;
    }

    public List<CanonicalRecord> getMembers() {
        return members;
    }

    /**
     * The members Hop 1 could not pair to a ledger record — gateway captures that,
     * as far as our books are concerned, should not exist, yet the bank paid them out
     * as part of this batch. A strict subset of {@link #getMembers()}, so their nets
     * are already inside {@link #getExpectedSettlementAmountPaise()}.
     *
     * <p>Kept as its own list rather than filtered on demand because it is the reason
     * a batch cannot be called fully verified: Check 4 turns a non-empty list into
     * UNAVAILABLE evidence, which caps the group at CLEAN_UNVERIFIED. Empty for a
     * fully reconciled batch, which is the common case.
     */
    public List<CanonicalRecord> getUnreconciledMembers() {
        return unreconciledMembers;
    }

    public int getUnreconciledCount() {
        return unreconciledMembers.size();
    }

    public boolean hasUnreconciledMembers() {
        return !unreconciledMembers.isEmpty();
    }

    public List<CanonicalRecord> getRefundsInBatch() {
        return refundsInBatch;
    }

    /**
     * {@code SUM(member.netAmount)} over <b>every</b> member, unreconciled ones
     * included — what the bank should credit. Null when any member's net amount is
     * absent (see the class note on never-fabricate).
     */
    public Long getExpectedSettlementAmountPaise() {
        return expectedSettlementAmountPaise;
    }

    /**
     * {@code SUM(abs(refund.grossAmount))} across every refund child linked to a
     * member. Drives Check 1b's refund-netting explanation. Null when any linked
     * refund's amount is absent; 0 when there are no refunds.
     */
    public Long getRefundSumInBatchPaise() {
        return refundSumInBatchPaise;
    }

    public int getRecordCount() {
        return members.size();
    }

    /**
     * {@code MAX(member.settlementDate)} when the gateway supplied one, else
     * {@code MAX(member.transactionDate) + settlementWindowBusinessDays}.
     */
    public LocalDate getExpectedSettlementDate() {
        return expectedSettlementDate;
    }

    /**
     * True when {@link #getExpectedSettlementDate()} was computed from transaction
     * dates rather than read from the gateway. Reported in the audit trail so a
     * delay verdict is never mistaken for the gateway's own promise.
     */
    public boolean isExpectedDateDerived() {
        return expectedDateDerived;
    }

    /**
     * The batch's UTR as the gateway states it, used by Attempt 2 and Check 3.
     * Null when no member carries one, or when members disagree.
     */
    public String getUtr() {
        return utr;
    }

    /**
     * True when members carry more than one distinct UTR. The group's
     * {@link #getUtr()} is then null: guessing which one is authoritative would
     * fabricate an identity the sources never agreed on.
     */
    public boolean hasConflictingUtrs() {
        return conflictingUtrs;
    }

    /**
     * The lowest source row number among members — a stable, deterministic
     * tiebreak handle for the assigner.
     */
    public int getFirstMemberRowNumber() {
        int min = Integer.MAX_VALUE;
        for (CanonicalRecord member : members) {
            min = Math.min(min, member.getSourceRowNumber());
        }
        return (min == Integer.MAX_VALUE) ? 0 : min;
    }

    @Override
    public String toString() {
        return "SettlementGroup{" +
                "settlementId=" + settlementId +
                ", records=" + members.size() +
                (unreconciledMembers.isEmpty() ? "" : " (" + unreconciledMembers.size() + " unreconciled)") +
                ", expected=" + expectedSettlementAmountPaise +
                ", expectedDate=" + expectedSettlementDate +
                (expectedDateDerived ? " (derived)" : "") +
                ", refundSum=" + refundSumInBatchPaise +
                ", utr=" + utr +
                '}';
    }
}
