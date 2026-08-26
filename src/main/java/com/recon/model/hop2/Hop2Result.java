package com.recon.model.hop2;

import com.recon.model.Evidence;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.model.hop2.enums.Hop2Status;

import java.util.Collections;
import java.util.List;

/**
 * The final per-<b>settlement-group</b> outcome of Hop 2 (Step 2.8): the pairing,
 * the assigned status, any business exceptions, the full evidence trail, and an
 * optional human-readable note.
 *
 * <p>One result per group, not per record — the group is what Hop 2 verifies. Step
 * 2.10 fans the verdict back out to each member record as a
 * {@link CombinedResult}.
 */
public class Hop2Result {

    private final SettlementPairing pairing;
    private final Hop2Status status;
    private final List<Hop2Exception> exceptions;
    private final List<Evidence> allEvidence;
    private final String note; // nullable

    public Hop2Result(SettlementPairing pairing,
                      Hop2Status status,
                      List<Hop2Exception> exceptions,
                      List<Evidence> allEvidence,
                      String note) {
        this.pairing = pairing;
        this.status = status;
        this.exceptions = (exceptions == null) ? List.of() : List.copyOf(exceptions);
        this.allEvidence = (allEvidence == null) ? List.of() : List.copyOf(allEvidence);
        this.note = note;
    }

    public SettlementPairing getPairing() {
        return pairing;
    }

    /**
     * Convenience accessor — the group this result is about.
     */
    public SettlementGroup getGroup() {
        return (pairing == null) ? null : pairing.getGroup();
    }

    public Hop2Status getStatus() {
        return status;
    }

    public List<Hop2Exception> getExceptions() {
        return Collections.unmodifiableList(exceptions);
    }

    public List<Evidence> getAllEvidence() {
        return Collections.unmodifiableList(allEvidence);
    }

    public String getNote() {
        return note;
    }
}
