package com.recon.matching.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.SourcePool;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Stage A orchestrator for Hop 2 (Step 2.6): for one settlement group, runs the
 * Attempts in priority order and applies the fallback rule — Attempt 3 (fuzzy
 * amount + date) only runs when the two identifier-based Attempts produced ZERO
 * candidates.
 *
 * <p>The gating matters: a settlement id found in the narration is proof, a fuzzy
 * amount+date coincidence is a guess. Letting the guess compete with the proof
 * would let a same-amount neighbouring credit outrank the real one on a tiebreak.
 *
 * <p>Depends only on the {@link Hop2CandidateSource} abstraction (Dependency
 * Inversion); the concrete list is injected and sorted by priority once. Mirrors
 * {@link com.recon.matching.hop1.CandidateGenerator}.
 */
public class Hop2CandidateGenerator {

    private final List<Hop2CandidateSource> keySources = new ArrayList<>();
    private final List<Hop2CandidateSource> fallbackSources = new ArrayList<>();

    public Hop2CandidateGenerator(List<Hop2CandidateSource> sources) {
        List<Hop2CandidateSource> ordered = new ArrayList<>(sources);
        ordered.sort(Comparator.comparingInt(Hop2CandidateSource::priority));
        for (Hop2CandidateSource s : ordered) {
            if (s.isFallback()) {
                fallbackSources.add(s);
            } else {
                keySources.add(s);
            }
        }
    }

    /**
     * @return all candidate pairs for this settlement group (possibly empty)
     */
    public List<SettlementCandidatePair> generate(SettlementGroup group,
                                                  SourcePool bankPool,
                                                  Hop2CandidateFilter filter,
                                                  ReconConfig config) {
        List<SettlementCandidatePair> candidates = new ArrayList<>();

        // Attempts 1–2 (identifier-based) always run.
        for (Hop2CandidateSource source : keySources) {
            candidates.addAll(source.generateCandidates(group, bankPool, filter, config));
        }

        // Fallbacks only if the identifier Attempts yielded nothing; and each
        // fallback only runs if all preceding ones yielded nothing.
        if (candidates.isEmpty()) {
            for (Hop2CandidateSource fallback : fallbackSources) {
                List<SettlementCandidatePair> produced =
                        fallback.generateCandidates(group, bankPool, filter, config);
                if (!produced.isEmpty()) {
                    candidates.addAll(produced);
                    break; // stop at the first fallback that yields candidates
                }
            }
        }

        return candidates;
    }
}
