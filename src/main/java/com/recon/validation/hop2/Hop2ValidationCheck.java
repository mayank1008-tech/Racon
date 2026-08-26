package com.recon.validation.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.hop2.SettlementGroup;

import java.util.List;

/**
 * Strategy interface for one Hop 2 settlement check (Step 2.7).
 *
 * <p>Checks validate a settlement <b>group</b> against the bank credit it was
 * paired to — not an individual record — because the batch total is the only thing
 * the bank credit can be compared against.
 *
 * <p>The Hop 2 analogue of
 * {@link com.recon.validation.hop1.ValidationCheck ValidationCheck}. Every check
 * runs on every paired group regardless of what the others found, and returns
 * UNAVAILABLE evidence rather than silently skipping when its inputs are absent.
 */
public interface Hop2ValidationCheck {

    /**
     * Deterministic execution/reporting order. 1 = sum, 2 = date, 3 = UTR.
     */
    int order();

    /**
     * @param group the settlement batch under test
     * @param bank  the bank credit it was paired to (never null — unpaired groups
     *              never reach validation)
     * @return this check's findings, possibly empty. Never null.
     */
    List<Evidence> validate(SettlementGroup group, CanonicalRecord bank, ReconConfig config);
}
