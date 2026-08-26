package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.hop2.enums.Hop2Exception;

/**
 * A bank credit line that no settlement group ever claimed (Step 2.9).
 *
 * <p>Unlike Hop 1's {@link com.recon.model.hop1.OrphanResult OrphanResult}, there
 * is no subcategorization: the architecture specifies a single tag,
 * {@link Hop2Exception#UNMATCHED_BANK_CREDIT}, "with the full bank record details
 * preserved". Money appearing in the bank that the gateway never claimed to have
 * sent has exactly one meaning worth reporting — it is unexplained — and inventing
 * subcategories would assert causes the evidence does not support.
 */
public class Hop2OrphanResult {

    private final CanonicalRecord bankRecord;
    private final String description;

    public Hop2OrphanResult(CanonicalRecord bankRecord, String description) {
        this.bankRecord = bankRecord;
        this.description = description;
    }

    public CanonicalRecord getBankRecord() {
        return bankRecord;
    }

    /**
     * Always {@link Hop2Exception#UNMATCHED_BANK_CREDIT} — kept as an accessor
     * rather than a stored field so it cannot drift.
     */
    public Hop2Exception getType() {
        return Hop2Exception.UNMATCHED_BANK_CREDIT;
    }

    public String getDescription() {
        return description;
    }

    @Override
    public String toString() {
        return "Hop2OrphanResult{" +
                "type=" + getType() +
                ", bank=" + bankRecord +
                ", description='" + description + '\'' +
                '}';
    }
}
