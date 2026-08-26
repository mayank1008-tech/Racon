package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.model.hop2.enums.Hop2Status;

/**
 * The Step 2.8 verdict for a single gateway capture the gateway says is <b>awaiting
 * a payout batch</b> — its {@code settlement_id} is a sentinel token such as
 * {@code PENDING_SETTLEMENT}, not an identifier.
 *
 * <p>Its own type rather than a {@link Hop2Result} because the unit of judgement here
 * is the <b>record</b>, not a batch: there is no batch yet. {@code Hop2Result} carries
 * a {@link SettlementGroup} and could not name the row this verdict is about.
 *
 * <p>Unlike the truly ungroupable records (blank {@code settlement_id}), which all
 * share one verdict, these are judged individually — a capture taken this morning is
 * simply in flight, while one taken three weeks ago is money that never moved. So each
 * carries its own status rather than a shared one.
 */
public class UnbatchedRecordResult {

    private final CanonicalRecord gatewayRecord;
    private final Hop2Status status;
    private final Hop2Exception exception; // null when nothing is wrong yet (PENDING)
    private final String note;

    public UnbatchedRecordResult(CanonicalRecord gatewayRecord,
                                 Hop2Status status,
                                 Hop2Exception exception,
                                 String note) {
        this.gatewayRecord = gatewayRecord;
        this.status = status;
        this.exception = exception;
        this.note = note;
    }

    public CanonicalRecord getGatewayRecord() {
        return gatewayRecord;
    }

    public Hop2Status getStatus() {
        return status;
    }

    /**
     * @return the exception category, or null when the capture is still inside its
     *         normal settlement window and nothing has gone wrong.
     */
    public Hop2Exception getException() {
        return exception;
    }

    public String getNote() {
        return note;
    }

    @Override
    public String toString() {
        return "UnbatchedRecordResult{" +
                "payment=" + (gatewayRecord == null ? null : gatewayRecord.getPaymentId()) +
                ", status=" + status +
                ", exception=" + exception +
                '}';
    }
}
