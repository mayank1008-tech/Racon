package com.recon.matching.hop1;

import com.recon.config.ReconConfig;
import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;

import java.util.List;

/**
 * Strategy for generating candidate gateway pairings for a single ledger record
 * (Step 2.1 Stage A). Implementations are tried in {@link #priority()} order.
 *
 * <p>Open/Closed + Dependency Inversion: {@code CandidateGenerator} depends only
 * on this interface, so new candidate sources are added without modifying the
 * orchestrator.
 */
public interface CandidateSource {

    /**
     * Generate zero or more candidate pairs for the given ledger record. The
     * universal pre-filter MUST be applied to every gateway record considered.
     */
    List<CandidatePair> generateCandidates(CanonicalRecord ledgerRecord,
                                           SourcePool gatewayPool,
                                           CandidateFilter filter,
                                           ReconConfig config);

    /**
     * Lower value = tried first. Key sources (1–3) precede fuzzy (4) and text (5).
     */
    int priority();

    /**
     * Whether this source only runs as a fallback (i.e. only when higher-priority
     * key sources produced zero candidates). Sources 4 and 5 return true.
     */
    default boolean isFallback() {
        return false;
    }
}
