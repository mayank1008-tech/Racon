package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.enums.PairingFlag;
import com.recon.model.enums.PairingMethod;

import java.util.EnumSet;
import java.util.Set;

/**
 * The final pairing outcome for one settlement group after Hop 2's Stage B global
 * assignment (Step 2.6): either PAIRED_TO_BANK or UNPAIRED_FROM_BANK.
 *
 * <p>The Hop 2 analogue of {@link com.recon.model.PairingResult PairingResult}.
 * Unpaired groups have a null bank record, confidence 0.0, and method NONE.
 */
public class SettlementPairing {

    private final SettlementGroup group;
    private final CanonicalRecord bankRecord; // null if unpaired
    private final double pairingConfidence;
    private final PairingMethod method;
    private final Set<PairingFlag> flags;

    public SettlementPairing(SettlementGroup group,
                             CanonicalRecord bankRecord,
                             double pairingConfidence,
                             PairingMethod method,
                             Set<PairingFlag> flags) {
        this.group = group;
        this.bankRecord = bankRecord;
        this.pairingConfidence = pairingConfidence;
        this.method = method;
        this.flags = (flags == null || flags.isEmpty())
                ? EnumSet.noneOf(PairingFlag.class)
                : EnumSet.copyOf(flags);
    }

    /**
     * Factory for a group with no bank credit — UNPAIRED_FROM_BANK.
     */
    public static SettlementPairing unpaired(SettlementGroup group) {
        return new SettlementPairing(group, null, 0.0, PairingMethod.NONE,
                EnumSet.noneOf(PairingFlag.class));
    }

    /**
     * Factory building a paired result from a locked candidate.
     */
    public static SettlementPairing fromCandidate(SettlementCandidatePair candidate) {
        return new SettlementPairing(
                candidate.getGroup(),
                candidate.getBankRecord(),
                candidate.getConfidence(),
                candidate.getMethod(),
                candidate.getFlags());
    }

    public SettlementGroup getGroup() {
        return group;
    }

    public CanonicalRecord getBankRecord() {
        return bankRecord;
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
        return bankRecord != null;
    }
}
