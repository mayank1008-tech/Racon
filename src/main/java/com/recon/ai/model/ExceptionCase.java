package com.recon.ai.model;

import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.PairingMethod;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop1.enums.Hop1Status;
import com.recon.model.hop1.enums.OrphanType;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.model.hop2.enums.Hop2Status;

import java.util.ArrayList;
import java.util.List;

/**
 * One thing that needs a human: a single non-reconciled record, gateway orphan or bank
 * orphan, with <b>every</b> deterministic fact both hops produced about it gathered into
 * one object.
 *
 * <p>It exists because the engine's facts about one break are scattered by design — the
 * pairing is in Hop 1, the batch total is in Hop 2, and the joined verdict is in Step
 * 2.10. Assembling them once here means the prompt builder, the impact calculator and the
 * printer all read from the same assembled view instead of each re-deriving it and
 * drifting apart.
 */
public class ExceptionCase {

    private final ExceptionCaseKind kind;
    private final String caseId;

    private final CanonicalRecord ledgerRecord;   // nullable
    private final CanonicalRecord gatewayRecord;  // nullable
    private final CanonicalRecord bankRecord;     // nullable
    private final SettlementGroup settlementGroup; // nullable

    private final Hop1Status hop1Status;          // nullable (bank orphans have no Hop 1 verdict)
    private final Hop2Status hop2Status;          // nullable
    private final CombinedStatus combinedStatus;  // nullable (orphans are outside Step 2.10)

    private final List<Hop1Exception> hop1Exceptions;
    private final List<Hop2Exception> hop2Exceptions;
    private final OrphanType orphanType;          // nullable; gateway orphans only

    private final PairingMethod hop1PairingMethod;   // nullable
    private final double hop1PairingConfidence;
    private final PairingMethod hop2PairingMethod;   // nullable
    private final double hop2PairingConfidence;

    private final List<Evidence> hop1Evidence;
    private final List<Evidence> hop2Evidence;

    private final String hop1Note;                // nullable
    private final String hop2Note;                // nullable
    private final String orphanDescription;       // nullable

    private final long financialImpactPaise;
    private final String impactBasis;

    private ExceptionCase(Builder b) {
        this.kind = b.kind;
        this.caseId = b.caseId;
        this.ledgerRecord = b.ledgerRecord;
        this.gatewayRecord = b.gatewayRecord;
        this.bankRecord = b.bankRecord;
        this.settlementGroup = b.settlementGroup;
        this.hop1Status = b.hop1Status;
        this.hop2Status = b.hop2Status;
        this.combinedStatus = b.combinedStatus;
        this.hop1Exceptions = List.copyOf(b.hop1Exceptions);
        this.hop2Exceptions = List.copyOf(b.hop2Exceptions);
        this.orphanType = b.orphanType;
        this.hop1PairingMethod = b.hop1PairingMethod;
        this.hop1PairingConfidence = b.hop1PairingConfidence;
        this.hop2PairingMethod = b.hop2PairingMethod;
        this.hop2PairingConfidence = b.hop2PairingConfidence;
        this.hop1Evidence = List.copyOf(b.hop1Evidence);
        this.hop2Evidence = List.copyOf(b.hop2Evidence);
        this.hop1Note = b.hop1Note;
        this.hop2Note = b.hop2Note;
        this.orphanDescription = b.orphanDescription;
        this.financialImpactPaise = b.financialImpactPaise;
        this.impactBasis = b.impactBasis;
    }

    /** Copy constructor backing {@link #withImpact}; every other field carries over. */
    private ExceptionCase(ExceptionCase source, long financialImpactPaise, String impactBasis) {
        this.kind = source.kind;
        this.caseId = source.caseId;
        this.ledgerRecord = source.ledgerRecord;
        this.gatewayRecord = source.gatewayRecord;
        this.bankRecord = source.bankRecord;
        this.settlementGroup = source.settlementGroup;
        this.hop1Status = source.hop1Status;
        this.hop2Status = source.hop2Status;
        this.combinedStatus = source.combinedStatus;
        this.hop1Exceptions = source.hop1Exceptions;
        this.hop2Exceptions = source.hop2Exceptions;
        this.orphanType = source.orphanType;
        this.hop1PairingMethod = source.hop1PairingMethod;
        this.hop1PairingConfidence = source.hop1PairingConfidence;
        this.hop2PairingMethod = source.hop2PairingMethod;
        this.hop2PairingConfidence = source.hop2PairingConfidence;
        this.hop1Evidence = source.hop1Evidence;
        this.hop2Evidence = source.hop2Evidence;
        this.hop1Note = source.hop1Note;
        this.hop2Note = source.hop2Note;
        this.orphanDescription = source.orphanDescription;
        this.financialImpactPaise = financialImpactPaise;
        this.impactBasis = impactBasis;
    }

    /**
     * A copy carrying the computed exposure.
     *
     * <p>Two-stage on purpose: the impact rules read this case's evidence and statuses, so
     * the case must exist before the amount can be derived from it. Returning a new
     * instance keeps the type immutable instead of adding the one setter that would make
     * "can only ADD" a promise rather than a property.
     */
    public ExceptionCase withImpact(long financialImpactPaise, String impactBasis) {
        return new ExceptionCase(this, financialImpactPaise, impactBasis);
    }

    public ExceptionCaseKind getKind() {
        return kind;
    }

    public String getCaseId() {
        return caseId;
    }

    public CanonicalRecord getLedgerRecord() {
        return ledgerRecord;
    }

    public CanonicalRecord getGatewayRecord() {
        return gatewayRecord;
    }

    public CanonicalRecord getBankRecord() {
        return bankRecord;
    }

    /** The settlement batch this record belongs to, when it reached one. */
    public SettlementGroup getSettlementGroup() {
        return settlementGroup;
    }

    public Hop1Status getHop1Status() {
        return hop1Status;
    }

    public Hop2Status getHop2Status() {
        return hop2Status;
    }

    public CombinedStatus getCombinedStatus() {
        return combinedStatus;
    }

    public List<Hop1Exception> getHop1Exceptions() {
        return hop1Exceptions;
    }

    public List<Hop2Exception> getHop2Exceptions() {
        return hop2Exceptions;
    }

    /** Hop 1's subcategorisation of a gateway orphan (Step 2.2); null for other kinds. */
    public OrphanType getOrphanType() {
        return orphanType;
    }

    public PairingMethod getHop1PairingMethod() {
        return hop1PairingMethod;
    }

    public double getHop1PairingConfidence() {
        return hop1PairingConfidence;
    }

    public PairingMethod getHop2PairingMethod() {
        return hop2PairingMethod;
    }

    public double getHop2PairingConfidence() {
        return hop2PairingConfidence;
    }

    /** Every check finding from Hop 1 — PASS, FAIL and UNAVAILABLE alike. */
    public List<Evidence> getHop1Evidence() {
        return hop1Evidence;
    }

    /**
     * Every check finding from Hop 2. These are <b>group-level</b>: they describe the
     * whole settlement batch this record sits in, not this record alone.
     */
    public List<Evidence> getHop2Evidence() {
        return hop2Evidence;
    }

    public String getHop1Note() {
        return hop1Note;
    }

    public String getHop2Note() {
        return hop2Note;
    }

    /** Hop 1's or Hop 2's own description of an orphan; null for other kinds. */
    public String getOrphanDescription() {
        return orphanDescription;
    }

    /**
     * The exposure in paise, computed in Java — see
     * {@link com.recon.ai.FinancialImpactCalculator FinancialImpactCalculator}. Always
     * non-negative: it is a magnitude used for ranking, not a signed ledger entry.
     */
    public long getFinancialImpactPaise() {
        return financialImpactPaise;
    }

    /**
     * Which rule produced {@link #getFinancialImpactPaise()}, in words. Printed alongside
     * the amount so a reader can tell "the gateway overcharged this much" from "this whole
     * payment is unaccounted for", which are very different claims about the same figure.
     */
    public String getImpactBasis() {
        return impactBasis;
    }

    /**
     * The record this case is primarily about: the gateway row where there is one, else
     * the ledger row, else the bank row. Used for the ranking tiebreak and for printing a
     * single set of coordinates.
     */
    public CanonicalRecord getPrimaryRecord() {
        if (gatewayRecord != null) {
            return gatewayRecord;
        }
        if (ledgerRecord != null) {
            return ledgerRecord;
        }
        return bankRecord;
    }

    /** Source file name of {@link #getPrimaryRecord()}, or {@code ""} when unknown. */
    public String getSortSourceName() {
        CanonicalRecord primary = getPrimaryRecord();
        if (primary == null || primary.getSourceName() == null) {
            return "";
        }
        return primary.getSourceName();
    }

    /** Row number of {@link #getPrimaryRecord()}, or {@link Integer#MAX_VALUE} when unknown. */
    public int getSortRowNumber() {
        CanonicalRecord primary = getPrimaryRecord();
        return (primary == null) ? Integer.MAX_VALUE : primary.getSourceRowNumber();
    }

    /** Every exception code from both hops, rendered for a one-line summary. */
    public String getAllExceptionCodes() {
        List<String> codes = new ArrayList<>();
        for (Hop1Exception e : hop1Exceptions) {
            codes.add(e.name());
        }
        for (Hop2Exception e : hop2Exceptions) {
            codes.add(e.name());
        }
        if (orphanType != null) {
            codes.add(orphanType.name());
        }
        return codes.isEmpty() ? "(none)" : String.join(", ", codes);
    }

    @Override
    public String toString() {
        return "ExceptionCase{" + kind + " " + caseId
                + ", combined=" + combinedStatus
                + ", impact=" + financialImpactPaise + "}";
    }

    public static Builder builder(ExceptionCaseKind kind, String caseId) {
        return new Builder(kind, caseId);
    }

    //Over Engineered builder pattern
    public static final class Builder {
        private final ExceptionCaseKind kind;
        private final String caseId;

        private CanonicalRecord ledgerRecord;
        private CanonicalRecord gatewayRecord;
        private CanonicalRecord bankRecord;
        private SettlementGroup settlementGroup;

        private Hop1Status hop1Status;
        private Hop2Status hop2Status;
        private CombinedStatus combinedStatus;

        private List<Hop1Exception> hop1Exceptions = List.of();
        private List<Hop2Exception> hop2Exceptions = List.of();
        private OrphanType orphanType;

        private PairingMethod hop1PairingMethod;
        private double hop1PairingConfidence;
        private PairingMethod hop2PairingMethod;
        private double hop2PairingConfidence;

        private List<Evidence> hop1Evidence = List.of();
        private List<Evidence> hop2Evidence = List.of();

        private String hop1Note;
        private String hop2Note;
        private String orphanDescription;

        // Zero until the calculator runs. The default basis names the reason a case can
        // legitimately have no amount, so an unset impact never prints as a bare "0.00".
        private long financialImpactPaise;
        private String impactBasis = "no monetary discrepancy quantified by the engine";

        private Builder(ExceptionCaseKind kind, String caseId) {
            this.kind = kind;
            this.caseId = caseId;
        }

        public Builder ledgerRecord(CanonicalRecord ledgerRecord) {
            this.ledgerRecord = ledgerRecord;
            return this;
        }

        public Builder gatewayRecord(CanonicalRecord gatewayRecord) {
            this.gatewayRecord = gatewayRecord;
            return this;
        }

        public Builder bankRecord(CanonicalRecord bankRecord) {
            this.bankRecord = bankRecord;
            return this;
        }

        public Builder settlementGroup(SettlementGroup settlementGroup) {
            this.settlementGroup = settlementGroup;
            return this;
        }

        public Builder hop1Status(Hop1Status hop1Status) {
            this.hop1Status = hop1Status;
            return this;
        }

        public Builder hop2Status(Hop2Status hop2Status) {
            this.hop2Status = hop2Status;
            return this;
        }

        public Builder combinedStatus(CombinedStatus combinedStatus) {
            this.combinedStatus = combinedStatus;
            return this;
        }

        public Builder hop1Exceptions(List<Hop1Exception> hop1Exceptions) {
            this.hop1Exceptions = (hop1Exceptions == null) ? List.of() : hop1Exceptions;
            return this;
        }

        public Builder hop2Exceptions(List<Hop2Exception> hop2Exceptions) {
            this.hop2Exceptions = (hop2Exceptions == null) ? List.of() : hop2Exceptions;
            return this;
        }

        public Builder orphanType(OrphanType orphanType) {
            this.orphanType = orphanType;
            return this;
        }

        public Builder hop1Pairing(PairingMethod method, double confidence) {
            this.hop1PairingMethod = method;
            this.hop1PairingConfidence = confidence;
            return this;
        }

        public Builder hop2Pairing(PairingMethod method, double confidence) {
            this.hop2PairingMethod = method;
            this.hop2PairingConfidence = confidence;
            return this;
        }

        public Builder hop1Evidence(List<Evidence> hop1Evidence) {
            this.hop1Evidence = (hop1Evidence == null) ? List.of() : hop1Evidence;
            return this;
        }

        public Builder hop2Evidence(List<Evidence> hop2Evidence) {
            this.hop2Evidence = (hop2Evidence == null) ? List.of() : hop2Evidence;
            return this;
        }

        public Builder hop1Note(String hop1Note) {
            this.hop1Note = hop1Note;
            return this;
        }

        public Builder hop2Note(String hop2Note) {
            this.hop2Note = hop2Note;
            return this;
        }

        public Builder orphanDescription(String orphanDescription) {
            this.orphanDescription = orphanDescription;
            return this;
        }

        public ExceptionCase build() {
            return new ExceptionCase(this);
        }
    }
}
