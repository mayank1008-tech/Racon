package com.recon.matching.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The UNIVERSAL PRE-FILTER for Hop 2 (Step 2.6). Applied BEFORE scoring, BEFORE
 * candidacy, for EVERY Hop 2 candidate source (Attempts 1–3). It also owns the
 * run's credit-only amount frequency table, so every source computes the
 * uniqueness multiplier from the same numbers.
 *
 * <p><b>The one rule:</b> the bank row must carry a non-zero amount. A settlement is a
 * movement of money, so a row with nothing on it can never be one. This is the single
 * place that definition lives, because "settlement line" would otherwise be re-derived
 * slightly differently in three sources. See {@link #isCreditLine} for why the rule is
 * non-zero rather than positive.
 *
 * <p>Deliberately narrower than Hop 1's
 * {@link com.recon.matching.hop1.CandidateFilter}: settlement groups have no
 * transaction-type pairing and no refund linkage to gate on. There is also no
 * status gate — a group's members can carry different statuses, and the
 * architecture handles a not-yet-paid batch through Step 2.8's time-awareness
 * (PENDING_SETTLEMENT), not by hiding it from matching.
 */
public class Hop2CandidateFilter {

    private final Map<Long, Integer> creditAmountFrequency;

    public Hop2CandidateFilter(Map<Long, Integer> creditAmountFrequency) {
        this.creditAmountFrequency = (creditAmountFrequency == null)
                ? Map.of()
                : Collections.unmodifiableMap(creditAmountFrequency);
    }

    /**
     * Builds a filter whose frequency table counts <b>only credit lines</b> of the
     * given bank pool.
     *
     * <p>{@link SourcePool#getAmountFrequencyMap()} cannot be used for this: it
     * counts every row, debits included, so a ₹150 bank charge would make a ₹150
     * settlement look less unique than it is and depress its fuzzy score.
     */
    public static Hop2CandidateFilter forBankPool(SourcePool bankPool) {
        Map<Long, Integer> freq = new LinkedHashMap<>();
        if (bankPool != null) {
            for (CanonicalRecord record : bankPool.getRecords()) {
                if (isCreditLine(record)) {
                    freq.merge(record.getGrossAmount(), 1, Integer::sum);
                }
            }
        }
        return new Hop2CandidateFilter(freq);
    }

    /**
     * Whether a bank row is a settlement line at all. The single definition for all of
     * Hop 2 (Steps 2.6 and 2.9).
     *
     * <p>Non-zero, not positive. A batch that nets refunds against captures can settle
     * <i>negative</i> — the payout owed runs the other way — and the bank posts it in the
     * credit column as a negative figure. Requiring {@code > 0} silently hid every such
     * line from matching, so those batches were reported {@code SETTLEMENT_MISSING} for
     * money sitting in the statement, and their members inherited the exception.
     *
     * <p>The sign is not thrown away, it is deferred: {@code SettlementSumCheck} compares
     * the group's signed {@code SUM(net_amount)} against this signed amount, so a
     * net-positive batch still cannot reconcile against a negative line.
     *
     * <p>A row whose amount is <i>absent</i> is rejected, and so is an exact zero: with
     * neither is there anything to verify a settlement sum against. "Null means absent",
     * not zero.
     */
    public static boolean isCreditLine(CanonicalRecord bankRecord) {
        return bankRecord != null
                && bankRecord.getGrossAmount() != null
                && bankRecord.getGrossAmount() != 0L;
    }

    /**
     * The universal pre-filter gate every source must call before proposing a
     * candidate.
     */
    public boolean isValidBankCandidate(CanonicalRecord bankCandidate) {
        return isCreditLine(bankCandidate);
    }

    /**
     * How many bank <b>credit</b> lines in this run carry exactly this amount.
     * Never returns less than 1, so {@code 1/freq} is always a usable uniqueness
     * value.
     */
    public int creditFrequencyOf(Long amountPaise) {
        if (amountPaise == null) {
            return 1;
        }
        return Math.max(1, creditAmountFrequency.getOrDefault(amountPaise, 1));
    }

    /**
     * Every bank credit line in the pool, in source order. Used by Step 2.9 to find
     * the ones no group claimed.
     */
    public static List<CanonicalRecord> creditLinesOf(SourcePool bankPool) {
        if (bankPool == null) {
            return List.of();
        }
        return bankPool.getRecords().stream().filter(Hop2CandidateFilter::isCreditLine).toList();
    }
}
