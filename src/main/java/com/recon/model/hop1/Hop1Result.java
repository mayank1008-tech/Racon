package com.recon.model.hop1;

import com.recon.model.Evidence;
import com.recon.model.PairingResult;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop1.enums.Hop1Status;

import java.util.Collections;
import java.util.List;

/**
 * The final per-ledger-record outcome of Hop 1 (Step 2.4): the pairing, the
 * assigned status, any business exceptions, the full evidence trail, and an
 * optional human-readable note (used for CLEAN_UNVERIFIED).
 */
public class Hop1Result {

    private final PairingResult pairing;
    private final Hop1Status status;
    private final List<Hop1Exception> exceptions;
    private final List<Evidence> allEvidence;
    private final String note; // nullable

    public Hop1Result(PairingResult pairing,
                      Hop1Status status,
                      List<Hop1Exception> exceptions,
                      List<Evidence> allEvidence,
                      String note) {
        this.pairing = pairing;
        this.status = status;
        this.exceptions = (exceptions == null) ? List.of() : List.copyOf(exceptions);
        this.allEvidence = (allEvidence == null) ? List.of() : List.copyOf(allEvidence);
        this.note = note;
    }

    public PairingResult getPairing() {
        return pairing;
    }

    public Hop1Status getStatus() {
        return status;
    }

    public List<Hop1Exception> getExceptions() {
        return Collections.unmodifiableList(exceptions);
    }

    public List<Evidence> getAllEvidence() {
        return Collections.unmodifiableList(allEvidence);
    }

    public String getNote() {
        return note;
    }
}
