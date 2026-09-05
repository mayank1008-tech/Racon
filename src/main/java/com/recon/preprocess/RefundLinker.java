package com.recon.preprocess;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.RefundLinkage;
import com.recon.model.SourcePool;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.RefundLinkMethod;
import com.recon.model.enums.TransactionStatus;
import com.recon.model.enums.TransactionType;
import com.recon.util.DateUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Step 1.6 Refund and Chargeback Linking. Within a single source, links each
 * REFUND/CHARGEBACK row to its parent PAYMENT capture, forming
 * {@link TransactionGroup}s. Only primary captures enter cross-source matching;
 * refund children are carried along for validation.
 *
 * <p>Link resolution order per refund row:
 * <ol>
 *   <li><b>Path 1</b> — referencePaymentId → parent by paymentId.</li>
 *   <li><b>Path 2</b> — orderId → single CAPTURED payment (or latest if many).</li>
 *   <li><b>Path 2.5</b> — keyless amount+date heuristic.</li>
 *   <li><b>Path 3</b> — unlinked; stays independent.</li>
 * </ol>
 */
@Component
public class RefundLinker {

    private static final Logger log = LoggerFactory.getLogger(RefundLinker.class);

    /** Max day gap for the keyless (Path 2.5) amount+date heuristic. */
    private static final int FUZZY_REFUND_WINDOW_DAYS = 30;

    public RefundLinkage link(SourcePool pool, ReconConfig config) {
        List<CanonicalRecord> records = pool.getRecords();

        // Build a group per PAYMENT capture, keyed by identity for stable lookup.
        Map<CanonicalRecord, TransactionGroup> groupByCapture = new IdentityHashMap<>();
        List<TransactionGroup> orderedGroups = new ArrayList<>();
        for (CanonicalRecord r : records) {
            if (r.getTransactionType() == TransactionType.PAYMENT) {
                TransactionGroup group = new TransactionGroup(r);
                group.setLinkMethod(RefundLinkMethod.KEY_BASED); // provisional; captures with no children stay KEY_BASED
                groupByCapture.put(r, group);
                orderedGroups.add(group);
            }
        }

        // Track which payments already have a linked refund child (Path 2.5 guard).
        Set<CanonicalRecord> paymentsWithRefund =
                java.util.Collections.newSetFromMap(new IdentityHashMap<>());

        int keyBased = 0;
        int fuzzy = 0;
        int fuzzyAmbiguous = 0;
        int unlinked = 0;

        for (CanonicalRecord refund : records) {
            if (refund.getTransactionType() != TransactionType.REFUND
                    && refund.getTransactionType() != TransactionType.CHARGEBACK) {
                continue;
            }

            CanonicalRecord parent = null;
            RefundLinkMethod method = null;

            // Path 1 — referencePaymentId → paymentIdIndex.
            if (refund.getReferencePaymentId() != null) {
                parent = firstPaymentByPaymentId(pool, refund.getReferencePaymentId());
                if (parent != null) {
                    method = RefundLinkMethod.KEY_BASED;
                }
            }

            // Path 2 — orderId → CAPTURED payment(s).
            if (parent == null && refund.getOrderId() != null) {
                parent = linkByOrderId(pool, refund.getOrderId());
                if (parent != null) {
                    method = RefundLinkMethod.KEY_BASED;
                }
            }

            // Path 2.5 — keyless amount+date heuristic.
            if (parent == null && refund.getReferencePaymentId() == null && refund.getOrderId() == null) {
                FuzzyLink fl = linkByAmountAndDate(records, refund, paymentsWithRefund);
                parent = fl.parent;
                method = fl.method; // FUZZY_LINKED / FUZZY_LINKED_AMBIGUOUS / null
            }

            if (parent != null && groupByCapture.containsKey(parent)) {
                TransactionGroup group = groupByCapture.get(parent);
                group.addRefundChild(refund);
                group.setLinkMethod(method);
                paymentsWithRefund.add(parent);
                if (method == RefundLinkMethod.KEY_BASED) {
                    keyBased++;
                } else if (method == RefundLinkMethod.FUZZY_LINKED) {
                    fuzzy++;
                } else if (method == RefundLinkMethod.FUZZY_LINKED_AMBIGUOUS) {
                    fuzzyAmbiguous++;
                }
            } else {
                // Path 3 — unlinked. Represent as its own group so it is carried,
                // but flagged UNLINKED and NOT treated as a capture in matching.
                TransactionGroup solo = new TransactionGroup(refund);
                solo.setLinkMethod(RefundLinkMethod.UNLINKED);
                orderedGroups.add(solo);
                unlinked++;
            }
        }

        log.info("Refund linking [{}]: keyBased={}, fuzzy={}, fuzzyAmbiguous={}, unlinked={}",
                pool.getSourceName(), keyBased, fuzzy, fuzzyAmbiguous, unlinked);

        return new RefundLinkage(orderedGroups);
    }

    private CanonicalRecord firstPaymentByPaymentId(SourcePool pool, String paymentId) {
        for (CanonicalRecord r : pool.findByPaymentId(paymentId)) {
            if (r.getTransactionType() == TransactionType.PAYMENT) {
                return r;
            }
        }
        return null;
    }

    /**
     * Path 2 — among rows sharing the orderId, keep PAYMENT rows with status
     * CAPTURED. Exactly one → link it. Multiple → link to the latest date
     * (tie-broken by higher sourceRowNumber for determinism). Zero → null.
     */
    private CanonicalRecord linkByOrderId(SourcePool pool, String orderId) {
        List<CanonicalRecord> captures = new ArrayList<>();
        for (CanonicalRecord r : pool.findByOrderId(orderId)) {
            if (r.getTransactionType() == TransactionType.PAYMENT
                    && r.getStatus() == TransactionStatus.CAPTURED) {
                captures.add(r);
            }
        }
        if (captures.isEmpty()) {
            return null;
        }
        if (captures.size() == 1) {
            return captures.get(0);
        }
        captures.sort(Comparator
                .comparing(CanonicalRecord::getTransactionDate,
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingInt(CanonicalRecord::getSourceRowNumber));
        return captures.get(captures.size() - 1); // latest
    }

    /**
     * Path 2.5 Candidate PAYMENT rows must have equal
     * absolute gross amount and be within the window, and not already own a
     * refund. One → FUZZY_LINKED. Many → nearest-date FUZZY_LINKED_AMBIGUOUS.
     * Note: Partial refunds are not captured in this, only full ones did.
     */
    private FuzzyLink linkByAmountAndDate(List<CanonicalRecord> records,
                                          CanonicalRecord refund,
                                          Set<CanonicalRecord> paymentsWithRefund) {
        if (refund.getGrossAmount() == null || refund.getTransactionDate() == null) {
            return FuzzyLink.none();
        }
        long refundAbs = Math.abs(refund.getGrossAmount());

        List<CanonicalRecord> candidates = new ArrayList<>();
        for (CanonicalRecord p : records) {
            if (p.getTransactionType() != TransactionType.PAYMENT) {
                continue;
            }
            if (paymentsWithRefund.contains(p)) {
                continue;
            }
            if (p.getGrossAmount() == null || p.getTransactionDate() == null) {
                continue;
            }
            if (Math.abs(p.getGrossAmount()) != refundAbs) {
                continue;
            }
            long gap = DateUtils.absDaysBetween(refund.getTransactionDate(), p.getTransactionDate());
            if (gap <= FUZZY_REFUND_WINDOW_DAYS) {
                candidates.add(p);
            }
        }

        if (candidates.isEmpty()) {
            return FuzzyLink.none();
        }
        if (candidates.size() == 1) {
            return new FuzzyLink(candidates.get(0), RefundLinkMethod.FUZZY_LINKED);
        }
        // Multiple: pick nearest date, tie-broken by lower sourceRowNumber.
        candidates.sort(Comparator
                .comparingLong((CanonicalRecord p) ->
                        DateUtils.absDaysBetween(refund.getTransactionDate(), p.getTransactionDate()))
                .thenComparingInt(CanonicalRecord::getSourceRowNumber));
        return new FuzzyLink(candidates.get(0), RefundLinkMethod.FUZZY_LINKED_AMBIGUOUS);
    }

    /** Small holder for a Path 2.5 outcome. */
    private static final class FuzzyLink {
        final CanonicalRecord parent;
        final RefundLinkMethod method;

        FuzzyLink(CanonicalRecord parent, RefundLinkMethod method) {
            this.parent = parent;
            this.method = method;
        }

        static FuzzyLink none() {
            return new FuzzyLink(null, null);
        }
    }
}
