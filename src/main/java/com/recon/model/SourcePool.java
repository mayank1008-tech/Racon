package com.recon.model;

import com.recon.model.enums.SourceType;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * All canonical rows for one source, plus the deterministic indexes and
 * derived structures built in Step 1.5.
 *
 * <p>Determinism: every index is a {@link java.util.LinkedHashMap} (insertion
 * order) or {@link java.util.TreeMap} (key order), never a plain {@code HashMap}.
 * Indexes map a key to a {@code List} of records because an order_id / UTR can
 * legitimately have several rows (retry, refund).
 */
public class SourcePool {

    private final String sourceName;
    private final SourceType sourceType;
    private final List<CanonicalRecord> records;

    // Key indexes — key -> [records]
    private final Map<String, List<CanonicalRecord>> orderIdIndex;
    private final Map<String, List<CanonicalRecord>> paymentIdIndex;
    private final Map<String, List<CanonicalRecord>> settlementIdIndex;
    private final Map<String, List<CanonicalRecord>> utrIndex;

    // Records sorted ascending by transactionDate (deterministic, ties broken
    // by sourceRowNumber) for sliding-window fuzzy matching.
    private final List<CanonicalRecord> sortedByDate;

    // grossAmount (paise) -> occurrence count, from Step 1.4 Check 5.
    private final Map<Long, Integer> amountFrequencyMap;

    public SourcePool(String sourceName,
                      SourceType sourceType,
                      List<CanonicalRecord> records,
                      Map<String, List<CanonicalRecord>> orderIdIndex,
                      Map<String, List<CanonicalRecord>> paymentIdIndex,
                      Map<String, List<CanonicalRecord>> settlementIdIndex,
                      Map<String, List<CanonicalRecord>> utrIndex,
                      List<CanonicalRecord> sortedByDate,
                      Map<Long, Integer> amountFrequencyMap) {
        this.sourceName = sourceName;
        this.sourceType = sourceType;
        this.records = records;
        this.orderIdIndex = orderIdIndex;
        this.paymentIdIndex = paymentIdIndex;
        this.settlementIdIndex = settlementIdIndex;
        this.utrIndex = utrIndex;
        this.sortedByDate = sortedByDate;
        this.amountFrequencyMap = amountFrequencyMap;
    }

    public String getSourceName() {
        return sourceName;
    }

    public SourceType getSourceType() {
        return sourceType;
    }

    public List<CanonicalRecord> getRecords() {
        return Collections.unmodifiableList(records);
    }

    public Map<String, List<CanonicalRecord>> getOrderIdIndex() {
        return orderIdIndex;
    }

    public Map<String, List<CanonicalRecord>> getPaymentIdIndex() {
        return paymentIdIndex;
    }

    public Map<String, List<CanonicalRecord>> getSettlementIdIndex() {
        return settlementIdIndex;
    }

    public Map<String, List<CanonicalRecord>> getUtrIndex() {
        return utrIndex;
    }

    public List<CanonicalRecord> getSortedByDate() {
        return Collections.unmodifiableList(sortedByDate);
    }

    public Map<Long, Integer> getAmountFrequencyMap() {
        return amountFrequencyMap;
    }

    /**
     * Convenience lookup returning an empty list (never null) for a missing key.
     */
    public List<CanonicalRecord> findByOrderId(String orderId) {
        return orderId == null ? List.of() : orderIdIndex.getOrDefault(orderId, List.of());
    }

    public List<CanonicalRecord> findByPaymentId(String paymentId) {
        return paymentId == null ? List.of() : paymentIdIndex.getOrDefault(paymentId, List.of());
    }

    public List<CanonicalRecord> findByUtr(String utr) {
        return utr == null ? List.of() : utrIndex.getOrDefault(utr, List.of());
    }
}
