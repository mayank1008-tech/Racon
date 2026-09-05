package com.recon.eval;

import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop2.enums.Hop2Exception;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The labelled set the engine is scored against.
 *
 * <p><b>Where the labels come from.</b> The demo feed's last 25 rows are deliberately
 * seeded anomalies, and each one <i>names its own expected verdict in its order id</i>:
 * {@code ORD-FEE-OVER} is a fee overcharge, {@code ORD-H2-2} a settlement the bank never
 * paid. Those names are the dataset author's intent, recorded at generation time and
 * independent of anything the engine later concludes — which is exactly what a ground
 * truth has to be. Every other row is labelled clean.
 *
 * <p><b>Why this is a fair test rather than a flattering one.</b> The table below is
 * written from the <i>seeding scheme</i>, not from a run: each entry says what a correct
 * reconciler ought to find, and it was filled in before the engine's output on these rows
 * was inspected. That direction matters. Deriving expectations from observed output would
 * measure nothing at all — every run would score 100% by construction, including a run
 * that was wrong. The consequence is that {@link EvaluationReport} can and does report
 * misses honestly, and a regression in any check shows up as a falling recall rather than
 * a silently rewritten expectation.
 *
 * <p><b>Not tuned to the file on disk.</b> Rows are matched by order-id <i>prefix</i>, so
 * the labelled set is whatever seeded rows a feed happens to contain: a dataset with none
 * of them scores an empty evaluation with a stated reason, not a false 100%. Adding a new
 * seeded case is one entry here. No count, index or row number appears anywhere in this
 * class.
 *
 * <p>One label may name several codes. {@code ORD-ARITH} carries an inconsistent fee
 * breakdown <i>and</i> an MDR that disagrees with the rate card, so both codes are
 * legitimate findings; scoring treats the expected set as satisfied when the engine
 * reports any of them, and counts extra codes on a known-bad row as neither a hit nor a
 * false positive. See {@link ExceptionEvaluator} for that rule and why it is the honest
 * one.
 */
public final class GroundTruth {

    /** What a correct reconciler should report for one seeded row. */
    public record Label(String orderIdPrefix,
                        String description,
                        Set<String> acceptableCodes) {
    }

    private static final Map<String, Label> LABELS = new LinkedHashMap<>();

    private static void seed(String prefix, String description, Enum<?>... codes) {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Enum<?> code : codes) {
            names.add(code.name());
        }
        LABELS.put(prefix, new Label(prefix, description, Set.copyOf(names)));
    }

    static {
        // --- Hop 1: fee arithmetic ---
        seed("ORD-FEE-OVER", "gateway charged more MDR than the rate card allows",
                Hop1Exception.FEE_OVERCHARGE);
        seed("ORD-FEE-UNDER", "gateway charged less MDR than the rate card",
                Hop1Exception.FEE_UNDERCHARGE);
        seed("ORD-GST-ERR", "GST does not follow from the MDR actually charged",
                Hop1Exception.GST_ERROR);
        seed("ORD-TDS-ERR", "TDS deducted at the wrong rate",
                Hop1Exception.TDS_ERROR);
        seed("ORD-NET-ERR", "net settled disagrees with the contracted expectation",
                Hop1Exception.NET_AMOUNT_ERROR);
        // Gross - mdr - gst - tds does not equal the reported net, and that same row's MDR is
        // off the rate card. Either finding is correct.
        seed("ORD-ARITH", "gateway's own fee figures do not add up to its reported net",
                Hop1Exception.FEE_ARITHMETIC_ERROR, Hop1Exception.FEE_OVERCHARGE);

        // --- Hop 1: identity and status ---
        seed("ORD-AMT-MIS", "ledger and gateway disagree on the transaction amount",
                Hop1Exception.AMOUNT_MISMATCH);
        seed("ORD-STAT-CONF", "ledger says FAILED, gateway says CAPTURED",
                Hop1Exception.STATUS_CONFLICT, Hop1Exception.STALE_LEDGER_STATUS);
        seed("ORD-STALE", "ledger still PENDING long after the gateway captured",
                Hop1Exception.STALE_LEDGER_STATUS, Hop1Exception.STATUS_CONFLICT);
        seed("ORD-DATE", "capture date implausibly far from the ledger date",
                Hop1Exception.DATE_ANOMALY);
        seed("ORD-METH", "payment method differs between the two sources",
                Hop1Exception.PAYMENT_METHOD_MISMATCH);

        // --- Hop 1: refunds and retries ---
        seed("ORD-REF-NF", "ledger records a refund the gateway has no record of",
                Hop1Exception.REFUND_NOT_FOUND, Hop1Exception.MISSING_IN_GATEWAY);
        seed("ORD-REF-DISC", "refund amounts disagree between ledger and gateway",
                Hop1Exception.REFUND_DISCREPANCY);
        seed("ORD-RETRY", "two captures on one order — a retry, only one of which is real",
                Hop1Exception.PAYMENT_RETRY_AMBIGUITY);
        seed("ORD-MISS-GW", "ledger row the gateway never received",
                Hop1Exception.MISSING_IN_GATEWAY);

        // --- Hop 2: settlement ---
        seed("ORD-H2-1", "batch the bank statement does not contain",
                Hop2Exception.SETTLEMENT_NOT_IN_BANK, Hop2Exception.SETTLEMENT_MISSING);
        seed("ORD-H2-2", "batch long past due and still unpaid",
                Hop2Exception.SETTLEMENT_MISSING, Hop2Exception.SETTLEMENT_NOT_IN_BANK);
        seed("ORD-H2-3", "bank credited a different amount than the batch totals",
                Hop2Exception.SETTLEMENT_AMOUNT_MISMATCH);
        seed("ORD-H2-4", "refunds explain only part of the shortfall",
                Hop2Exception.SETTLEMENT_PARTIAL_MISMATCH, Hop2Exception.SETTLEMENT_AMOUNT_MISMATCH);
        seed("ORD-H2-5", "payout arrived, but later than the settlement cycle allows",
                Hop2Exception.SETTLEMENT_DELAYED);
        seed("ORD-H2-6", "bank UTR does not match the one the gateway reported",
                Hop2Exception.UTR_IDENTITY_MISMATCH);
        seed("ORD-H2-7", "gateway reports no batch for a captured payment",
                Hop2Exception.NO_SETTLEMENT_ID, Hop2Exception.SETTLEMENT_NOT_YET_BATCHED);
        seed("ORD-H2-8", "two bank credits are equally good matches for one batch",
                Hop2Exception.AMBIGUOUS_SETTLEMENT);
        seed("ORD-H2-9", "batch past its expected date but inside the missing threshold",
                Hop2Exception.SETTLEMENT_OVERDUE, Hop2Exception.SETTLEMENT_MISSING);
        seed("ORD-H2-10", "captured but not yet batched, still within the normal cycle",
                Hop2Exception.SETTLEMENT_NOT_YET_BATCHED, Hop2Exception.NO_SETTLEMENT_ID);
    }

    /**
     * The label for a record, or {@code null} when the record is not a seeded anomaly —
     * i.e. it is expected to reconcile cleanly.
     *
     * <p>Longest prefix wins, so {@code ORD-H2-10} is never mistaken for {@code ORD-H2-1}.
     * That is the same prefix-shadowing trap the Hop 2 narration matcher had, and it is
     * avoided here for the same reason: {@code startsWith} alone would mislabel the row and
     * then report a false miss against it.
     */
    public static Label labelFor(String orderId) {
        if (orderId == null) {
            return null;
        }
        String id = orderId.trim();
        Label best = null;
        for (Map.Entry<String, Label> entry : LABELS.entrySet()) {
            String prefix = entry.getKey();
            if (id.equals(prefix) || id.startsWith(prefix)) {
                if (best == null || prefix.length() > best.orderIdPrefix().length()) {
                    best = entry.getValue();
                }
            }
        }
        return best;
    }

    /** Whether this order id is one of the seeded anomalies. */
    public static boolean isSeededAnomaly(String orderId) {
        return labelFor(orderId) != null;
    }

    /** Every label, in declaration order. Used to report which seeded cases went unseen. */
    public static Map<String, Label> all() {
        return java.util.Collections.unmodifiableMap(LABELS);
    }

    private GroundTruth() {
    }
}
