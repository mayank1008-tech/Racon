package com.recon.ai;

import com.recon.ai.model.ExceptionCase;
import com.recon.ai.model.ExceptionCaseKind;
import com.recon.model.CanonicalRecord;
import com.recon.model.PairingResult;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.OrphanResult;
import com.recon.model.hop2.CombinedResult;
import com.recon.model.hop2.Hop2OrphanResult;
import com.recon.model.hop2.Hop2Result;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.SettlementPairing;
import com.recon.model.hop2.UnbatchedRecordResult;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Report;
import com.recon.validation.hop2.Hop2StatusAssigner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 *ExceptionCase factory
 */
@Component
public class  ExceptionCaseAssembler {

    private static final Logger log = LoggerFactory.getLogger(ExceptionCaseAssembler.class);

    /**
     * Ranking: biggest financialImpact first, then a chain of tiebreaks deep enough that no two
     * distinct cases can compare equal.
     */
    public static final Comparator<ExceptionCase> BY_FINANCIAL_IMPACT =
            Comparator.comparingLong(ExceptionCase::getFinancialImpactPaise).reversed()
                    .thenComparingInt(ExceptionCaseAssembler::combinedStatusRank)
                    .thenComparing(ExceptionCase::getSortSourceName)
                    .thenComparingInt(ExceptionCase::getSortRowNumber)
                    .thenComparingInt(c -> c.getKind().ordinal());

    private final FinancialImpactCalculator impactCalculator;
    private final Hop2StatusAssigner hop2StatusAssigner;

    /**
     * @param hop2StatusAssigner injected only to read back its canonical ungroupable
     *                           verdict ({@code NO_SETTLEMENT_ID} plus its wording). A
     *                           record with no {@code settlement_id} never joins a group,
     *                           so no {@code Hop2Result} exists for it in the report; asking
     *                           the assigner is how those cases get the same exception code
     *                           and the same sentence the rest of the pipeline uses, instead
     *                           of a third hand-copied duplicate of it.
     */
    public ExceptionCaseAssembler(FinancialImpactCalculator impactCalculator,
                                  Hop2StatusAssigner hop2StatusAssigner) {
        this.impactCalculator = impactCalculator;
        this.hop2StatusAssigner = hop2StatusAssigner;
    }

    /** Null-safe rank for the tiebreak; a case outside Step 2.10 sorts after every status. */
    private static int combinedStatusRank(ExceptionCase c) {
        CombinedStatus status = c.getCombinedStatus();
        return (status == null) ? CombinedStatus.values().length : status.ordinal();
    }

    /**
     * Every exception case in both reports, ranked by {@link #BY_FINANCIAL_IMPACT}.
     *
     * @return a new list; never null, empty when the run was completely clean
     */
    public List<ExceptionCase> assemble(Hop1Report hop1Report, Hop2Report hop2Report) {
        List<ExceptionCase> cases = new ArrayList<>();

        Map<String, Hop2Result> resultBySettlementId = indexBySettlementId(hop2Report);
        Map<CanonicalRecord, UnbatchedRecordResult> unbatchedByGateway = indexUnbatched(hop2Report);
        Set<CanonicalRecord> ungroupable = identitySetOf(hop2Report.getUngroupableRecords());

        addNonReconciledRecords(cases, hop1Report, hop2Report,
                resultBySettlementId, unbatchedByGateway, ungroupable);
        addGatewayOrphans(cases, hop1Report);
        addBankOrphans(cases, hop2Report);

        // Impact second, ranking third: the rules read a case's own evidence and statuses,
        // so the case has to exist before it can be sized.
        List<ExceptionCase> sized = new ArrayList<>(cases.size());
        for (ExceptionCase c : cases) {
            FinancialImpactCalculator.Impact impact = impactCalculator.compute(c);
            sized.add(c.withImpact(impact.paise(), impact.basis()));
        }
        sized.sort(BY_FINANCIAL_IMPACT);
        return sized;
    }

    /**
     * Source 1 - Add non recon records
     */
    private void addNonReconciledRecords(List<ExceptionCase> cases,
                                         Hop1Report hop1Report,
                                         Hop2Report hop2Report,
                                         Map<String, Hop2Result> resultBySettlementId,
                                         Map<CanonicalRecord, UnbatchedRecordResult> unbatchedByGateway,
                                         Set<CanonicalRecord> ungroupable) {
        List<Hop1Result> hop1Results = hop1Report.getResults();
        List<CombinedResult> combinedResults = hop2Report.getCombinedResults();

        if (hop1Results.size() != combinedResults.size()) {
            log.warn("Hop 1 results ({}) and combined results ({}) differ in size; "
                            + "Phase 3 will assemble only the overlapping prefix",
                    hop1Results.size(), combinedResults.size());
        }
        int count = Math.min(hop1Results.size(), combinedResults.size());

        for (int i = 0; i < count; i++) {
            CombinedResult combined = combinedResults.get(i);
            if (combined.getCombinedStatus().isReconciled()) {
                continue;
            }
            Hop1Result hop1Result = hop1Results.get(i);
            cases.add(buildRecordCase(hop1Result, combined,
                    resultBySettlementId, unbatchedByGateway, ungroupable));
        }
    }

    private ExceptionCase buildRecordCase(Hop1Result hop1Result,
                                          CombinedResult combined,
                                          Map<String, Hop2Result> resultBySettlementId,
                                          Map<CanonicalRecord, UnbatchedRecordResult> unbatchedByGateway,
                                          Set<CanonicalRecord> ungroupable) {
        PairingResult pairing = hop1Result.getPairing();
        CanonicalRecord ledger = (pairing == null) ? null : pairing.getLedgerRecord();
        CanonicalRecord gateway = combined.getGatewayRecord();

        ExceptionCase.Builder builder = ExceptionCase
                .builder(ExceptionCaseKind.NON_RECONCILED_RECORD, caseIdOf(gateway, ledger))
                .ledgerRecord(ledger)
                .gatewayRecord(gateway)
                .hop1Status(combined.getHop1Status())
                .hop2Status(combined.getHop2Status())
                .combinedStatus(combined.getCombinedStatus())
                .hop1Exceptions(hop1Result.getExceptions())
                .hop1Evidence(hop1Result.getAllEvidence())
                .hop1Note(hop1Result.getNote());

        if (pairing != null) {
            builder.hop1Pairing(pairing.getMethod(), pairing.getPairingConfidence());
        }

        attachHop2Context(builder, combined, gateway,
                resultBySettlementId, unbatchedByGateway, ungroupable);
        return builder.build();
    }

    /**
     * Attach whatever Hop 2 knows about this record. Four mutually exclusive situations, in
     * the order Hop 2 itself distinguishes them:
     *
     * <ul>
     *   <li>the record is in a settlement group — take the group's verdict, evidence and
     *       note, which are batch-level facts;</li>
     *   <li>the gateway said "no batch yet" — take that record's own per-record verdict;</li>
     *   <li>the record has no {@code settlement_id} at all — take the assigner's shared
     *       ungroupable verdict;</li>
     *   <li>none of the above (a Hop 1 UNMATCHED record has no gateway row to settle) —
     *       leave the Hop 2 side empty rather than invent a verdict.</li>
     * </ul>
     */
    private void attachHop2Context(ExceptionCase.Builder builder,
                                   CombinedResult combined,
                                   CanonicalRecord gateway,
                                   Map<String, Hop2Result> resultBySettlementId,
                                   Map<CanonicalRecord, UnbatchedRecordResult> unbatchedByGateway,
                                   Set<CanonicalRecord> ungroupable) {
        Hop2Result groupResult = (combined.getSettlementId() == null)
                ? null
                : resultBySettlementId.get(combined.getSettlementId());
        if (groupResult != null) {
            SettlementPairing settlementPairing = groupResult.getPairing();
            SettlementGroup group = groupResult.getGroup();
            builder.settlementGroup(group)
                    .hop2Exceptions(groupResult.getExceptions())
                    .hop2Evidence(groupResult.getAllEvidence())
                    .hop2Note(groupResult.getNote());
            if (settlementPairing != null) {
                builder.bankRecord(settlementPairing.getBankRecord())
                        .hop2Pairing(settlementPairing.getMethod(),
                                settlementPairing.getPairingConfidence());
            }
            return;
        }

        if (gateway != null) {
            UnbatchedRecordResult unbatched = unbatchedByGateway.get(gateway);
            if (unbatched != null) {
                // May be null when the capture is still inside its normal window — a
                // record awaiting settlement is not itself an exception, and forcing a
                // code onto it would report routine traffic as a break.
                Hop2Exception exception = unbatched.getException();
                builder.hop2Exceptions(exception == null ? List.of() : List.of(exception))
                        .hop2Note(unbatched.getNote());
                return;
            }
            if (ungroupable.contains(gateway)) {
                Hop2Result ungroupableVerdict = hop2StatusAssigner.assignUngroupable();
                builder.hop2Exceptions(ungroupableVerdict.getExceptions())
                        .hop2Evidence(ungroupableVerdict.getAllEvidence())
                        .hop2Note(ungroupableVerdict.getNote());
            }
        }
    }

    /** Source 2 — gateway rows Hop 1 could not pair (Step 2.2). */
    private void addGatewayOrphans(List<ExceptionCase> cases, Hop1Report hop1Report) {
        for (OrphanResult orphan : hop1Report.getOrphans()) {
            CanonicalRecord gateway = orphan.getGatewayRecord();
            cases.add(ExceptionCase
                    .builder(ExceptionCaseKind.GATEWAY_ORPHAN, caseIdOf(gateway, null))
                    .gatewayRecord(gateway)
                    .orphanType(orphan.getType())
                    .orphanDescription(orphan.getDescription())
                    // No statuses: an orphan was never given a Hop 1 status or a Step 2.10
                    // verdict, and stamping one on here would be Phase 3 inventing a
                    // deterministic result rather than reporting one.
                    .build());
        }
    }

    /** Source 3 — bank credits no settlement group claimed (Step 2.9). */
    private void addBankOrphans(List<ExceptionCase> cases, Hop2Report hop2Report) {
        for (Hop2OrphanResult orphan : hop2Report.getOrphans()) {
            CanonicalRecord bank = orphan.getBankRecord();
            cases.add(ExceptionCase
                    .builder(ExceptionCaseKind.BANK_ORPHAN, caseIdOf(bank, null))
                    .bankRecord(bank)
                    .hop2Exceptions(List.of(orphan.getType()))
                    .orphanDescription(orphan.getDescription())
                    .build());
        }
    }

    /**
     * {@code <source>#<row>} from the first available record — the coordinates a reader
     * needs to open the file and look at the row. Derived from the input's own numbering,
     * so it is identical across runs and meaningful across datasets.
     */
    private String caseIdOf(CanonicalRecord primary, CanonicalRecord fallback) {
        CanonicalRecord record = (primary != null) ? primary : fallback;
        if (record == null) {
            return "unknown#0";
        }
        String source = (record.getSourceName() == null) ? "unknown" : record.getSourceName();
        return source + "#" + record.getSourceRowNumber();
    }

    /**
     * {@code settlementId -> Hop2Result}. A {@link LinkedHashMap} so iteration, if anything
     * ever needs it, follows the report's own group order rather than a hash order.
     */
    private Map<String, Hop2Result> indexBySettlementId(Hop2Report hop2Report) {
        Map<String, Hop2Result> index = new LinkedHashMap<>();
        for (Hop2Result result : hop2Report.getResults()) {
            SettlementGroup group = result.getGroup();
            if (group != null && group.getSettlementId() != null) {
                index.putIfAbsent(group.getSettlementId(), result);
            }
        }
        return index;
    }

    /**
     * Identity-keyed, matching {@code Hop2Pipeline.combine}: two gateway rows can be
     * field-for-field equal and still be different records, and {@code CanonicalRecord}
     * keeps JVM identity equality on purpose.
     */
    private Map<CanonicalRecord, UnbatchedRecordResult> indexUnbatched(Hop2Report hop2Report) {
        Map<CanonicalRecord, UnbatchedRecordResult> index = new IdentityHashMap<>();
        for (UnbatchedRecordResult result : hop2Report.getUnbatchedResults()) {
            index.put(result.getGatewayRecord(), result);
        }
        return index;
    }

    /** Identity-based set, for the same reason as {@link #indexUnbatched}. */
    private Set<CanonicalRecord> identitySetOf(List<CanonicalRecord> records) {
        Set<CanonicalRecord> set = Collections.newSetFromMap(new IdentityHashMap<>());
        set.addAll(records);
        return set;
    }
}
