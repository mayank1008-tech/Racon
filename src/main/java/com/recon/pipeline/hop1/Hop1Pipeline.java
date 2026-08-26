package com.recon.pipeline.hop1;

import com.recon.config.ReconConfig;
import com.recon.matching.GlobalAssigner;
import com.recon.matching.hop1.CandidateFilter;
import com.recon.matching.hop1.CandidateGenerator;
import com.recon.matching.hop1.OrphanDetector;
import com.recon.model.CandidatePair;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.PairingResult;
import com.recon.model.RefundLinkage;
import com.recon.model.SourcePool;
import com.recon.model.TransactionGroup;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.OrphanResult;
import com.recon.validation.hop1.StatusAssigner;
import com.recon.validation.hop1.ValidationEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Orchestrates the full Hop 1 (Ledger → Gateway): pair → detect orphans →
 * validate → assign status (Steps 2.1 – 2.4).
 *
 * <p>Dependency Inversion throughout: every collaborator is an injected
 * abstraction/component, so the pipeline is trivially unit-testable and the
 * matching/validation strategies are swappable.
 */
public class Hop1Pipeline {

    private static final Logger log = LoggerFactory.getLogger(Hop1Pipeline.class);

    private final CandidateGenerator candidateGenerator;
    private final GlobalAssigner globalAssigner;
    private final OrphanDetector orphanDetector;
    private final ValidationEngine validationEngine;
    private final StatusAssigner statusAssigner;

    public Hop1Pipeline(CandidateGenerator candidateGenerator,
                        GlobalAssigner globalAssigner,
                        OrphanDetector orphanDetector,
                        ValidationEngine validationEngine,
                        StatusAssigner statusAssigner) {
        this.candidateGenerator = candidateGenerator;
        this.globalAssigner = globalAssigner;
        this.orphanDetector = orphanDetector;
        this.validationEngine = validationEngine;
        this.statusAssigner = statusAssigner;
    }

    /**
     * Run Hop 1.
     *
     * @param ledgerPool     INTERNAL_LEDGER pool (already validated + indexed)
     * @param gatewayPool    PAYMENT_GATEWAY pool (already validated + indexed)
     * @param gatewayLinkage gateway refund linkage (Step 1.6) — drives the
     *                       universal pre-filter's linked-child rejection and the
     *                       refund-aware validation checks
     * @param config         Hop 1 configuration
     */
    public Hop1Report run(SourcePool ledgerPool,
                          SourcePool gatewayPool,
                          RefundLinkage gatewayLinkage,
                          ReconConfig config) {

        log.info("=== Hop 1 start: ledger='{}' ({} records), gateway='{}' ({} records) ===",
                ledgerPool.getSourceName(), ledgerPool.getRecords().size(),
                gatewayPool.getSourceName(), gatewayPool.getRecords().size());

        CandidateFilter filter = new CandidateFilter(gatewayLinkage);

        // Stage A — candidate generation across all ledger records.
        // We iterate the ledger's primary captures (records that enter matching).
        List<CanonicalRecord> ledgerRecords = ledgerPool.getRecords();
        List<CandidatePair> allCandidates = new ArrayList<>();
        for (CanonicalRecord ledger : ledgerRecords) {
            allCandidates.addAll(
                    candidateGenerator.generate(ledger, gatewayPool, filter, config));
        }
        log.info("Stage A: generated {} candidate pairs across {} ledger records",
                allCandidates.size(), ledgerRecords.size());

        // Stage B — global optimal assignment.
        Map<CanonicalRecord, PairingResult> pairings =
                globalAssigner.assign(allCandidates, ledgerRecords);

        // Step 2.2 — reverse orphan detection.
        List<OrphanResult> orphans = orphanDetector.detect(gatewayPool, pairings.values(), gatewayLinkage);

        // Steps 2.3 + 2.4 — validate every paired record, assign status to all.
        List<Hop1Result> results = new ArrayList<>(ledgerRecords.size());
        for (CanonicalRecord ledger : ledgerRecords) {
            PairingResult pairing = pairings.get(ledger);
            Hop1Result result = evaluate(pairing, gatewayLinkage, config);
            results.add(result);
        }

        Hop1Report report = new Hop1Report(results, orphans);
        log.info("=== Hop 1 done: matchRate={} (clean={}, exception={}, unmatched={}), orphans={} ===",
                String.format("%.2f%%", report.getMatchRate() * 100),
                report.getCleanCount(), report.getExceptionCount(),
                report.getUnmatchedCount(), orphans.size());
        return report;
    }

    private Hop1Result evaluate(PairingResult pairing, RefundLinkage gatewayLinkage, ReconConfig config) {
        if (!pairing.isPaired()) {
            // No validation possible; status assigner emits UNMATCHED.
            return statusAssigner.assign(pairing, List.of(), null);
        }
        TransactionGroup gatewayGroup = (gatewayLinkage == null)
                ? null
                : gatewayLinkage.getGroupForCapture(pairing.getGatewayRecord());

        List<Evidence> evidence = validationEngine.validate(
                pairing.getLedgerRecord(), pairing.getGatewayRecord(), gatewayGroup, config);

        return statusAssigner.assign(pairing, evidence, gatewayGroup);
    }
}
