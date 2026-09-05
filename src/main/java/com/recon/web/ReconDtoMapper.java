package com.recon.web;

import com.recon.ai.model.AiCaseReview;
import com.recon.ai.model.AiExplanation;
import com.recon.ai.model.AiReviewReport;
import com.recon.ai.model.AiReviewStatus;
import com.recon.ai.model.ExceptionCase;
import com.recon.engine.ReconRun;
import com.recon.eval.EvaluationReport;
import com.recon.eval.GroundTruth;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.PairingMethod;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Report;
import com.recon.util.MoneyUtils;
import com.recon.web.dto.CaseDetailDto;
import com.recon.web.dto.ExceptionRowDto;
import com.recon.web.dto.RecordDto;
import com.recon.web.dto.SummaryDto;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Projects a finished {@link ReconRun} into the read-only DTOs the browser consumes.
 *
 * <p>One direction only. There is no DTO-to-model mapping anywhere in this class, and that is
 * deliberate rather than incidental: the browser cannot submit a verdict, override a status, or
 * annotate a case. The HTTP layer is a window onto a completed batch run, so the "Phase 3 can
 * only ADD" boundary the engine enforces structurally is not quietly reopened by a REST endpoint
 * that accepts a body.
 *
 * <p><b>Nulls are preserved.</b> Every {@code str}/{@code money} helper here returns null for
 * absent input rather than {@code "-"} or {@code 0}. A UI can render a dash; a DTO that invents
 * a zero has destroyed the distinction between "the gateway publishes no GST split" and "GST was
 * zero", which is exactly the distinction the UNAVAILABLE evidence codes exist to record.
 */
@Component
public class ReconDtoMapper {

    // ---------------------------------------------------------------- summary

    public SummaryDto toSummary(ReconRun run) {
        Hop1Report h1 = run.hop1Report();
        Hop2Report h2 = run.hop2Report();

        return new SummaryDto(
                run.runId(),
                str(run.referenceDate()),
                run.sources().stream()
                        .map(s -> new SummaryDto.SourceDto(s.sourceName(), s.sourceType(),
                                s.fileName(), s.fileFormat(), s.recordCount(), s.mappingStrategy()))
                        .toList(),
                toThroughput(run),
                new SummaryDto.HopDto(
                        h1.getTotalLedgerRecords(),
                        h1.getCleanCount(),
                        h1.getExceptionCount(),
                        h1.getUnmatchedCount(),
                        h1.getOrphans().size(),
                        h1.getMatchRate(),
                        enumCounts(h1.getStatusCounts())),
                new SummaryDto.Hop2Dto(
                        h2.getTotalGroups(),
                        h2.getTotalGroupedRecords(),
                        h2.getCleanCount(),
                        h2.getExceptionCount(),
                        h2.getPendingCount(),
                        h2.getOverdueCount(),
                        h2.getUnbatchedCount(),
                        h2.getUngroupableCount(),
                        h2.getOrphans().size(),
                        h2.getMatchRate(),
                        enumCounts(h2.getStatusCounts()),
                        enumCounts(h2.getCombinedStatusCounts())),
                toExposure(run.cases()),
                toAccuracy(run.evaluation()),
                toAiStatus(run.aiReport()));
    }

    private SummaryDto.ThroughputDto toThroughput(ReconRun run) {
        ReconRun.Timings t = run.timings();
        int records = run.totalRecords();
        long deterministic = t.ingestMs() + t.hop1Ms() + t.hop2Ms();
        return new SummaryDto.ThroughputDto(
                records, t.ingestMs(), t.hop1Ms(), t.hop2Ms(), t.aiMs(), t.evalMs(),
                deterministic, t.totalMs(), Math.round(t.recordsPerSecond(records)));
    }

    private SummaryDto.ExposureDto toExposure(List<ExceptionCase> cases) {
        long total = cases.stream().mapToLong(ExceptionCase::getFinancialImpactPaise).sum();
        long largest = cases.stream().mapToLong(ExceptionCase::getFinancialImpactPaise).max().orElse(0L);
        return new SummaryDto.ExposureDto(cases.size(), total,
                MoneyUtils.paiseToRupeeString(total), largest,
                MoneyUtils.paiseToRupeeString(largest));
    }

    private SummaryDto.AccuracyDto toAccuracy(EvaluationReport e) {
        if (!e.applicable()) {
            return new SummaryDto.AccuracyDto(false, e.inapplicableReason(),
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        return new SummaryDto.AccuracyDto(true, null,
                e.totalScored(), e.labelledAnomalies(), e.labelledClean(),
                e.truePositives(), e.falseNegatives(), e.falsePositives(), e.trueNegatives(),
                e.misdiagnosed(), e.precision(), e.recall(), e.f1(), e.accuracy());
    }

    private SummaryDto.AiStatusDto toAiStatus(AiReviewReport ai) {
        return new SummaryDto.AiStatusDto(
                ai.isAiReviewEnabled(),
                ai.isLlmConfigured(),
                ai.getModelName(),
                ai.getSkipReason(),
                ai.getCaseCount(),
                ai.getExplainedCount(),
                ai.getFailedCount(),
                ai.getBatchSummary() != null);
    }

    // -------------------------------------------------------- exception queue

    /**
     * The exception queue, in the order the engine ranked it (largest financial impact first).
     *
     * <p>The AI status per row comes from the review report rather than being recomputed, so a
     * row explained by the LLM and a row that fell outside the top-N are distinguishable in the
     * list without opening either.
     */
    public List<ExceptionRowDto> toExceptionRows(ReconRun run) {
        Map<String, AiCaseReview> reviews = reviewsByCaseId(run.aiReport());
        List<ExceptionRowDto> rows = new ArrayList<>(run.cases().size());
        for (ExceptionCase c : run.cases()) {
            AiCaseReview review = reviews.get(c.getCaseId());
            AiExplanation explanation = review == null ? null : review.getExplanation();
            CanonicalRecord primary = c.getPrimaryRecord();
            rows.add(new ExceptionRowDto(
                    c.getCaseId(),
                    c.getKind().name(),
                    orderIdOf(c),
                    settlementIdOf(c),
                    c.getSortSourceName(),
                    c.getSortRowNumber(),
                    primary == null ? null : str(primary.getTransactionDate()),
                    primary == null ? null : money(primary.getGrossAmount()),
                    c.getFinancialImpactPaise(),
                    MoneyUtils.paiseToRupeeString(c.getFinancialImpactPaise()),
                    c.getImpactBasis(),
                    codesOf(c),
                    name(c.getHop1Status()),
                    name(c.getCombinedStatus()),
                    review == null ? AiReviewStatus.NOT_REQUESTED.name() : review.getReviewStatus().name(),
                    explanation == null ? null : name(explanation.getSeverity()),
                    GroundTruth.isSeededAnomaly(orderIdOf(c))));
        }
        return rows;
    }

    // ----------------------------------------------------------- case detail

    public CaseDetailDto toCaseDetail(ReconRun run, ExceptionCase c) {
        AiCaseReview review = reviewsByCaseId(run.aiReport()).get(c.getCaseId());
        String orderId = orderIdOf(c);

        return new CaseDetailDto(
                c.getCaseId(),
                c.getKind().name(),
                orderId,
                name(c.getHop1Status()),
                name(c.getHop2Status()),
                name(c.getCombinedStatus()),
                name(c.getOrphanType()),
                c.getOrphanDescription(),
                c.getFinancialImpactPaise(),
                MoneyUtils.paiseToRupeeString(c.getFinancialImpactPaise()),
                c.getImpactBasis(),
                codesOf(c),
                toRecord(c.getLedgerRecord()),
                toRecord(c.getGatewayRecord()),
                toRecord(c.getBankRecord()),
                pairing(c.getHop1PairingMethod(), c.getHop1PairingConfidence()),
                pairing(c.getHop2PairingMethod(), c.getHop2PairingConfidence()),
                toSettlementGroup(c.getSettlementGroup()),
                toEvidence(c.getHop1Evidence()),
                toEvidence(c.getHop2Evidence()),
                c.getHop1Note(),
                c.getHop2Note(),
                toGroundTruth(run.evaluation(), orderId),
                toAiComment(review),
                aiOmittedReason(run.aiReport(), review));
    }

    /**
     * Why this case has no AI explanation, phrased for a reader rather than as a status code.
     *
     * <p>Three genuinely different situations reach an empty explanation, and a UI that showed
     * one blank box for all of them would be concealing the failure case. Returns null when an
     * explanation is present — the caller should show the explanation, not a reason.
     */
    private String aiOmittedReason(AiReviewReport ai, AiCaseReview review) {
        if (review != null && review.hasExplanation()) {
            return null;
        }
        if (!ai.isAiReviewEnabled()) {
            return "AI review is disabled for this run.";
        }
        if (!ai.isLlmConfigured()) {
            return ai.getSkipReason() != null ? ai.getSkipReason()
                    : "No LLM API key is configured, so no case was sent for explanation. "
                            + "Every verdict above was produced deterministically and is unaffected.";
        }
        if (review == null) {
            return "This case was outside the top " + ai.getRequestedCaseLimit()
                    + " by financial impact, so no explanation was requested for it.";
        }
        if (review.getReviewStatus() == AiReviewStatus.FAILED) {
            return "The explanation request for this case failed. The deterministic verdict above "
                    + "stands on its own.";
        }
        return "No explanation was generated for this case.";
    }

    private CaseDetailDto.AiCommentDto toAiComment(AiCaseReview review) {
        if (review == null || review.getExplanation() == null) {
            return null;
        }
        AiExplanation x = review.getExplanation();
        return new CaseDetailDto.AiCommentDto(
                review.getReviewStatus().name(),
                name(x.getSeverity()),
                name(x.getRootCauseCategory()),
                x.getExplanation(),
                x.getRecommendedAction(),
                x.getFinancialImpactNote());
    }

    private CaseDetailDto.GroundTruthDto toGroundTruth(EvaluationReport evaluation, String orderId) {
        GroundTruth.Label label = orderId == null ? null : GroundTruth.labelFor(orderId);
        if (label == null) {
            return new CaseDetailDto.GroundTruthDto(false, null, List.of(), null);
        }
        String verdict = evaluation.outcomes().stream()
                .filter(o -> orderId.equals(o.orderId()))
                .map(o -> o.verdict().name())
                .findFirst()
                .orElse(null);
        return new CaseDetailDto.GroundTruthDto(true, label.description(),
                List.copyOf(label.acceptableCodes()), verdict);
    }

    private CaseDetailDto.SettlementGroupDto toSettlementGroup(SettlementGroup g) {
        if (g == null) {
            return null;
        }
        return new CaseDetailDto.SettlementGroupDto(
                g.getSettlementId(),
                g.getRecordCount(),
                g.getUnreconciledCount(),
                money(g.getExpectedSettlementAmountPaise()),
                money(g.getRefundSumInBatchPaise()),
                str(g.getExpectedSettlementDate()),
                g.isExpectedDateDerived(),
                g.getUtr(),
                g.hasConflictingUtrs());
    }

    private List<CaseDetailDto.EvidenceDto> toEvidence(List<Evidence> evidence) {
        if (evidence == null) {
            return List.of();
        }
        return evidence.stream()
                .map(e -> new CaseDetailDto.EvidenceDto(
                        name(e.getType()), name(e.getCategory()), e.getDetails()))
                .toList();
    }

    // --------------------------------------------------------------- records

    public RecordDto toRecord(CanonicalRecord r) {
        if (r == null) {
            return null;
        }
        return new RecordDto(
                r.getSourceName(),
                r.getSourceRowNumber(),
                r.getOrderId(),
                r.getPaymentId(),
                r.getSettlementId(),
                r.getUtr(),
                r.getGrossAmount(),
                money(r.getGrossAmount()),
                r.getNetAmount(),
                money(r.getNetAmount()),
                money(r.getMdrFee()),
                money(r.getGstOnMdr()),
                money(r.getTdsDeducted()),
                money(r.getAdjustmentAmount()),
                r.getCurrency(),
                str(r.getTransactionDate()),
                str(r.getSettlementDate()),
                name(r.getStatus()),
                name(r.getPaymentMethod()),
                name(r.getTransactionType()),
                r.getDescription(),
                r.getReferencePaymentId(),
                r.getPreMatchFlags() == null ? List.of()
                        : r.getPreMatchFlags().stream().map(Enum::name).toList());
    }

    /**
     * How two records came to be paired.
     *
     * <p>{@code paired} is false for {@link PairingMethod#NONE} as well as for null. NONE
     * <i>is</i> the unpaired marker, so treating "method is present" as "matched" would report
     * every unmatched ledger row as paired by a method called NONE at confidence 0.00 — a
     * contradiction on screen, and the wrong one to hand a reviewer deciding whether to trust
     * a downstream verdict.
     *
     * <p>Flags are empty here because {@link ExceptionCase} does not carry the pairing's flag
     * set; the flags live on the Hop 1 {@code PairingResult}, which the case does not retain.
     * Left as an empty list rather than faked.
     */
    private CaseDetailDto.PairingDto pairing(PairingMethod method, double confidence) {
        boolean paired = method != null && method != PairingMethod.NONE;
        return new CaseDetailDto.PairingDto(paired, name(method), confidence, List.of());
    }

    // ---------------------------------------------------------------- shared

    private Map<String, AiCaseReview> reviewsByCaseId(AiReviewReport ai) {
        Map<String, AiCaseReview> byId = new LinkedHashMap<>();
        for (AiCaseReview review : ai.getCaseReviews()) {
            byId.put(review.getExceptionCase().getCaseId(), review);
        }
        return byId;
    }

    private List<String> codesOf(ExceptionCase c) {
        List<String> codes = new ArrayList<>();
        for (Hop1Exception e : c.getHop1Exceptions()) {
            codes.add(e.name());
        }
        for (Hop2Exception e : c.getHop2Exceptions()) {
            codes.add(e.name());
        }
        // An orphan carries no exception code of its own — its kind *is* the finding, so
        // surface it as one rather than showing a case with an empty code list.
        if (codes.isEmpty() && c.getOrphanType() != null) {
            codes.add(c.getOrphanType().name());
        }
        return codes;
    }

    private String orderIdOf(ExceptionCase c) {
        CanonicalRecord[] candidates = {c.getLedgerRecord(), c.getGatewayRecord(), c.getBankRecord()};
        for (CanonicalRecord r : candidates) {
            if (r != null && r.getOrderId() != null && !r.getOrderId().isBlank()) {
                return r.getOrderId().trim();
            }
        }
        return null;
    }

    private String settlementIdOf(ExceptionCase c) {
        if (c.getSettlementGroup() != null) {
            return c.getSettlementGroup().getSettlementId();
        }
        if (c.getGatewayRecord() != null) {
            return c.getGatewayRecord().getSettlementId();
        }
        return null;
    }

    private static String money(Long paise) {
        return paise == null ? null : MoneyUtils.paiseToRupeeString(paise);
    }

    private static String str(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static <E extends Enum<E>> Map<String, Integer> enumCounts(Map<E, Integer> counts) {
        Map<String, Integer> out = new LinkedHashMap<>();
        counts.forEach((k, v) -> out.put(k.name(), v));
        return out;
    }
}
