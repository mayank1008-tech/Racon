package com.recon.web.dto;

import java.util.List;

/**
 * One row of the exception queue — the "honest exception list" the track asks for, in the form
 * a human would triage it.
 *
 * <p>Ordered by {@code impactPaise} descending, which is the whole point of the queue: with a
 * finite morning, the reviewer wants the largest unresolved amount first, not the lowest row
 * number. {@code impactBasis} travels with the amount so the figure is auditable — an impact
 * with no stated derivation is a number the reader has to trust, and the codes underneath are
 * exactly what they would be checking it against.
 *
 * <p>Kept flat and small on purpose: the queue is a list view. Everything needed to explain a
 * case — the three source rows, the evidence, the AI commentary — lives in
 * {@link CaseDetailDto} and is fetched only when a row is opened.
 */
public record ExceptionRowDto(String caseId,
                              String kind,
                              String orderId,
                              String settlementId,
                              String sourceName,
                              int sourceRowNumber,
                              String transactionDate,
                              String amountDisplay,
                              long impactPaise,
                              String impactDisplay,
                              String impactBasis,
                              List<String> codes,
                              String hop1Status,
                              String combinedStatus,
                              String aiReviewStatus,
                              String aiSeverity,
                              boolean seededAnomaly) {
}
