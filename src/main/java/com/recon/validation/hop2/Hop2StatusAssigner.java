package com.recon.validation.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.enums.PairingFlag;
import com.recon.model.hop2.Hop2Result;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.SettlementPairing;
import com.recon.model.hop2.UnbatchedRecordResult;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.model.hop2.enums.Hop2Status;
import com.recon.util.DateUtils;
import com.recon.util.MoneyUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Step 2.8 Hop 2 Status Assignment — <b>time-aware</b> and <b>UTR-aware</b>.
 *
 * <p><b>UNPAIRED_FROM_BANK</b> is decided by age, not by absence. A group whose
 * expected settlement date has not yet been reached (or was only just reached) is
 * {@code PENDING_SETTLEMENT} — nothing has gone wrong, the payout is simply in
 * flight. Only once it is past its window does it become
 * {@code OVERDUE_SETTLEMENT}, and only well past does it become an
 * {@code EXCEPTION}. A pipeline that called every not-yet-arrived settlement an
 * exception would bury the genuinely missing money under a day's normal traffic.
 * <pre>
 *   age = businessDaysBetween(expected_settlement_date, current_date)
 *   age &lt;= window        → PENDING_SETTLEMENT
 *   window &lt; age &lt;= 2*window → OVERDUE_SETTLEMENT + SETTLEMENT_OVERDUE
 *   age &gt; 2*window       → EXCEPTION + SETTLEMENT_MISSING
 * </pre>
 *
 * <p><b>PAIRED_TO_BANK</b> is decided by the evidence, evaluated most-severe-first.
 * The architecture lists the sum and date outcomes at the same nesting level, which
 * leaves the combination (say) "amount short AND badly delayed" formally
 * ambiguous; resolving by severity means such a group is never reported as merely
 * delayed while the shortfall goes unmentioned. Both findings still appear in the
 * evidence trail, so nothing is lost — only the headline status is decided.
 * <pre>
 *   SETTLEMENT_SIGNIFICANTLY_DELAYED         → EXCEPTION + SETTLEMENT_DELAYED
 *   SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS→ EXCEPTION + SETTLEMENT_PARTIAL_MISMATCH
 *   SETTLEMENT_SUM_MISMATCH                  → EXCEPTION + SETTLEMENT_AMOUNT_MISMATCH
 *   UTR_MISMATCH                             → CLEAN_UNVERIFIED + UTR_IDENTITY_MISMATCH
 *   SETTLEMENT_SUM_CLOSE                     → CLEAN_UNVERIFIED + note
 *   any UNAVAILABLE                          → CLEAN_UNVERIFIED + note
 *   otherwise                                → CLEAN_VERIFIED
 * </pre>
 *
 * <p>The final trailing case also covers the spec's
 * {@code SETTLEMENT_SLIGHTLY_DELAYED} branch: CLEAN_VERIFIED with an
 * "arrived N days late but within acceptable range" note.
 */
public class Hop2StatusAssigner {

    /**
     * Assign the final {@link Hop2Result} for one settlement group.
     *
     * @param pairing     the group's Stage B outcome
     * @param evidence    the Step 2.7 findings (empty for an unpaired group)
     * @param currentDate "today" for the run — supplied rather than read from the
     *                    clock so a report is reproducible and testable
     */
    public Hop2Result assign(SettlementPairing pairing,
                             List<Evidence> evidence,
                             LocalDate currentDate,
                             ReconConfig config) {
        List<Evidence> allEvidence = (evidence == null) ? List.of() : evidence;
        if (!pairing.isPaired()) {
            return assignUnpaired(pairing, allEvidence, currentDate, config);
        }
        return assignPaired(pairing, allEvidence, config);
    }

    /**
     * The verdict for a gateway record that carries no {@code settlement_id} and so
     * could never be grouped (Step 2.5's closing rule). Reported as an EXCEPTION
     * because the gateway confirmed a capture but never said which payout it belongs
     * to — the money is unverifiable, which is a data defect worth surfacing, not a
     * clean record.
     *
     * <p>Record-independent on purpose: the verdict is identical for every
     * ungroupable record, so one instance is shared rather than building the same
     * status, exception and note once per record. The records themselves are carried
     * by {@link com.recon.pipeline.hop2.Hop2Report Hop2Report}.
     */
    public Hop2Result assignUngroupable() {
        return new Hop2Result(null, Hop2Status.EXCEPTION,
                List.of(Hop2Exception.NO_SETTLEMENT_ID),
                List.of(),
                "No settlement_id on the gateway record, so it cannot be grouped "
                        + "and its settlement is unverifiable.");
    }

    /**
     * The verdict for a gateway capture whose {@code settlement_id} is a placeholder
     * such as {@code PENDING_SETTLEMENT} — the gateway is explicitly saying "no payout
     * batch assigned yet".
     *
     * <p>Judged <b>per record and by age</b>, unlike {@link #assignUngroupable()}. That
     * asymmetry is deliberate: a blank field is a data defect, identical in every
     * instance, whereas "awaiting a batch" is a claim about time, and its truth depends
     * on which capture. One taken this morning is simply in flight; one taken three
     * weeks ago is money that never moved. Sharing a single verdict would call both the
     * same thing and be wrong about one of them.
     *
     * <p>The thresholds are the same T+N / 2×T+N boundaries {@link #assignUnpaired}
     * uses, read from the one {@code settlementWindowBusinessDays} key so the two paths
     * cannot drift. Only the anchor differs — there is no batch here and so no expected
     * settlement date, so the window is measured from the capture's own transaction
     * date, exactly as Step 2.5 would have derived the batch's date had one existed.
     *
     * @param currentDate "today" for the run, passed in rather than read from the clock
     *                    so the report is reproducible
     */
    public UnbatchedRecordResult assignUnbatched(CanonicalRecord record,
                                                 LocalDate currentDate,
                                                 ReconConfig config) {
        int window = config.getSettlementWindowBusinessDays();
        LocalDate expectedDate = DateUtils.addBusinessDays(
                record.getTransactionDate(), window);

        if (expectedDate == null || currentDate == null) {
            // No transaction date means no age, so no honest verdict on timeliness.
            // All we can state is that the capture has no payout batch — which is
            // itself the finding. Mirrors assignUnpaired's null-date branch.
            return new UnbatchedRecordResult(record, Hop2Status.EXCEPTION,
                    Hop2Exception.SETTLEMENT_NOT_YET_BATCHED,
                    "Gateway reports no settlement batch assigned, and the transaction "
                            + "date is missing, so the delay cannot be measured.");
        }

        long age = DateUtils.businessDaysBetween(expectedDate, currentDate);

        if (age <= window) {
            return new UnbatchedRecordResult(record, Hop2Status.PENDING_SETTLEMENT, null,
                    "Awaiting assignment to a payout batch, within the normal window. "
                            + "Expected by " + expectedDate + ".");
        }

        long daysOverdue = age - window;
        if (age <= 2L * window) {
            return new UnbatchedRecordResult(record, Hop2Status.OVERDUE_SETTLEMENT,
                    Hop2Exception.SETTLEMENT_OVERDUE,
                    "Still not assigned to a payout batch, " + daysOverdue
                            + " business day(s) past the expected window (by " + expectedDate + ").");
        }

        return new UnbatchedRecordResult(record, Hop2Status.EXCEPTION,
                Hop2Exception.SETTLEMENT_NOT_YET_BATCHED,
                "Captured on " + record.getTransactionDate()
                        + " but the gateway still reports no payout batch, " + daysOverdue
                        + " business day(s) past the expected window (by " + expectedDate
                        + "). Requires immediate investigation.");
    }

    private Hop2Result assignUnpaired(SettlementPairing pairing,
                                      List<Evidence> evidence,
                                      LocalDate currentDate,
                                      ReconConfig config) {
        SettlementGroup group = pairing.getGroup();
        LocalDate expectedDate = group.getExpectedSettlementDate();
        int window = config.getSettlementWindowBusinessDays();

        if (expectedDate == null || currentDate == null) {
            // With no expected date there is no age, so no honest verdict on
            // timeliness. The credit is absent from the bank feed and that is all we
            // can say.
            return new Hop2Result(pairing, Hop2Status.EXCEPTION,
                    List.of(Hop2Exception.SETTLEMENT_NOT_IN_BANK), evidence,
                    "No bank credit found for settlement " + group.getSettlementId()
                            + ", and no expected settlement date could be established, "
                            + "so the delay cannot be measured.");
        }

        long age = DateUtils.businessDaysBetween(expectedDate, currentDate);

        if (age <= window) {
            return new Hop2Result(pairing, Hop2Status.PENDING_SETTLEMENT, List.of(), evidence,
                    "Within normal processing window. Expected by " + expectedDate + ".");
        }

        long daysOverdue = age - window;
        if (age <= 2L * window) {
            return new Hop2Result(pairing, Hop2Status.OVERDUE_SETTLEMENT,
                    List.of(Hop2Exception.SETTLEMENT_OVERDUE), evidence,
                    "Past expected settlement window by " + daysOverdue
                            + " business day(s). Should have arrived by " + expectedDate + ".");
        }

        return new Hop2Result(pairing, Hop2Status.EXCEPTION,
                List.of(Hop2Exception.SETTLEMENT_MISSING), evidence,
                "Significantly overdue by " + daysOverdue
                        + " business day(s) (expected " + expectedDate
                        + "). Requires immediate investigation.");
    }

    private Hop2Result assignPaired(SettlementPairing pairing,
                                    List<Evidence> evidence,
                                    ReconConfig config) {
        Evidence significantlyDelayed = find(evidence, EvidenceType.SETTLEMENT_SIGNIFICANTLY_DELAYED);
        Evidence partiallyExplained = find(evidence, EvidenceType.SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS);
        Evidence sumMismatch = find(evidence, EvidenceType.SETTLEMENT_SUM_MISMATCH);
        Evidence utrMismatch = find(evidence, EvidenceType.UTR_MISMATCH);
        Evidence sumClose = find(evidence, EvidenceType.SETTLEMENT_SUM_CLOSE);
        Evidence slightlyDelayed = find(evidence, EvidenceType.SETTLEMENT_SLIGHTLY_DELAYED);

        // Most severe first — see the class note on why severity, not spec order.
        if (significantlyDelayed != null) {
            return build(pairing, Hop2Status.EXCEPTION,
                    List.of(Hop2Exception.SETTLEMENT_DELAYED), evidence,
                    "Settlement arrived " + detail(significantlyDelayed, "business_days_late")
                            + " business day(s) late — beyond the acceptable range.",
                    config);
        }

        if (partiallyExplained != null) {
            return build(pairing, Hop2Status.EXCEPTION,
                    List.of(Hop2Exception.SETTLEMENT_PARTIAL_MISMATCH), evidence,
                    "Refunds explain " + rupees(partiallyExplained, "refund_sum_in_batch")
                            + " of the delta; " + rupees(partiallyExplained, "remaining_unexplained")
                            + " remains unexplained.",
                    config);
        }

        if (sumMismatch != null) {
            return build(pairing, Hop2Status.EXCEPTION,
                    List.of(Hop2Exception.SETTLEMENT_AMOUNT_MISMATCH), evidence,
                    "Expected " + rupees(sumMismatch, "expected")
                            + " but bank credited " + rupees(sumMismatch, "actual")
                            + " (delta " + rupees(sumMismatch, "delta") + ").",
                    config);
        }

        if (utrMismatch != null) {
            return build(pairing, Hop2Status.CLEAN_UNVERIFIED,
                    List.of(Hop2Exception.UTR_IDENTITY_MISMATCH), evidence,
                    "Amount matches but UTR differs (gateway " + detail(utrMismatch, "gateway_utr")
                            + ", bank " + detail(utrMismatch, "bank_utr")
                            + "). Identity not fully confirmed.",
                    config);
        }

        if (sumClose != null) {
            return build(pairing, Hop2Status.CLEAN_UNVERIFIED, List.of(), evidence,
                    "Matched within tolerance. Delta: " + detail(sumClose, "delta") + " paise.",
                    config);
        }

        List<Evidence> unavailable = byCategory(evidence, EvidenceCategory.UNAVAILABLE);
        if (!unavailable.isEmpty()) {
            String note = "Passed all available checks. Unverified: "
                    + unavailable.stream().map(e -> e.getType().name()).collect(Collectors.joining(", "));
            return build(pairing, Hop2Status.CLEAN_UNVERIFIED, List.of(), evidence, note, config);
        }

        String note = (slightlyDelayed == null)
                ? null
                : "Arrived " + detail(slightlyDelayed, "business_days_late")
                        + " day(s) late but within acceptable range.";
        return build(pairing, Hop2Status.CLEAN_VERIFIED, List.of(), evidence, note, config);
    }

    /**
     * Applies the ambiguity overlay before constructing the result.
     *
     * <p>An {@link PairingFlag#AMBIGUOUS_PAIR} pairing means the assigner's
     * tiebreaks chose the bank row, not the evidence — the same kind of identity
     * doubt the spec treats as CLEAN_UNVERIFIED for a UTR mismatch. So the
     * {@code AMBIGUOUS_SETTLEMENT} exception is always recorded, and a status that
     * would otherwise be CLEAN_VERIFIED is degraded to CLEAN_UNVERIFIED rather than
     * claiming a verification that rested on row order. EXCEPTION statuses are left
     * as they are; they are already the more severe verdict.
     */
    private Hop2Result build(SettlementPairing pairing,
                             Hop2Status status,
                             List<Hop2Exception> exceptions,
                             List<Evidence> evidence,
                             String note,
                             ReconConfig config) {
        if (!pairing.getFlags().contains(PairingFlag.AMBIGUOUS_PAIR)) {
            return new Hop2Result(pairing, status, exceptions, evidence, note);
        }
        Set<Hop2Exception> withAmbiguity = new LinkedHashSet<>(exceptions);
        withAmbiguity.add(Hop2Exception.AMBIGUOUS_SETTLEMENT);
        Hop2Status degraded = (status == Hop2Status.CLEAN_VERIFIED)
                ? Hop2Status.CLEAN_UNVERIFIED
                : status;
        String ambiguityNote = "Bank credit was one of several equally plausible matches "
                + "(pairing confidence capped at " + config.getHop2AmbiguousConfidenceCap() + ").";
        String combinedNote = (note == null || note.isBlank())
                ? ambiguityNote
                : note + " " + ambiguityNote;
        return new Hop2Result(pairing, degraded, new ArrayList<>(withAmbiguity), evidence, combinedNote);
    }

    private static Evidence find(List<Evidence> evidence, EvidenceType type) {
        for (Evidence e : evidence) {
            if (e.getType() == type) {
                return e;
            }
        }
        return null;
    }

    private static List<Evidence> byCategory(List<Evidence> evidence, EvidenceCategory category) {
        List<Evidence> out = new ArrayList<>();
        for (Evidence e : evidence) {
            if (e.getCategory() == category) {
                out.add(e);
            }
        }
        return out;
    }

    private static String detail(Evidence evidence, String key) {
        Map<String, Object> details = evidence.getDetails();
        Object value = details.get(key);
        return (value == null) ? "?" : String.valueOf(value);
    }

    /**
     * Formats a paise detail as rupees for the human-facing note; falls back to the
     * raw value when the detail is absent or not a number.
     */
    private static String rupees(Evidence evidence, String key) {
        Object value = evidence.getDetails().get(key);
        if (value instanceof Number number) {
            return MoneyUtils.paiseToRupeeString(number.longValue());
        }
        return (value == null) ? "?" : String.valueOf(value);
    }
}
