package com.recon.model.hop2;

import com.recon.model.CanonicalRecord;

import java.util.Collections;
import java.util.List;

/**
 * The outcome of Step 2.5: every gateway record bucketed into a
 * {@link SettlementGroup}, plus the two kinds of record that could not be bucketed
 * at all.
 *
 * <p>Groups are in first-appearance order (the order their {@code settlement_id}
 * was first seen while walking Hop 1's results, then its orphans), which keeps the
 * whole hop's output stable run to run.
 *
 * <p><b>The two unbucketed lists are deliberately separate.</b> "The gateway told us
 * this is awaiting a payout batch" and "the gateway never told us anything" are
 * different facts with different verdicts, and merging them would report a normal
 * in-flight capture as a data defect.
 */
public class SettlementGrouping {

    private final List<SettlementGroup> groups;
    private final List<CanonicalRecord> unbatched;
    private final List<CanonicalRecord> ungrouped;

    public SettlementGrouping(List<SettlementGroup> groups,
                              List<CanonicalRecord> unbatched,
                              List<CanonicalRecord> ungrouped) {
        this.groups = (groups == null) ? List.of() : Collections.unmodifiableList(groups);
        this.unbatched = (unbatched == null) ? List.of() : Collections.unmodifiableList(unbatched);
        this.ungrouped = (ungrouped == null) ? List.of() : Collections.unmodifiableList(ungrouped);
    }

    public List<SettlementGroup> getGroups() {
        return groups;
    }

    /**
     * Gateway records whose {@code settlement_id} is a <b>sentinel token</b> rather
     * than an identifier — {@code PENDING_SETTLEMENT} and friends (see
     * {@link com.recon.config.ReconConfig#getSettlementIdSentinels()}).
     *
     * <p>The gateway is telling us something specific here: the capture is real but
     * has not been assigned to a payout batch yet. Taking the token literally would
     * collect every such record into one fictitious "batch" and then report that
     * fiction as a single enormous missing settlement — an alarm about money that was
     * never scheduled to move. So each record is judged on its own age instead
     * (Step 2.8), which is the same question the spec asks of a real batch that has
     * not arrived.
     */
    public List<CanonicalRecord> getUnbatched() {
        return unbatched;
    }

    /**
     * Gateway records with a null or blank {@code settlement_id}. The gateway told us
     * it captured the money but never said which payout it went into, so Hop 2 has
     * nothing to verify against — Step 2.5 sends each to EXCEPTION /
     * {@code NO_SETTLEMENT_ID} rather than quietly dropping it.
     */
    public List<CanonicalRecord> getUngrouped() {
        return ungrouped;
    }
}
