package com.recon.model;

import com.recon.model.enums.PairingFlag;
import com.recon.model.enums.PairingMethod;

import java.util.EnumSet;
import java.util.Set;

/**
 * The final pairing outcome for one ledger record after Stage B global
 * assignment (Step 2.1). Unpaired records have a null gateway record,
 * confidence 0.0, and method NONE.
 */
public class PairingResult {

    private final CanonicalRecord ledgerRecord;
    private final CanonicalRecord gatewayRecord; // null if unpaired
    private final double pairingConfidence;
    private final PairingMethod method;
    private final Set<PairingFlag> flags;

    public PairingResult(CanonicalRecord ledgerRecord,
                         CanonicalRecord gatewayRecord,
                         double pairingConfidence,
                         PairingMethod method,
                         Set<PairingFlag> flags) {
        this.ledgerRecord = ledgerRecord;
        this.gatewayRecord = gatewayRecord;
        this.pairingConfidence = pairingConfidence;
        this.method = method;
        this.flags = (flags == null || flags.isEmpty())
                ? EnumSet.noneOf(PairingFlag.class)
                : EnumSet.copyOf(flags);
    }

    /**
     * Factory for an unpaired ledger record.
     */
    public static PairingResult unpaired(CanonicalRecord ledgerRecord) {
        return new PairingResult(ledgerRecord, null, 0.0, PairingMethod.NONE,
                EnumSet.noneOf(PairingFlag.class));
    }

    /**
     * Factory building a paired result from a locked candidate.
     */
    public static PairingResult fromCandidate(CandidatePair candidate) {
        return new PairingResult(
                candidate.getLedgerRecord(),
                candidate.getGatewayRecord(),
                candidate.getConfidence(),
                candidate.getMethod(),
                candidate.getFlags());
    }

    public CanonicalRecord getLedgerRecord() {
        return ledgerRecord;
    }

    public CanonicalRecord getGatewayRecord() {
        return gatewayRecord;
    }

    public double getPairingConfidence() {
        return pairingConfidence;
    }

    public PairingMethod getMethod() {
        return method;
    }

    public Set<PairingFlag> getFlags() {
        return flags;
    }

    public boolean isPaired() {
        return gatewayRecord != null;
    }
}
