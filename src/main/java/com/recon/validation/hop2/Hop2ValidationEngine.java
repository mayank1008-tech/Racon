package com.recon.validation.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.hop2.SettlementGroup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Orchestrates all {@link Hop2ValidationCheck}s for a single paired (settlement
 * group, bank credit) pair (Step 2.7 — "run ALL checks"). Every check runs
 * regardless of the others' outcomes; their evidence is concatenated in a
 * deterministic check order.
 *
 * <p>Dependency Inversion: depends only on the {@link Hop2ValidationCheck}
 * abstraction; checks are injected and ordered once by
 * {@link Hop2ValidationCheck#order()}. Mirrors
 * {@link com.recon.validation.hop1.ValidationEngine}.
 */
public class Hop2ValidationEngine {

    private final List<Hop2ValidationCheck> checks;

    public Hop2ValidationEngine(List<Hop2ValidationCheck> checks) {
        List<Hop2ValidationCheck> ordered = new ArrayList<>(checks);
        ordered.sort(Comparator.comparingInt(Hop2ValidationCheck::order));
        this.checks = List.copyOf(ordered);
    }

    /**
     * Run all checks and collect their evidence.
     *
     * @param group the settlement batch
     * @param bank  the bank credit it was paired to
     */
    public List<Evidence> validate(SettlementGroup group,
                                   CanonicalRecord bank,
                                   ReconConfig config) {
        List<Evidence> allEvidence = new ArrayList<>();
        for (Hop2ValidationCheck check : checks) {
            allEvidence.addAll(check.validate(group, bank, config));
        }
        return allEvidence;
    }
}
