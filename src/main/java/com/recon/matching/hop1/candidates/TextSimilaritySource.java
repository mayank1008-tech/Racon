package com.recon.matching.hop1.candidates;

import com.recon.config.ReconConfig;
import com.recon.matching.hop1.CandidateFilter;
import com.recon.matching.hop1.CandidateSource;
import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.PairingMethod;
import com.recon.util.JaroWinkler;

import java.util.ArrayList;
import java.util.List;

/**
 * Source 5 (Step 2.1 Stage A): description text similarity. LAST-RESORT
 * FALLBACK — the generator invokes it only when Source 4 also produced nothing.
 *
 * <p>For each gateway record surviving the universal pre-filter with amount
 * within tolerance and Jaro-Winkler similarity &gt; 0.8, a candidate is emitted
 * at confidence {@code similarity * 0.4} (deliberately capped low — text is the
 * weakest signal). Only a small subset of records ever reaches here.
 */
public class TextSimilaritySource implements CandidateSource {

    private static final double SIMILARITY_THRESHOLD = 0.8;

    @Override
    public int priority() {
        return 5;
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
        if (ledger.getDescription() == null) {
            return candidates;
        }

        for (CanonicalRecord g : gatewayPool.getRecords()) {
            if (!filter.isValidCandidate(ledger, g)) {
                continue;
            }
            if (!amountWithinTolerance(ledger, g, config)) {
                continue;
            }
            double similarity = JaroWinkler.similarity(ledger.getDescription(), g.getDescription());
            if (similarity > SIMILARITY_THRESHOLD) {
                candidates.add(new CandidatePair(ledger, g, similarity * 0.4, PairingMethod.TEXT_FUZZY));
            }
        }
        return candidates;
    }

    private boolean amountWithinTolerance(CanonicalRecord ledger, CanonicalRecord gateway, ReconConfig config) {
        if (ledger.getGrossAmount() == null || gateway.getGrossAmount() == null) {
            return false;
        }
        long delta = Math.abs(gateway.getGrossAmount() - ledger.getGrossAmount());
        return delta <= config.getAmountTolerancePaise();
    }
}
