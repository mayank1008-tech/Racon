package com.recon.preprocess;

import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.SourceType;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Step 1.5 Pool Formation and Indexing. Builds the deterministic indexes and
 * derived structures for a source's canonical records.
 *
 * <p>Determinism guarantees:
 * <ul>
 *   <li>All indexes are {@link LinkedHashMap} keyed in first-seen order; each
 *       value is a list preserving record order.</li>
 *   <li>{@code sortedByDate} uses a fully-specified comparator: transactionDate
 *       ascending (nulls last), tie-broken by sourceRowNumber — never an
 *       unstable or ambiguous ordering.</li>
 *   <li>The amount-frequency map is reused from the {@link PreMatchReport}
 *       (Step 1.4 Check 5) so the exact same distribution feeds fuzzy matching.</li>
 * </ul>
 */
@Component
public class PoolBuilder {

    /**
     * Deterministic ordering for sliding-window fuzzy matching: ascending
     * transactionDate with nulls sorted last, then ascending sourceRowNumber.
     */
    public static final Comparator<CanonicalRecord> BY_DATE_THEN_ROW =
            Comparator.comparing(CanonicalRecord::getTransactionDate,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparingInt(CanonicalRecord::getSourceRowNumber);

    public SourcePool build(String sourceName,
                            SourceType sourceType,
                            List<CanonicalRecord> records,
                            PreMatchReport preMatchReport) {

        Map<String, List<CanonicalRecord>> orderIdIndex = new LinkedHashMap<>();
        Map<String, List<CanonicalRecord>> paymentIdIndex = new LinkedHashMap<>();
        Map<String, List<CanonicalRecord>> settlementIdIndex = new LinkedHashMap<>();
        Map<String, List<CanonicalRecord>> utrIndex = new LinkedHashMap<>();

        for (CanonicalRecord r : records) {
            indexInto(orderIdIndex, r.getOrderId(), r);
            indexInto(paymentIdIndex, r.getPaymentId(), r);
            indexInto(settlementIdIndex, r.getSettlementId(), r);
            indexInto(utrIndex, r.getUtr(), r);
        }

        List<CanonicalRecord> sortedByDate = new ArrayList<>(records);
        sortedByDate.sort(BY_DATE_THEN_ROW);

        // Amount frequency comes straight from Step 1.4 (single source of truth).
        Map<Long, Integer> amountFrequencyMap = new LinkedHashMap<>(preMatchReport.getAmountFrequencyMap());

        return new SourcePool(
                sourceName,
                sourceType,
                new ArrayList<>(records),
                orderIdIndex,
                paymentIdIndex,
                settlementIdIndex,
                utrIndex,
                sortedByDate,
                amountFrequencyMap);
    }

    private static void indexInto(Map<String, List<CanonicalRecord>> index,
                                  String key,
                                  CanonicalRecord record) {
        if (key == null) {
            return;
        }
        index.computeIfAbsent(key, k -> new ArrayList<>()).add(record);
    }

    /**
     * Lower bound index (first element with date &gt;= target) via binary search
     * over a list pre-sorted by {@link #BY_DATE_THEN_ROW}. Used by the fuzzy
     * source to bound its scan window without touching records outside range.
     */
    public static int lowerBound(List<CanonicalRecord> sortedByDate, LocalDate target) {
        int lo = 0;
        int hi = sortedByDate.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            LocalDate midDate = sortedByDate.get(mid).getTransactionDate();
            if (midDate == null || midDate.isBefore(target)) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * Upper bound index (first element with date &gt; target).
     */
    public static int upperBound(List<CanonicalRecord> sortedByDate, LocalDate target) {
        int lo = 0;
        int hi = sortedByDate.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            LocalDate midDate = sortedByDate.get(mid).getTransactionDate();
            if (midDate == null || !midDate.isAfter(target)) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}
