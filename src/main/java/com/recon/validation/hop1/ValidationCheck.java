package com.recon.validation.hop1;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.TransactionGroup;

import java.util.List;

/**
 * A single validation check (Step 2.3). Each check runs on a paired
 * (ledger, gateway) record and returns zero or more {@link Evidence} items.
 *
 * <p>Interface Segregation + Open/Closed: checks are independent strategies;
 * {@code ValidationEngine} runs all of them without knowing their internals, and
 * new checks can be added without modifying existing ones.
 *
 * <p>Every check MUST run regardless of earlier checks' outcomes, and must never
 * throw on missing data — instead it emits {@code UNAVAILABLE} evidence.
 */
public interface ValidationCheck {

    /**
     * @param ledgerRecord the ledger side of the pair (non-null)
     * @param gatewayRecord the gateway side of the pair (non-null)
     * @param gatewayGroup the gateway record's TransactionGroup (nullable) — used
     *                     by refund-aware checks (4 and 6)
     * @param config the recon configuration
     * @return evidence items produced by this check (never null)
     */
    List<Evidence> validate(CanonicalRecord ledgerRecord,
                            CanonicalRecord gatewayRecord,
                            TransactionGroup gatewayGroup,
                            ReconConfig config);

    /**
     * Stable ordering so evidence is emitted deterministically (Check 1..6).
     */
    int order();
}
