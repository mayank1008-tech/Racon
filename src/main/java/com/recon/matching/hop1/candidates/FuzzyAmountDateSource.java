package com.recon.matching.hop1.candidates;

import com.recon.config.ReconConfig;
import com.recon.matching.hop1.CandidateFilter;
import com.recon.matching.hop1.CandidateSource;
import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.PairingMethod;
import com.recon.preprocess.PoolBuilder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Source 4 (Step 2.1 Stage A): fuzzy amount + date matching. FALLBACK ONLY — the
 * generator invokes it exclusively when Sources 1–3 produced zero candidates for
 * a ledger record.
 *
 * <p>Scan is bounded to the date window [txnDate − dateTol, txnDate + dateTol]
 * via binary search over {@code gatewayPool.sortedByDate}. The uniqueness
 * multiplier rewards rare amounts and penalizes common ones, exactly per spec:
 * <pre>
 *   amount_score_raw = (amountTol == 0)
 *       ? (delta == 0 ? 1.0 : 0.0)
 *       : max(0, 1 - delta/amountTol)
 *   uniqueness  = 1 / freq(gatewayAmount)
 *   multiplier  = min(uniqueness * 2.0, 1.5)
 *   amount_score= min(amount_score_raw * multiplier, 1.0)
 *   date_score  = {0d:1.0, 1d:0.7, 2d:0.4, 3d:0.2, else:0.0}
 *   candidate   = 0.6*amount_score + 0.4*date_score
 * </pre>
 */
public class FuzzyAmountDateSource implements CandidateSource {

    @Override
    public int priority() {
        return 4;
    }

    @Override
    public boolean isFallback() {
        return true;
    }

    @Override
    public List<CandidatePair> generateCandidates(CanonicalRecord ledger,
                                                  SourcePool gatewayPool,
                                                  CandidateFilter filter,
                                                  ReconConfig config) {
        List<CandidatePair> candidates = new ArrayList<>();
        if (ledger.getGrossAmount() == null || ledger.getTransactionDate() == null) {
            return candidates;
        }

        List<CanonicalRecord> sorted = gatewayPool.getSortedByDate();
        int tol = config.getDateToleranceDays();
        LocalDate lower = ledger.getTransactionDate().minusDays(tol);
        LocalDate upper = ledger.getTransactionDate().plusDays(tol);

        int from = PoolBuilder.lowerBound(sorted, lower);
        int to = PoolBuilder.upperBound(sorted, upper);

        for (int i = from; i < to; i++) {
            CanonicalRecord g = sorted.get(i);
            if (!filter.isValidCandidate(ledger, g)) {
                continue;
            }
            if (g.getGrossAmount() == null || g.getTransactionDate() == null) {
                continue;
            }
            long amountDelta = Math.abs(g.getGrossAmount() - ledger.getGrossAmount());
            if (amountDelta > config.getAmountTolerancePaise()) {
                continue;
            }

            double score = score(ledger, g, amountDelta, gatewayPool, config);
            candidates.add(new CandidatePair(ledger, g, score, PairingMethod.AMOUNT_DATE_FUZZY));
        }
        return candidates;
    }

    private double score(CanonicalRecord ledger,
                         CanonicalRecord gateway,
                         long amountDelta,
                         SourcePool gatewayPool,
                         ReconConfig config) {
        long amountTol = config.getAmountTolerancePaise();
        double amountScoreRaw = (amountTol == 0)
                ? (amountDelta == 0 ? 1.0 : 0.0)
                : Math.max(0.0, 1.0 - ((double) amountDelta / amountTol));

        int freq = gatewayPool.getAmountFrequencyMap().getOrDefault(gateway.getGrossAmount(), 1);
        double uniqueness = 1.0 / freq;
        double multiplier = Math.min(uniqueness * 2.0, 1.5);
        double amountScore = Math.min(amountScoreRaw * multiplier, 1.0);

        long dateDelta = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(
                gateway.getTransactionDate(), ledger.getTransactionDate()));
        double dateScore = dateScore(dateDelta);

        return (0.6 * amountScore) + (0.4 * dateScore);
    }

    private double dateScore(long dateDeltaDays) {
        if (dateDeltaDays == 0) return 1.0;
        if (dateDeltaDays == 1) return 0.7;
        if (dateDeltaDays == 2) return 0.4;
        if (dateDeltaDays == 3) return 0.2;
        return 0.0;
    }
}
