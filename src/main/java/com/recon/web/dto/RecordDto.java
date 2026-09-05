package com.recon.web.dto;

import java.util.List;

/**
 * One canonical record, flattened for display side by side with its counterparts.
 *
 * <p>Money arrives as both paise ({@code Long}, nullable) and a formatted string. Both, because
 * they answer different questions: the string is what a reviewer reads, the paise is what they
 * would subtract to check a delta themselves. Nulls are preserved rather than defaulted to zero
 * — "this feed does not publish a TDS column" and "TDS was zero" are different facts, and
 * collapsing them would silently manufacture an arithmetic failure on a feed that simply never
 * carried the field.
 *
 * <p>{@code preMatchFlags} rides along because a duplicate or out-of-range date detected before
 * matching is the usual explanation for a surprising verdict downstream.
 */
public record RecordDto(String sourceName,
                        int rowNumber,
                        String orderId,
                        String paymentId,
                        String settlementId,
                        String utr,
                        Long grossAmountPaise,
                        String grossAmount,
                        Long netAmountPaise,
                        String netAmount,
                        String mdrFee,
                        String gstOnMdr,
                        String tdsDeducted,
                        String adjustmentAmount,
                        String currency,
                        String transactionDate,
                        String settlementDate,
                        String status,
                        String paymentMethod,
                        String transactionType,
                        String description,
                        String referencePaymentId,
                        List<String> preMatchFlags) {
}
