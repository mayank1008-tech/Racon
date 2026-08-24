package com.recon.model;

import com.recon.model.enums.PairingFlag;
import com.recon.model.enums.PairingMethod;

import java.util.EnumSet;
import java.util.Set;

/**
 * A single (ledger, gateway) candidate produced by a {@code CandidateSource}
 * during Stage A (Step 2.1). Many candidates may be generated per ledger record;
 * Stage B chooses at most one globally optimal pairing per record.
 */
public class CandidatePair {

    private final CanonicalRecord ledgerRecord;
    private final CanonicalRecord gatewayRecord;
    private final double confidence;
    private final PairingMethod method;
    private final Set<PairingFlag> flags;

    public CandidatePair(CanonicalRecord ledgerRecord,
                         CanonicalRecord gatewayRecord,
                         double confidence,
                         PairingMethod method,
                         Set<PairingFlag> flags) {
        this.ledgerRecord = ledgerRecord;
        this.gatewayRecord = gatewayRecord;
        this.confidence = confidence;
        this.method = method;
        this.flags = (flags == null || flags.isEmpty())
                ? EnumSet.noneOf(PairingFlag.class)
                : EnumSet.copyOf(flags);
    }

    public CandidatePair(CanonicalRecord ledgerRecord,
                         CanonicalRecord gatewayRecord,
                         double confidence,
                         PairingMethod method) {
        this(ledgerRecord, gatewayRecord, confidence, method, EnumSet.noneOf(PairingFlag.class));
    }

    public CanonicalRecord getLedgerRecord() {
        return ledgerRecord;
    }

    public CanonicalRecord getGatewayRecord() {
        return gatewayRecord;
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
        return "CandidatePair{" +
                "ledger=" + ledgerRecord +
                ", gateway=" + gatewayRecord +
                ", confidence=" + confidence +
                ", method=" + method +
                ", flags=" + flags +
                '}';
    }
}
