package com.recon.eval;

import com.recon.ai.model.ExceptionCase;
import com.recon.model.CanonicalRecord;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop2.CombinedResult;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Report;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Scores the engine's exception detection against {@link GroundTruth} (Phase 4, measurement).
 *
 * <p>Reads finished reports and returns a separate {@link EvaluationReport}. Like the AI
 * layer, it cannot modify a verdict — there is no setter to reach. Measurement that could
 * alter what it measures would be worthless.
 *
 * <h2>How a row is scored</h2>
 * Scoring is per <b>distinct order id</b>, not per ledger row, so the scored count is
 * smaller than the record count on any feed containing refunds: a refund and the payment it
 * reverses share an order id and describe one commercial event, and a fault on either side
 * is one fault. Counting them twice would let a single seeded anomaly move the score by two
 * rows. The printed header says "distinct orders" for that reason.
 *
 * <p>For each order id:
 * <ol>
 *   <li>Collect the codes the engine reported for that row — Hop 1 exceptions, Hop 2
 *       exceptions, and the open-item status when it carries information a code does not
 *       (an unmatched row raises {@code MISSING_IN_GATEWAY}, which is already a code, but a
 *       {@code PENDING_SETTLEMENT} verdict may carry none).</li>
 *   <li>Look up the row's label. No label means the row is expected clean.</li>
 *   <li>Seeded and any acceptable code present → TP. Seeded and flagged, but no acceptable
 *       code → MISDIAGNOSED, counted as a miss. Seeded and not flagged → MISSED. Clean and
 *       flagged → FP. Clean and not flagged → TN.</li>
 * </ol>
 *
 * <h2>Two scoring rules worth defending</h2>
 * <p><b>Extra codes on a known-bad row are not false positives.</b> A row seeded with a
 * wrong TDS rate also fails the net-vs-contract check, because a wrong TDS necessarily
 * makes net wrong too. Both codes are correct findings about one fault. Counting the second
 * as a false positive would penalise the engine for being thorough, and would make the FP
 * count meaningless as the signal it is meant to be — "how often does this thing bother a
 * human about a good row".
 *
 * <p><b>A miss is a miss even when the engine flagged something.</b> The opposite temptation
 * is to accept any exception on a seeded row as a hit, which would inflate recall by
 * rewarding a flag for the wrong reason. MISDIAGNOSED is therefore folded into false
 * negatives for the arithmetic and surfaced separately for the reader, so precision and
 * recall stay honest while the report still distinguishes the two failure modes.
 */
@Component
public class ExceptionEvaluator {

    /**
     * Score a run. {@code cases} is the assembled open-item list — passed in rather than
     * recomputed so the evaluation scores exactly what the report and UI show.
     */
    public EvaluationReport evaluate(Hop1Report hop1Report,
                                     Hop2Report hop2Report,
                                     List<ExceptionCase> cases) {
        Map<String, Set<String>> flaggedByOrderId = collectFlaggedCodes(hop1Report, hop2Report, cases);
        List<String> ledgerOrderIds = ledgerOrderIds(hop1Report);

        if (ledgerOrderIds.isEmpty()) {
            return EvaluationReport.notApplicable("no ledger records in this run");
        }

        boolean anySeeded = ledgerOrderIds.stream().anyMatch(GroundTruth::isSeededAnomaly);
        if (!anySeeded) {
            return EvaluationReport.notApplicable(
                    "this feed contains none of the labelled seeded anomalies, so detection "
                            + "accuracy cannot be measured against it");
        }

        int tp = 0;
        int fn = 0;
        int fp = 0;
        int tn = 0;
        int misdiagnosed = 0;
        List<EvaluationReport.CaseOutcome> outcomes = new ArrayList<>();

        for (String orderId : ledgerOrderIds) {
            Set<String> actual = flaggedByOrderId.getOrDefault(orderId, Set.of());
            GroundTruth.Label label = GroundTruth.labelFor(orderId);
            boolean flagged = !actual.isEmpty();

            if (label == null) {
                if (flagged) {
                    fp++;
                    outcomes.add(outcome(orderId, hop1Report, null, actual,
                            EvaluationReport.Verdict.FALSE_POSITIVE));
                } else {
                    tn++;
                }
                continue;
            }

            boolean matched = actual.stream().anyMatch(label.acceptableCodes()::contains);
            if (matched) {
                tp++;
                outcomes.add(outcome(orderId, hop1Report, label, actual,
                        EvaluationReport.Verdict.TRUE_POSITIVE));
            } else if (flagged) {
                fn++;
                misdiagnosed++;
                outcomes.add(outcome(orderId, hop1Report, label, actual,
                        EvaluationReport.Verdict.MISDIAGNOSED));
            } else {
                fn++;
                outcomes.add(outcome(orderId, hop1Report, label, actual,
                        EvaluationReport.Verdict.MISSED));
            }
        }

        return new EvaluationReport(true, null, tp, fn, fp, tn, misdiagnosed, List.copyOf(outcomes));
    }

    /**
     * Every code the engine reported, keyed by ledger order id.
     *
     * <p>Built from the reports rather than from {@code cases} alone: a Hop 1 EXCEPTION whose
     * settlement later reconciled cleanly is a genuine finding that must count, and reading
     * only the open-item list would also fold in gateway and bank orphans, which have no
     * ledger row to score against.
     */
    private Map<String, Set<String>> collectFlaggedCodes(Hop1Report hop1Report,
                                                         Hop2Report hop2Report,
                                                         List<ExceptionCase> cases) {
        Map<String, Set<String>> byOrderId = new LinkedHashMap<>();

        for (Hop1Result result : hop1Report.getResults()) {
            String orderId = orderIdOf(result.getPairing() == null
                    ? null : result.getPairing().getLedgerRecord());
            if (orderId == null) {
                continue;
            }
            Set<String> codes = byOrderId.computeIfAbsent(orderId, k -> new LinkedHashSet<>());
            for (Hop1Exception e : result.getExceptions()) {
                codes.add(e.name());
            }
        }

        for (CombinedResult combined : hop2Report.getCombinedResults()) {
            String orderId = orderIdOf(combined.getGatewayRecord());
            if (orderId == null) {
                continue;
            }
            byOrderId.computeIfAbsent(orderId, k -> new LinkedHashSet<>());
        }

        // Hop 2 codes reach a row through the assembled cases, which already resolved each
        // record to its owning settlement group.
        for (ExceptionCase c : cases) {
            String orderId = orderIdOf(c.getLedgerRecord());
            if (orderId == null) {
                orderId = orderIdOf(c.getGatewayRecord());
            }
            if (orderId == null) {
                continue; // a bank orphan — no ledger row to attribute it to
            }
            Set<String> codes = byOrderId.computeIfAbsent(orderId, k -> new LinkedHashSet<>());
            for (Hop1Exception e : c.getHop1Exceptions()) {
                codes.add(e.name());
            }
            for (Hop2Exception e : c.getHop2Exceptions()) {
                codes.add(e.name());
            }
        }

        byOrderId.values().removeIf(Set::isEmpty);
        return byOrderId;
    }

    private List<String> ledgerOrderIds(Hop1Report hop1Report) {
        List<String> ids = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Hop1Result result : hop1Report.getResults()) {
            String orderId = orderIdOf(result.getPairing() == null
                    ? null : result.getPairing().getLedgerRecord());
            if (orderId != null && seen.add(orderId)) {
                ids.add(orderId);
            }
        }
        return ids;
    }

    private EvaluationReport.CaseOutcome outcome(String orderId,
                                                Hop1Report hop1Report,
                                                GroundTruth.Label label,
                                                Set<String> actual,
                                                EvaluationReport.Verdict verdict) {
        CanonicalRecord record = findLedgerRecord(hop1Report, orderId);
        return new EvaluationReport.CaseOutcome(
                orderId,
                record == null ? null : record.getSourceName(),
                record == null ? null : Integer.valueOf(record.getSourceRowNumber()),
                label == null ? "expected to reconcile cleanly" : label.description(),
                label == null ? List.of() : List.copyOf(label.acceptableCodes()),
                List.copyOf(actual),
                verdict);
    }

    private CanonicalRecord findLedgerRecord(Hop1Report hop1Report, String orderId) {
        for (Hop1Result result : hop1Report.getResults()) {
            CanonicalRecord ledger = result.getPairing() == null
                    ? null : result.getPairing().getLedgerRecord();
            if (ledger != null && orderId.equals(ledger.getOrderId())) {
                return ledger;
            }
        }
        return null;
    }

    private String orderIdOf(CanonicalRecord record) {
        if (record == null) {
            return null;
        }
        String orderId = record.getOrderId();
        return (orderId == null || orderId.isBlank()) ? null : orderId.trim();
    }
}
