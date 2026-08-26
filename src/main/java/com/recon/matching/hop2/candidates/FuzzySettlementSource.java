package com.recon.matching.hop2.candidates;

import com.recon.config.ReconConfig;
import com.recon.matching.hop2.Hop2CandidateFilter;
import com.recon.matching.hop2.Hop2CandidateSource;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.PairingMethod;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;
import com.recon.preprocess.PoolBuilder;
import com.recon.util.DateUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Attempt 3 (Step 2.6): fuzzy amount + date. FALLBACK ONLY — the generator invokes
 * it exclusively when Attempts 1–2 produced zero candidates for a group.
 *
 * <p>Gate, per spec:
 * {@code |bank.credit − expected_settlement_amount| <= settlement_tolerance} AND
 * {@code |bank.date − expected_settlement_date| <= 3 business days}. The scan is
 * bounded by binary search over {@code bankPool.sortedByDate} so records outside
 * the window are never touched.
 *
 * <p>Score: the <b>same formula as Hop 1's fuzzy source</b>, uniqueness multiplier
 * included, so a rare amount outranks a commonplace one:
 * <pre>
 *   amount_score_raw = (tolerance == 0)
 *       ? (delta == 0 ? 1.0 : 0.0)
 *       : max(0, 1 - delta/tolerance)
 *   uniqueness  = 1 / freq(bank credit amount)
 *   multiplier  = min(uniqueness * 2.0, 1.5)
 *   amount_score= min(amount_score_raw * multiplier, 1.0)
 *   date_score  = {0d:1.0, 1d:0.7, 2d:0.4, 3d:0.2, else:0.0}
 *   candidate   = 0.6*amount_score + 0.4*date_score
 * </pre>
 * Two Hop 2 specifics: {@code freq} counts <b>bank credit lines only</b> (via
 * {@link Hop2CandidateFilter}, since a debit for the same amount says nothing about
 * how unique a settlement is), and {@code date_score} is keyed on <b>business</b>
 * days, matching the business-day window the gate uses.
 */
public class FuzzySettlementSource implements Hop2CandidateSource {

    @Override
    public int priority() {
        return 3;
    }

    @Override
    public boolean isFallback() {
        return true;
    }

    @Override
    public List<SettlementCandidatePair> generateCandidates(SettlementGroup group,
                                                            SourcePool bankPool,
                                                            Hop2CandidateFilter filter,
                                                            ReconConfig config) {
        List<SettlementCandidatePair> candidates = new ArrayList<>();
        Long expectedAmount = group.getExpectedSettlementAmountPaise();
        LocalDate expectedDate = group.getExpectedSettlementDate();
        if (expectedAmount == null || expectedDate == null) {
            return candidates; // nothing to score against — no guessing
        }

        List<CanonicalRecord> sorted = bankPool.getSortedByDate();
        int tolDays = config.getFuzzySettlementDateToleranceBusinessDays();
        LocalDate lower = DateUtils.addBusinessDays(expectedDate, -tolDays);
        LocalDate upper = DateUtils.addBusinessDays(expectedDate, tolDays);

        int from = PoolBuilder.lowerBound(sorted, lower);
        int to = PoolBuilder.upperBound(sorted, upper);

        for (int i = from; i < to; i++) {
            CanonicalRecord bank = sorted.get(i);
            if (!filter.isValidBankCandidate(bank)) {
                continue;
            }
            if (bank.getTransactionDate() == null) {
                continue;
            }
            long amountDelta = Math.abs(bank.getGrossAmount() - expectedAmount);
            if (amountDelta > config.getSettlementTolerancePaise()) {
                continue;
            }
            long dateDelta = DateUtils.absBusinessDaysBetween(bank.getTransactionDate(), expectedDate);
            if (dateDelta > tolDays) {
                continue;
            }

            double score = score(amountDelta, dateDelta, bank.getGrossAmount(), filter, config);
            candidates.add(new SettlementCandidatePair(
                    group, bank, score, PairingMethod.AMOUNT_DATE_FUZZY));
        }
        return candidates;
    }

    private double score(long amountDelta,
                         long dateDeltaBusinessDays,
                         Long bankAmount,
                         Hop2CandidateFilter filter,
                         ReconConfig config) {
        long tolerance = config.getSettlementTolerancePaise();
        double amountScoreRaw = (tolerance == 0)
                ? (amountDelta == 0 ? 1.0 : 0.0)
                : Math.max(0.0, 1.0 - ((double) amountDelta / tolerance));

        int freq = filter.creditFrequencyOf(bankAmount);
        double uniqueness = 1.0 / freq;
        double multiplier = Math.min(uniqueness * 2.0, 1.5);
        double amountScore = Math.min(amountScoreRaw * multiplier, 1.0);

        return (0.6 * amountScore) + (0.4 * dateScore(dateDeltaBusinessDays));
    }

    private double dateScore(long dateDeltaBusinessDays) {
        if (dateDeltaBusinessDays == 0) return 1.0;
        if (dateDeltaBusinessDays == 1) return 0.7;
        if (dateDeltaBusinessDays == 2) return 0.4;
        if (dateDeltaBusinessDays == 3) return 0.2;
        return 0.0;
    }
}
