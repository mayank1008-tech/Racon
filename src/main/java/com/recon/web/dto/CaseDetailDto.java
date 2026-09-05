package com.recon.web.dto;

import java.util.List;
import java.util.Map;

/**
 * Everything known about one exception case: the three source rows, the checks that ran, the
 * settlement group it belongs to, and — last, and clearly separated — the AI's commentary.
 *
 * <p><b>The field order here is the argument.</b> Deterministic facts come first and the
 * {@link AiCommentDto} comes last, because the AI layer cannot change a verdict and the payload
 * should not let a UI accidentally imply otherwise. A reviewer who ignores {@code ai} entirely
 * still has the complete case: which rows were paired, by what method, at what confidence,
 * which checks passed, which failed, and by how much.
 *
 * <p>{@code aiOmittedReason} exists so an absent explanation is never ambiguous. There is a real
 * difference between "no key configured", "outside the top N by impact", and "the call failed",
 * and a UI that rendered all three as an empty box would be hiding the third.
 */
public record CaseDetailDto(String caseId,
                            String kind,
                            String orderId,
                            String hop1Status,
                            String hop2Status,
                            String combinedStatus,
                            String orphanType,
                            String orphanDescription,
                            long impactPaise,
                            String impactDisplay,
                            String impactBasis,
                            List<String> codes,
                            RecordDto ledger,
                            RecordDto gateway,
                            RecordDto bank,
                            PairingDto hop1Pairing,
                            PairingDto hop2Pairing,
                            SettlementGroupDto settlementGroup,
                            List<EvidenceDto> hop1Evidence,
                            List<EvidenceDto> hop2Evidence,
                            String hop1Note,
                            String hop2Note,
                            GroundTruthDto groundTruth,
                            AiCommentDto ai,
                            String aiOmittedReason) {

    /**
     * How two records came to be considered a pair. Confidence and method are shown rather than
     * hidden: a 1.00 exact-key match and a 0.62 fuzzy amount/date match are both "matched", and
     * a reviewer deciding whether to trust a downstream arithmetic failure needs to know which
     * one they are looking at.
     */
    public record PairingDto(boolean paired,
                             String method,
                             double confidence,
                             List<String> flags) {
    }

    /**
     * The settlement batch a case sits in. Present for Hop 2 cases; a batch that is short by a
     * few paise is a property of the group, not of any one member, so the member view alone
     * cannot explain it.
     */
    public record SettlementGroupDto(String settlementId,
                                     int memberCount,
                                     int unreconciledCount,
                                     String expectedAmount,
                                     String refundSumInBatch,
                                     String expectedSettlementDate,
                                     boolean expectedDateDerived,
                                     String utr,
                                     boolean conflictingUtrs) {
    }

    /**
     * One check's finding. {@code details} is passed through as-is — expected, actual, delta,
     * notes — because the check already recorded exactly what it compared, and re-summarising
     * it here would lose the audit trail that makes the verdict defensible.
     */
    public record EvidenceDto(String type,
                              String category,
                              Map<String, Object> details) {
    }

    /**
     * The labelled expectation for this row, when the feed is the labelled demo batch. Shown on
     * the case detail so accuracy is verifiable case by case rather than only in aggregate — a
     * judge can open a row and see what was seeded, what the engine said, and whether that
     * counted as a hit.
     */
    public record GroundTruthDto(boolean labelled,
                                 String expectedDescription,
                                 List<String> acceptableCodes,
                                 String verdict) {
    }

    /** The AI's commentary. Advisory throughout: nothing here participates in a verdict. */
    public record AiCommentDto(String reviewStatus,
                               String severity,
                               String rootCauseCategory,
                               String explanation,
                               String recommendedAction,
                               String financialImpactNote) {
    }
}
