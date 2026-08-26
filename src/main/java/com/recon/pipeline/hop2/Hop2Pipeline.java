package com.recon.pipeline.hop2;

import com.recon.config.ReconConfig;
import com.recon.matching.hop2.Hop2CandidateFilter;
import com.recon.matching.hop2.Hop2CandidateGenerator;
import com.recon.matching.hop2.Hop2GlobalAssigner;
import com.recon.matching.hop2.Hop2OrphanDetector;
import com.recon.matching.hop2.SettlementGrouper;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.PairingResult;
import com.recon.model.RefundLinkage;
import com.recon.model.SourcePool;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop2.CombinedResult;
import com.recon.model.hop2.Hop2OrphanResult;
import com.recon.model.hop2.Hop2Result;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.SettlementGrouping;
import com.recon.model.hop2.SettlementPairing;
import com.recon.model.hop2.UnbatchedRecordResult;
import com.recon.model.hop2.enums.Hop2Status;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.validation.hop2.CombinedStatusAssigner;
import com.recon.validation.hop2.Hop2StatusAssigner;
import com.recon.validation.hop2.Hop2ValidationEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Orchestrates the full Hop 2 (Gateway Settlement Group → Bank Statement):
 * group → pair → detect bank orphans → validate → assign status → combine with
 * Hop 1 (Steps 2.5 – 2.10). Mirrors {@link com.recon.pipeline.hop1.Hop1Pipeline
 * Hop1Pipeline}.
 *
 * <p><b>Hop 2 has no input file of its own.</b> Its left-hand side is Hop 1's own
 * output: the gateway records Hop 1 paired, bucketed by {@code settlement_id}. That
 * is what makes settlement <b>Many:1</b> — N gateway captures are paid out as one
 * bank credit, so the batch total, not any individual row, is what the bank can be
 * compared against.
 *
 * <p>Dependency Inversion throughout: every collaborator is an injected
 * abstraction/component, so the pipeline is unit-testable and the matching /
 * validation strategies are swappable.
 */
public class Hop2Pipeline {

    private static final Logger log = LoggerFactory.getLogger(Hop2Pipeline.class);

    private final SettlementGrouper settlementGrouper;
    private final Hop2CandidateGenerator candidateGenerator;
    private final Hop2GlobalAssigner globalAssigner;
    private final Hop2OrphanDetector orphanDetector;
    private final Hop2ValidationEngine validationEngine;
    private final Hop2StatusAssigner statusAssigner;
    private final CombinedStatusAssigner combinedStatusAssigner;

    public Hop2Pipeline(SettlementGrouper settlementGrouper,
                        Hop2CandidateGenerator candidateGenerator,
                        Hop2GlobalAssigner globalAssigner,
                        Hop2OrphanDetector orphanDetector,
                        Hop2ValidationEngine validationEngine,
                        Hop2StatusAssigner statusAssigner,
                        CombinedStatusAssigner combinedStatusAssigner) {
        this.settlementGrouper = settlementGrouper;
        this.candidateGenerator = candidateGenerator;
        this.globalAssigner = globalAssigner;
        this.orphanDetector = orphanDetector;
        this.validationEngine = validationEngine;
        this.statusAssigner = statusAssigner;
        this.combinedStatusAssigner = combinedStatusAssigner;
    }

    /**
     * Run Hop 2.
     *
     * @param hop1Report     the completed Hop 1 run — supplies the paired gateway
     *                       records that Step 2.5 groups, and the Hop 1 statuses that
     *                       Step 2.10 joins against
     * @param gatewayLinkage gateway refund linkage (Step 1.6) — drives
     *                       {@code refunds_in_batch} and Check 1b's refund netting
     * @param bankPool       BANK_STATEMENT pool (already validated + indexed)
     * @param currentDate    "today" for this run, used by Step 2.8's PENDING /
     *                       OVERDUE / MISSING thresholds. Passed in rather than read
     *                       from the clock so a report is reproducible.
     * @param config         Hop 2 configuration
     */
    public Hop2Report run(Hop1Report hop1Report,
                          RefundLinkage gatewayLinkage,
                          SourcePool bankPool,
                          LocalDate currentDate,
                          ReconConfig config) {

        log.info("=== Hop 2 start: {} Hop 1 results, bank='{}' ({} records), currentDate={} ===",
                hop1Report.getResults().size(),
                bankPool.getSourceName(), bankPool.getRecords().size(), currentDate);

        // Step 2.5 — settlement grouping.
        SettlementGrouping grouping = settlementGrouper.group(hop1Report, gatewayLinkage, config);
        List<SettlementGroup> groups = grouping.getGroups();

        // The filter owns the definition of "bank credit line" and the credit-only
        // amount frequency table that Attempt 3's uniqueness multiplier needs.
        Hop2CandidateFilter filter = Hop2CandidateFilter.forBankPool(bankPool);

        // Step 2.6 Stage A — candidate generation per settlement group.
        List<SettlementCandidatePair> allCandidates = new ArrayList<>();
        for (SettlementGroup group : groups) {
            allCandidates.addAll(candidateGenerator.generate(group, bankPool, filter, config));
        }
        log.info("Stage A: generated {} candidate pairs across {} settlement groups",
                allCandidates.size(), groups.size());

        // Step 2.6 Stage B — global optimal assignment, consuming bank credits.
        Map<SettlementGroup, SettlementPairing> pairings =
                globalAssigner.assign(allCandidates, groups, config);

        // Step 2.9 — bank orphan detection.
        List<Hop2OrphanResult> orphans = orphanDetector.detect(bankPool, pairings.values());

        // Steps 2.7 + 2.8 — validate every paired group, assign a status to all.
        List<Hop2Result> results = new ArrayList<>(groups.size());
        for (SettlementGroup group : groups) {
            results.add(evaluate(pairings.get(group), currentDate, config));
        }

        // Step 2.8 (record-level) — the captures the gateway says are awaiting a payout
        // batch. No group ever existed for them, so each is judged on its own age.
        List<UnbatchedRecordResult> unbatchedResults =
                new ArrayList<>(grouping.getUnbatched().size());
        for (CanonicalRecord record : grouping.getUnbatched()) {
            unbatchedResults.add(statusAssigner.assignUnbatched(record, currentDate, config));
        }

        // Step 2.10 — join both hops back at record level.
        List<CombinedResult> combinedResults =
                combine(hop1Report, groups, results, unbatchedResults, grouping.getUngrouped());

        Hop2Report report = new Hop2Report(results, unbatchedResults,
                grouping.getUngrouped(), orphans, combinedResults);
        log.info("=== Hop 2 done: matchRate={} (clean={}, pending={}, overdue={}, exception={}), "
                        + "unbatched={}, ungroupable={}, bankOrphans={} ===",
                String.format("%.2f%%", report.getMatchRate() * 100),
                report.getCleanCount(), report.getPendingCount(), report.getOverdueCount(),
                report.getExceptionCount(), report.getUnbatchedCount(),
                report.getUngroupableCount(), orphans.size());
        return report;
    }

    private Hop2Result evaluate(SettlementPairing pairing, LocalDate currentDate, ReconConfig config) {
        if (!pairing.isPaired()) {
            // Nothing to validate against; Step 2.8 decides PENDING / OVERDUE /
            // EXCEPTION purely from how overdue the expected payout is.
            return statusAssigner.assign(pairing, List.of(), currentDate, config);
        }
        List<Evidence> evidence = validationEngine.validate(
                pairing.getGroup(), pairing.getBankRecord(), config);
        return statusAssigner.assign(pairing, evidence, currentDate, config);
    }

    /**
     * Step 2.10 — fan each group's verdict back out to its member records and join it
     * with that record's Hop 1 status.
     *
     * <p>Every Hop 1 result produces exactly one {@link CombinedResult}, including
     * Hop 1 UNMATCHED records: they have no gateway row, so Hop 2 never saw them and
     * they carry {@code NOT_APPLICABLE}. Dropping them would let the combined
     * distribution understate the number of unreconciled records.
     */
    private List<CombinedResult> combine(Hop1Report hop1Report,
                                         List<SettlementGroup> groups,
                                         List<Hop2Result> results,
                                         List<UnbatchedRecordResult> unbatchedResults,
                                         List<CanonicalRecord> ungroupable) {

        // Identity-keyed: two gateway rows can be field-for-field equal and still be
        // distinct records, and CanonicalRecord keeps JVM identity equality.
        Map<CanonicalRecord, Hop2Status> hop2StatusByGateway = new IdentityHashMap<>();
        Map<CanonicalRecord, String> settlementIdByGateway = new IdentityHashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            SettlementGroup group = groups.get(i);
            Hop2Status status = results.get(i).getStatus();
            for (CanonicalRecord member : group.getMembers()) {
                hop2StatusByGateway.put(member, status);
                settlementIdByGateway.put(member, group.getSettlementId());
            }
        }

        // Each unbatched capture carries its own verdict — no settlement_id is recorded
        // for it, because a placeholder token is not one.
        for (UnbatchedRecordResult unbatched : unbatchedResults) {
            hop2StatusByGateway.put(unbatched.getGatewayRecord(), unbatched.getStatus());
        }

        // One shared verdict for every ungroupable record — see
        // Hop2StatusAssigner.assignUngroupable().
        Hop2Status ungroupableStatus = statusAssigner.assignUngroupable().getStatus();
        for (CanonicalRecord record : ungroupable) {
            hop2StatusByGateway.put(record, ungroupableStatus);
        }

        List<CombinedResult> combined = new ArrayList<>(hop1Report.getResults().size());
        for (Hop1Result hop1Result : hop1Report.getResults()) {
            PairingResult pairing = hop1Result.getPairing();
            CanonicalRecord gateway = (pairing == null || !pairing.isPaired())
                    ? null
                    : pairing.getGatewayRecord();
            Hop2Status hop2Status = (gateway == null)
                    ? Hop2Status.NOT_APPLICABLE
                    : hop2StatusByGateway.getOrDefault(gateway, Hop2Status.NOT_APPLICABLE);
            String settlementId = (gateway == null) ? null : settlementIdByGateway.get(gateway);
            combined.add(new CombinedResult(gateway, settlementId,
                    hop1Result.getStatus(), hop2Status,
                    combinedStatusAssigner.assign(hop1Result.getStatus(), hop2Status)));
        }
        return combined;
    }
}
