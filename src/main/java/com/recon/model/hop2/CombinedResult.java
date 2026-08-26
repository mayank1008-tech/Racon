package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.hop1.enums.Hop1Status;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Status;

/**
 * The Step 2.10 verdict for one gateway record: both hop statuses side by side and
 * the single {@link CombinedStatus} they join to.
 *
 * <p>Kept per record rather than per group because that is the grain a business
 * user reconciles at — "is this transaction done?" — even though Hop 2's evidence
 * was gathered at batch level.
 */
public class CombinedResult {

    private final CanonicalRecord gatewayRecord;
    private final String settlementId; // nullable — null for ungroupable records
    private final Hop1Status hop1Status;
    private final Hop2Status hop2Status;
    private final CombinedStatus combinedStatus;

    public CombinedResult(CanonicalRecord gatewayRecord,
                          String settlementId,
                          Hop1Status hop1Status,
                          Hop2Status hop2Status,
                          CombinedStatus combinedStatus) {
        this.gatewayRecord = gatewayRecord;
        this.settlementId = settlementId;
        this.hop1Status = hop1Status;
        this.hop2Status = hop2Status;
        this.combinedStatus = combinedStatus;
    }

    /**
     * The gateway record this verdict is about. Null only for a Hop 1 UNMATCHED
     * ledger record, which by definition has no gateway counterpart.
     */
    public CanonicalRecord getGatewayRecord() {
        return gatewayRecord;
    }

    public String getSettlementId() {
        return settlementId;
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

    @Override
    public String toString() {
        return "CombinedResult{" +
                "hop1=" + hop1Status +
                ", hop2=" + hop2Status +
                ", combined=" + combinedStatus +
                ", settlementId=" + settlementId +
                ", gateway=" + gatewayRecord +
                '}';
    }
}
