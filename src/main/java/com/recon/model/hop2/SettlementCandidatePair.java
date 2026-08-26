package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.enums.PairingFlag;
import com.recon.model.enums.PairingMethod;

import java.util.EnumSet;
import java.util.Set;

/**
 * A single (settlement group, bank credit) candidate produced by a
 * {@link com.recon.matching.hop2.Hop2CandidateSource Hop2CandidateSource} during
 * Hop 2's Stage A (Step 2.6).
 *
 * <p>Deliberately separate from {@link com.recon.model.CandidatePair CandidatePair}
 * rather than a generified version of it: Hop 1 pairs record→record, Hop 2 pairs
 * group→record. Forcing one type to cover both would mean a
 * {@code CanonicalRecord}-shaped hole on the left where a group belongs.
 */
public class SettlementCandidatePair {

    private final SettlementGroup group;
    private final CanonicalRecord bankRecord;
    private final double confidence;
    private final PairingMethod method;
    private final Set<PairingFlag> flags;

    public SettlementCandidatePair(SettlementGroup group,
                                   CanonicalRecord bankRecord,
                                   double confidence,
                                   PairingMethod method,
                                   Set<PairingFlag> flags) {
        this.group = group;
        this.bankRecord = bankRecord;
        this.confidence = confidence;
        this.method = method;
        this.flags = (flags == null || flags.isEmpty())
                ? EnumSet.noneOf(PairingFlag.class)
                : EnumSet.copyOf(flags);
    }

    public SettlementCandidatePair(SettlementGroup group,
                                   CanonicalRecord bankRecord,
                                   double confidence,
                                   PairingMethod method) {
        this(group, bankRecord, confidence, method, EnumSet.noneOf(PairingFlag.class));
    }

    public SettlementGroup getGroup() {
        return group;
    }

    public CanonicalRecord getBankRecord() {
        return bankRecord;
    }

    public double getConfidence() {
        return confidence;
    }

    public PairingMethod getMethod() {
        return method;
    }

    public Set<PairingFlag> getFlags() {
        return flags;
    }

    @Override
    public String toString() {
        return "SettlementCandidatePair{" +
                "group=" + (group == null ? null : group.getSettlementId()) +
                ", bank=" + bankRecord +
                ", confidence=" + confidence +
                ", method=" + method +
                ", flags=" + flags +
                '}';
    }
}
