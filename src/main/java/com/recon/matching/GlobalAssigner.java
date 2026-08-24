package com.recon.matching;

import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.PairingResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stage B Global Optimal Assignment (Step 2.1). Collects all candidate pairs,
 * sorts them with a FULLY-SPECIFIED comparator (so no ties can ever remain),
 * then greedily locks the best available pair for each side.
 *
 * <p>Determinism: the sort comparator resolves ties by
 * (1) later gateway.transactionDate, (2) higher gateway paymentId
 * lexicographically, (3) lower gateway sourceRowNumber. Because these together
 * cannot tie for two distinct gateway records, the sorted order — and hence the
 * greedy result — is byte-identical across runs.
 *
 * <p>Global-best-first: a 0.95 pair locks before a 0.60 pair regardless of the
 * order ledger records were encountered in, because assignment walks the
 * globally-sorted candidate list, not the per-ledger lists.
 */
public class GlobalAssigner {

    private static final Logger log = LoggerFactory.getLogger(GlobalAssigner.class);

    /**
     * Fully-specified descending comparator. Primary: confidence DESC.
     * Tiebreaks per spec, all on the gateway record.
     */
    static final Comparator<CandidatePair> CANDIDATE_ORDER = (a, b) -> {
        int byConfidence = Double.compare(b.getConfidence(), a.getConfidence());
        if (byConfidence != 0) {
            return byConfidence;
        }
        // Tiebreak 1 — prefer later gateway.transactionDate (nulls first so a
        // dated record outranks an undated one).
        int byDate = Comparator.nullsFirst(Comparator.<java.time.LocalDate>naturalOrder())
                .compare(b.getGatewayRecord().getTransactionDate(),
                        a.getGatewayRecord().getTransactionDate());
        if (byDate != 0) {
            return byDate;
        }
        // Tiebreak 2 — prefer higher paymentId lexicographically (nulls first).
        int byPaymentId = Comparator.nullsFirst(Comparator.<String>naturalOrder())
                .compare(b.getGatewayRecord().getPaymentId(),
                        a.getGatewayRecord().getPaymentId());
        if (byPaymentId != 0) {
            return byPaymentId;
        }
        // Tiebreak 3 — prefer lower gateway sourceRowNumber.
        int byGatewayRow = Integer.compare(a.getGatewayRecord().getSourceRowNumber(),
                b.getGatewayRecord().getSourceRowNumber());
        if (byGatewayRow != 0) {
            return byGatewayRow;
        }
        // Tiebreaks 4 & 5 — disambiguate two candidates that share a gateway
        // record but differ on the ledger side, so NO ties can ever remain
        // (determinism does not rely on sort stability). Lower ledger
        // sourceRowNumber first, then ledger orderId (nulls first).
        int byLedgerRow = Integer.compare(a.getLedgerRecord().getSourceRowNumber(),
                b.getLedgerRecord().getSourceRowNumber());
        if (byLedgerRow != 0) {
            return byLedgerRow;
        }
        return Comparator.nullsFirst(Comparator.<String>naturalOrder())
                .compare(a.getLedgerRecord().getOrderId(), b.getLedgerRecord().getOrderId());
    };


    /**
     * @param allCandidates every candidate pair from every ledger record
     * @param allLedgerRecords every ledger record (so unpaired ones are emitted too)
     * @return a deterministic map (LinkedHashMap in ledger encounter order) of
     *         ledger record → its pairing result
     */
    public Map<CanonicalRecord, PairingResult> assign(List<CandidatePair> allCandidates,
                                                      List<CanonicalRecord> allLedgerRecords) {
        List<CandidatePair> sorted = new ArrayList<>(allCandidates);
        sorted.sort(CANDIDATE_ORDER);

        Set<CanonicalRecord> assignedLedger = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<CanonicalRecord> claimedGateway = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<CanonicalRecord, PairingResult> resultByLedger = new IdentityHashMap<>();

        for (CandidatePair pair : sorted) {
            CanonicalRecord ledger = pair.getLedgerRecord();
            CanonicalRecord gateway = pair.getGatewayRecord();
            if (assignedLedger.contains(ledger) || claimedGateway.contains(gateway)) {
                continue;
            }
            assignedLedger.add(ledger);
            claimedGateway.add(gateway);
            resultByLedger.put(ledger, PairingResult.fromCandidate(pair));
            log.debug("LOCK {} <-> {} @ {} ({})", ledger, gateway, pair.getConfidence(), pair.getMethod());
        }

        // Emit results in the ledger's original order; unpaired records included.
        Map<CanonicalRecord, PairingResult> ordered = new LinkedHashMap<>();
        int paired = 0;
        for (CanonicalRecord ledger : allLedgerRecords) {
            PairingResult result = resultByLedger.get(ledger);
            if (result == null) {
                result = PairingResult.unpaired(ledger);
            } else {
                paired++;
            }
            ordered.put(ledger, result);
        }
        log.info("Global assignment: {} ledger records, {} paired, {} unpaired",
                allLedgerRecords.size(), paired, allLedgerRecords.size() - paired);
        return ordered;
    }
}
