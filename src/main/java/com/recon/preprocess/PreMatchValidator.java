package com.recon.preprocess;

import com.recon.model.CanonicalRecord;
import com.recon.model.enums.PreMatchFlag;
import com.recon.model.enums.TransactionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Step 1.4 Pre-Match Validation. Runs on one source pool independently, before
 * any cross-source matching. Mutates {@link PreMatchFlag}s onto records and
 * returns a {@link PreMatchReport} (key coverage + amount frequency + counts).
 *
 * <p>The five checks:
 * <ol>
 *   <li>Duplicate detection (orderId + paymentId + transactionType).</li>
 *   <li>Sign check (negative gross on a PAYMENT row).</li>
 *   <li>Date sanity (future or &gt;1 year old).</li>
 *   <li>Key coverage report.</li>
 *   <li>Amount frequency distribution.</li>
 * </ol>
 */
@Component
public class PreMatchValidator {

    private static final Logger log = LoggerFactory.getLogger(PreMatchValidator.class);

    /**
     * @param today the reference "now" for the date sanity check; injected so
     *              the check is deterministic and testable
     */
    public PreMatchReport validate(String sourceName, List<CanonicalRecord> records, LocalDate today) {
        PreMatchReport report = new PreMatchReport(sourceName, records.size());

        checkDuplicates(records, report);
        checkSignAndDate(records, report, today);
        buildKeyCoverage(records, report);
        buildAmountFrequency(records, report);

        log.info("Pre-match [{}]: {} records | keys(order={}, payment={}, settlement={}, utr={}) "
                        + "| flags(dup={}, sign={}, date={}) | distinctAmounts={}",
                sourceName, report.getTotalRecords(),
                report.getOrderIdCount(), report.getPaymentIdCount(),
                report.getSettlementIdCount(), report.getUtrCount(),
                report.getDuplicateFlagged(), report.getSignAnomalies(), report.getDateAnomalies(),
                report.getAmountFrequencyMap().size());
        return report;
    }

    /**
     * Check 1 — two rows with identical orderId AND paymentId AND transactionType
     * within the same source are duplicates; both are flagged. Rows sharing an
     * orderId but differing in paymentId (retry) or transactionType (capture +
     * refund) are NOT duplicates.
     */
    private void checkDuplicates(List<CanonicalRecord> records, PreMatchReport report) {
        Map<String, List<CanonicalRecord>> byCompositeKey = new LinkedHashMap<>();
        for (CanonicalRecord r : records) {
            String key = compositeKey(r);
            if (key == null) {
                continue; // insufficient identity to assert a duplicate
            }
            byCompositeKey.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(r);
        }
        int flagged = 0;
        for (List<CanonicalRecord> group : byCompositeKey.values()) {
            if (group.size() > 1) {
                for (CanonicalRecord r : group) {
                    r.addPreMatchFlag(PreMatchFlag.INTRA_SOURCE_DUPLICATE);
                    flagged++;
                }
            }
        }
        report.setDuplicateFlagged(flagged);
    }

    private String compositeKey(CanonicalRecord r) {
        // Require orderId + paymentId + type to be present to assert a duplicate.
        if (r.getOrderId() == null || r.getPaymentId() == null || r.getTransactionType() == null) {
            return null;
        }
        return r.getOrderId() + "\u0000" + r.getPaymentId() + "\u0000" + r.getTransactionType().name();
    }

    /**
     * Checks 2 and 3 in a single pass.
     */
    private void checkSignAndDate(List<CanonicalRecord> records, PreMatchReport report, LocalDate today) {
        int signAnomalies = 0;
        int dateAnomalies = 0;
        LocalDate oneYearAgo = today.minusYears(1);

        for (CanonicalRecord r : records) {
            // Check 2 — negative gross on a PAYMENT-type row (refunds/chargebacks exempt).
            if (r.getTransactionType() == TransactionType.PAYMENT
                    && r.getGrossAmount() != null
                    && r.getGrossAmount() < 0L) {
                r.addPreMatchFlag(PreMatchFlag.SIGN_ANOMALY);
                signAnomalies++;
            }

            // Check 3 — future date or more than 1 year in the past.
            LocalDate txnDate = r.getTransactionDate();
            if (txnDate != null && (txnDate.isAfter(today) || txnDate.isBefore(oneYearAgo))) {
                r.addPreMatchFlag(PreMatchFlag.DATE_ANOMALY);
                dateAnomalies++;
            }
        }
        report.setSignAnomalies(signAnomalies);
        report.setDateAnomalies(dateAnomalies);
    }

    /**
     * Check 4 — count populated identifiers per source.
     */
    private void buildKeyCoverage(List<CanonicalRecord> records, PreMatchReport report) {
        int orderIds = 0;
        int paymentIds = 0;
        int settlementIds = 0;
        int utrs = 0;
        for (CanonicalRecord r : records) {
            if (r.getOrderId() != null) orderIds++;
            if (r.getPaymentId() != null) paymentIds++;
            if (r.getSettlementId() != null) settlementIds++;
            if (r.getUtr() != null) utrs++;
        }
        report.setOrderIdCount(orderIds);
        report.setPaymentIdCount(paymentIds);
        report.setSettlementIdCount(settlementIds);
        report.setUtrCount(utrs);
    }

    /**
     * Check 5 — distinct grossAmount frequency map (drives the fuzzy uniqueness
     * multiplier). Kept in a deterministic {@link LinkedHashMap}.
     */
    private void buildAmountFrequency(List<CanonicalRecord> records, PreMatchReport report) {
        Map<Long, Integer> freq = report.getAmountFrequencyMap();
        for (CanonicalRecord r : records) {
            Long amount = r.getGrossAmount();
            if (amount != null) {
                freq.merge(amount, 1, Integer::sum);
            }
        }
    }
}
