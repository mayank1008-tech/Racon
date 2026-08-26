package com.recon.matching.hop1.candidates;

import com.recon.config.ReconConfig;
import com.recon.matching.hop1.CandidateFilter;
import com.recon.matching.hop1.CandidateSource;
import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.PairingFlag;
import com.recon.model.enums.PairingMethod;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Sources 1–3 (Step 2.1 Stage A): exact key matching on order_id, payment_id and
 * UTR. Key-based, fast, high confidence. Always runs (not a fallback).
 *
 * <p>Confidences per spec:
 * <ul>
 *   <li>order_id: exactly one survivor → 1.0; multiple CAPTURED survivors →
 *       0.85 each with {@code MULTIPLE_CAPTURES_SAME_ORDER}.</li>
 *   <li>payment_id: 0.95.</li>
 *   <li>UTR: 0.90.</li>
 * </ul>
 * The universal pre-filter is applied to every gateway record before it can
 * become a candidate.
 */
public class ExactKeySource implements CandidateSource {

    @Override
    public int priority() {
        return 1;
    }

    @Override
    public List<CandidatePair> generateCandidates(CanonicalRecord ledger,
                                                  SourcePool gatewayPool,
                                                  CandidateFilter filter,
                                                  ReconConfig config) {
        List<CandidatePair> candidates = new ArrayList<>();

        // Source 1 — exact order_id.
        if (ledger.getOrderId() != null) {
            List<CanonicalRecord> survivors = filterAll(ledger, gatewayPool.findByOrderId(ledger.getOrderId()), filter);
            if (survivors.size() == 1) {
                candidates.add(new CandidatePair(ledger, survivors.get(0), 1.0, PairingMethod.EXACT_KEY));
            } else if (survivors.size() > 1) {
                for (CanonicalRecord g : survivors) {
                    candidates.add(new CandidatePair(ledger, g, 0.85, PairingMethod.EXACT_KEY,
                            EnumSet.of(PairingFlag.MULTIPLE_CAPTURES_SAME_ORDER)));
                }
            }
        }

        // Source 2 — exact payment_id.
        if (ledger.getPaymentId() != null) {
            for (CanonicalRecord g : filterAll(ledger, gatewayPool.findByPaymentId(ledger.getPaymentId()), filter)) {
                candidates.add(new CandidatePair(ledger, g, 0.95, PairingMethod.EXACT_KEY));
            }
        }

        // Source 3 — exact UTR.
        if (ledger.getUtr() != null) {
            for (CanonicalRecord g : filterAll(ledger, gatewayPool.findByUtr(ledger.getUtr()), filter)) {
                candidates.add(new CandidatePair(ledger, g, 0.90, PairingMethod.UTR_MATCH));
            }
        }

        return candidates;
    }

    private List<CanonicalRecord> filterAll(CanonicalRecord ledger,
                                            List<CanonicalRecord> gatewayRecords,
                                            CandidateFilter filter) {
        List<CanonicalRecord> survivors = new ArrayList<>();
        for (CanonicalRecord g : gatewayRecords) {
            if (filter.isValidCandidate(ledger, g)) {
                survivors.add(g);
            }
        }
        return survivors;
    }
}
