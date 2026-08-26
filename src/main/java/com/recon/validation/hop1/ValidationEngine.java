package com.recon.validation.hop1;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Orchestrates all {@link ValidationCheck}s for a single paired record
 * (Step 2.3). Every check runs regardless of others' outcomes; their evidence is
 * concatenated in a deterministic check order.
 *
 * <p>Dependency Inversion: depends only on the {@link ValidationCheck}
 * abstraction; checks are injected and ordered once by {@link ValidationCheck#order()}.
 */
public class ValidationEngine {

    private final List<ValidationCheck> checks;

    public ValidationEngine(List<ValidationCheck> checks) {
        List<ValidationCheck> ordered = new ArrayList<>(checks);
        ordered.sort(Comparator.comparingInt(ValidationCheck::order));
        this.checks = List.copyOf(ordered);
    }

    /**
     * Run all checks and collect their evidence.
     *
     * @param gatewayGroup the gateway record's TransactionGroup (nullable)
     */
    public List<Evidence> validate(CanonicalRecord ledger,
                                   CanonicalRecord gateway,
                                   TransactionGroup gatewayGroup,
                                   ReconConfig config) {
        List<Evidence> allEvidence = new ArrayList<>();
        for (ValidationCheck check : checks) {
            allEvidence.addAll(check.validate(ledger, gateway, gatewayGroup, config));
        }
        return allEvidence;
    }
}
