package com.recon.matching.hop1;

import com.recon.config.ReconConfig;
import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Stage A orchestrator (Step 2.1): for one ledger record, runs the candidate
 * sources in priority order and applies the fallback rule — the fallback
 * sources (4 fuzzy, 5 text) only run when all non-fallback (key) sources
 * produced ZERO candidates, and source 5 only runs if source 4 also produced
 * nothing.
 *
 * <p>Depends only on the {@link CandidateSource} abstraction (Dependency
 * Inversion); the concrete list is injected and sorted by priority once.
 */
public class CandidateGenerator {

    private final List<CandidateSource> keySources = new ArrayList<>();
    private final List<CandidateSource> fallbackSources = new ArrayList<>();

    public CandidateGenerator(List<CandidateSource> sources) {
        List<CandidateSource> ordered = new ArrayList<>(sources);
        ordered.sort(Comparator.comparingInt(CandidateSource::priority));
        for (CandidateSource s : ordered) {
            if (s.isFallback()) {
                fallbackSources.add(s);
            } else {
                keySources.add(s);
            }
        }
    }

    /**
     * @return all candidate pairs for this ledger record (possibly empty).
     */
    public List<CandidatePair> generate(CanonicalRecord ledger,
                                        SourcePool gatewayPool,
                                        CandidateFilter filter,
                                        ReconConfig config) {
        List<CandidatePair> candidates = new ArrayList<>();

        // Key sources (1–3) always run.
        for (CandidateSource source : keySources) {
            candidates.addAll(source.generateCandidates(ledger, gatewayPool, filter, config));
        }

        // Fallbacks only if key sources yielded nothing; and each fallback only
        // runs if all preceding sources (key + earlier fallbacks) yielded nothing.
        if (candidates.isEmpty()) {
            for (CandidateSource fallback : fallbackSources) {
                List<CandidatePair> produced =
                        fallback.generateCandidates(ledger, gatewayPool, filter, config);
                if (!produced.isEmpty()) {
                    candidates.addAll(produced);
                    break; // stop at the first fallback that yields candidates
                }
            }
        }

        return candidates;
    }
}
