package com.recon.matching.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.SourcePool;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;

import java.util.List;

/**
 * Strategy interface for Hop 2 Stage A candidate generation (Step 2.6). Each
 * implementation is one of the architecture's three Attempts.
 *
 * <p>The Hop 2 analogue of
 * {@link com.recon.matching.hop1.CandidateSource CandidateSource}, differing only
 * in that the left side is a {@link SettlementGroup} rather than a single record.
 */
public interface Hop2CandidateSource {

    /**
     * Lower runs first. 1 = settlement-ID narration, 2 = UTR, 3 = fuzzy.
     */
    int priority();

    /**
     * True when this source may only run if all higher-priority sources produced
     * zero candidates (Attempt 3 only).
     */
    default boolean isFallback() {
        return false;
    }

    /**
     * @param group    the settlement batch looking for its bank credit
     * @param bankPool the BANK_STATEMENT pool (already validated + indexed)
     * @param filter   the universal pre-filter — must be consulted before every
     *                 proposed candidate
     * @return candidates for this group, possibly empty. Never null.
     */
    List<SettlementCandidatePair> generateCandidates(SettlementGroup group,
                                                     SourcePool bankPool,
                                                     Hop2CandidateFilter filter,
                                                     ReconConfig config);
}
