package com.recon.pipeline.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.hop2.CombinedResult;
import com.recon.model.hop2.Hop2OrphanResult;
import com.recon.model.hop2.Hop2Result;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.UnbatchedRecordResult;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.model.hop2.enums.Hop2Status;
import com.recon.util.MoneyUtils;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Renders a {@link Hop2Report} as a compact, deterministic, human-readable text
 * block in the same shape as Hop 1's {@link com.recon.pipeline.hop1.ReportPrinter
 * ReportPrinter}: headline, status breakdown, exception list, bank orphans, a
 * per-<b>group</b> audit trail, and the Step 2.10 combined-status distribution.
 *
 * <p>Output ordering is fully deterministic (it follows the report's already
 * deterministic result / orphan / combined ordering) so two runs print
 * byte-identical text.
 *
 * <p>The ungroupable bucket is <b>aggregated</b> into one line plus a capped sample.
 * Every ungroupable record carries the same verdict for the same reason, so printing
 * one line each would bury the rest of the report under hundreds of identical rows
 * without adding a single fact. The unbatched bucket is aggregated the same way but
 * <b>per status</b>, because those records are judged individually by age.
 *
 * <p>A group whose members include captures Hop 1 could not pair is marked {@code !N}
 * on its audit line, so a reader can see at a glance which batch totals rest partly on
 * the gateway's own figures.
 */
@Component
public class Hop2ReportPrinter {

    /** How many ungroupable records to name before summarising the remainder. */
    private static final int UNGROUPABLE_SAMPLE_LIMIT = 5;

    public String render(Hop2Report report) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n============================================================\n");
        sb.append(" HOP 2 RECONCILIATION REPORT (Settlement Group → Bank)\n");
        sb.append("============================================================\n");

        // Headline.
        Map<Hop2Status, Integer> counts = report.getStatusCounts();
        int withUnreconciled = report.getGroupsWithUnreconciledMembersCount();
        sb.append(String.format(" Settlement grps: %d  (covering %d gateway records%s)%n",
                report.getTotalGroups(), report.getTotalGroupedRecords(),
                withUnreconciled == 0
                        ? ""
                        : String.format("; %d group(s) contain unreconciled captures", withUnreconciled)));
        sb.append(String.format(" Match rate     : %.2f%%  (clean %d / %d groups)%n",
                report.getMatchRate() * 100, report.getCleanCount(), report.getTotalGroups()));
        sb.append(String.format(" Status counts  : VERIFIED=%d, UNVERIFIED=%d, PENDING=%d, "
                        + "OVERDUE=%d, EXCEPTION=%d, N/A=%d%n",
                counts.getOrDefault(Hop2Status.CLEAN_VERIFIED, 0),
                counts.getOrDefault(Hop2Status.CLEAN_UNVERIFIED, 0),
                counts.getOrDefault(Hop2Status.PENDING_SETTLEMENT, 0),
                counts.getOrDefault(Hop2Status.OVERDUE_SETTLEMENT, 0),
                counts.getOrDefault(Hop2Status.EXCEPTION, 0),
                counts.getOrDefault(Hop2Status.NOT_APPLICABLE, 0)));
        sb.append(String.format(" Unbatched      : %d gateway records (gateway reports no payout batch yet)%n",
                report.getUnbatchedCount()));
        sb.append(String.format(" Ungroupable    : %d gateway records (no settlement_id)%n",
                report.getUngroupableCount()));
        sb.append(String.format(" Bank orphans   : %d unmatched credit lines%n",
                report.getOrphans().size()));

//        // Exception list (honest, not cherry-picked).
//        sb.append("\n------------------------------------------------------------\n");
//        sb.append(" EXCEPTIONS\n");
//        sb.append("------------------------------------------------------------\n");
//        boolean anyException = false;
//        for (Hop2Result r : report.getResults()) {
//            if (r.getStatus() == Hop2Status.EXCEPTION
//                    || r.getStatus() == Hop2Status.OVERDUE_SETTLEMENT) {
//                anyException = true;
//                sb.append(formatExceptionLine(r));
//            }
//        }
//        String unbatchedBlock = formatUnbatchedBlocks(report);
//        if (!unbatchedBlock.isEmpty()) {
//            anyException = true;
//            sb.append(unbatchedBlock);
//        }
//        if (report.getUngroupableCount() > 0) {
//            anyException = true;
//            sb.append(formatUngroupableBlock(report));
//        }
//        if (!anyException) {
//            sb.append(" (none)\n");
//        }
//
//        // Bank orphans (Step 2.9).
//        sb.append("\n------------------------------------------------------------\n");
//        sb.append(" BANK ORPHANS\n");
//        sb.append("------------------------------------------------------------\n");
//        if (report.getOrphans().isEmpty()) {
//            sb.append(" (none)\n");
//        } else {
//            for (Hop2OrphanResult o : report.getOrphans()) {
//                CanonicalRecord bank = o.getBankRecord();
//                sb.append(String.format(" [%s] row#%d date=%s amount=%s utr=%s%n     %s%n",
//                        o.getType(),
//                        bank.getSourceRowNumber(),
//                        bank.getTransactionDate(),
//                        MoneyUtils.paiseToRupeeString(bank.getGrossAmount()),
//                        bank.getUtr(),
//                        o.getDescription()));
//            }
//        }
//
//        // Per-group audit trail.
//        sb.append("\n------------------------------------------------------------\n");
//        sb.append(" PER-SETTLEMENT-GROUP AUDIT TRAIL\n");
//        sb.append("------------------------------------------------------------\n");
//        if (report.getResults().isEmpty()) {
//            sb.append(" (no settlement groups)\n");
//        } else {
//            for (Hop2Result r : report.getResults()) {
//                sb.append(formatAuditLine(r));
//            }
//        }

        // Step 2.10 — combined status distribution.
        sb.append("\n------------------------------------------------------------\n");
        sb.append(" COMBINED STATUS (HOP 1 × HOP 2), per gateway record\n");
        sb.append("------------------------------------------------------------\n");
        sb.append(String.format(" Records        : %d%n", report.getCombinedResults().size()));
        for (Map.Entry<CombinedStatus, Integer> entry : report.getCombinedStatusCounts().entrySet()) {
            // Zero rows are printed too: an absent line would be indistinguishable
            // from a status the report forgot to compute.
            sb.append(String.format("   %-28s %d%n", entry.getKey(), entry.getValue()));
        }

        sb.append("============================================================\n");
        return sb.toString();
    }

    private String formatExceptionLine(Hop2Result r) {
        SettlementGroup group = r.getGroup();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(" %-19s settlement id=%s records=%d expected=%s -> %s%n",
                r.getStatus(),
                group.getSettlementId(),
                group.getRecordCount(),
                MoneyUtils.paiseToRupeeString(group.getExpectedSettlementAmountPaise()),
                r.getExceptions()));
        if (r.getNote() != null && !r.getNote().isBlank()) {
            sb.append(String.format("     %s%n", r.getNote()));
        }
        for (Evidence e : r.getAllEvidence()) {
            if (e.getCategory() == EvidenceCategory.FAIL) {
                sb.append(String.format("     FAIL %s %s%n", e.getType(), e.getDetails()));
            }
        }
        return sb.toString();
    }

    /**
     * The unbatched captures, aggregated <b>by resulting status</b> — one block per
     * status, each with a capped sample and the suppressed remainder.
     *
     * <p>Not one line per record: 27 captures the gateway has not yet batched are 27
     * instances of the same finding, and printing them individually would bury the
     * batch-level exceptions that need a human. Not one block for all of them either —
     * these records are judged individually by age, so "still in flight" and "captured
     * three weeks ago and never paid" must not be merged into a single count.
     *
     * <p>Only OVERDUE and EXCEPTION appear here. A capture inside its normal window is
     * not an exception, and listing it as one would put routine same-day traffic in the
     * section a reader treats as a work queue. Its count is still on the headline
     * {@code Unbatched} line, so nothing is hidden.
     *
     * @return the rendered blocks, or an empty string when nothing qualifies
     */
    private String formatUnbatchedBlocks(Hop2Report report) {
        StringBuilder sb = new StringBuilder();
        // Enum order, not encounter order, so the blocks print in a fixed sequence.
        for (Hop2Status status : Hop2Status.values()) {
            if (status != Hop2Status.EXCEPTION && status != Hop2Status.OVERDUE_SETTLEMENT) {
                continue;
            }
            if (report.getUnbatchedStatusCounts().getOrDefault(status, 0) == 0) {
                continue;
            }
            sb.append(formatUnbatchedBlock(report, status));
        }
        return sb.toString();
    }

    private String formatUnbatchedBlock(Hop2Report report, Hop2Status status) {
        int total = 0;
        int shown = 0;
        StringBuilder samples = new StringBuilder();
        Hop2Exception exception = null;
        String note = null;
        for (UnbatchedRecordResult r : report.getUnbatchedResults()) {
            if (r.getStatus() != status) {
                continue;
            }
            total++;
            if (exception == null) {
                exception = r.getException();
                note = r.getNote();
            }
            if (shown < UNGROUPABLE_SAMPLE_LIMIT) {
                CanonicalRecord record = r.getGatewayRecord();
                samples.append(String.format("     e.g. gwRow#%d payment=%s txnDate=%s net=%s%n",
                        record.getSourceRowNumber(),
                        record.getPaymentId(),
                        record.getTransactionDate(),
                        MoneyUtils.paiseToRupeeString(record.getNetAmount())));
                shown++;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(" %-19s %d unbatched gateway records -> [%s]%n",
                status, total, (exception == null) ? "" : exception));
        if (note != null && !note.isBlank()) {
            // The first record's note, which names its own dates — flagged as an
            // example rather than presented as if it described all of them.
            sb.append(String.format("     e.g. %s%n", note));
        }
        sb.append(samples);
        int remaining = total - shown;
        if (remaining > 0) {
            sb.append(String.format("     ... and %d more with the same status%n", remaining));
        }
        return sb.toString();
    }

    /**
     * The aggregated ungroupable block: one headline, then a capped sample of the
     * records so a reader can go and look at them, then a count of the remainder. The
     * count is always stated — a silently truncated list would read as a complete one.
     */
    private String formatUngroupableBlock(Hop2Report report) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(" %-19s %d gateway records -> [%s]%n",
                Hop2Status.EXCEPTION,
                report.getUngroupableCount(),
                Hop2Exception.NO_SETTLEMENT_ID));
        sb.append("     No settlement_id on the gateway record, so it cannot be grouped "
                + "and its settlement is unverifiable.\n");
        int shown = 0;
        for (CanonicalRecord record : report.getUngroupableRecords()) {
            if (shown == UNGROUPABLE_SAMPLE_LIMIT) {
                break;
            }
            sb.append(String.format("     e.g. gwRow#%d order=%s payment=%s net=%s%n",
                    record.getSourceRowNumber(),
                    record.getOrderId(),
                    record.getPaymentId(),
                    MoneyUtils.paiseToRupeeString(record.getNetAmount())));
            shown++;
        }
        int remaining = report.getUngroupableCount() - shown;
        if (remaining > 0) {
            sb.append(String.format("     ... and %d more with the same verdict%n", remaining));
        }
        return sb.toString();
    }

    private String formatAuditLine(Hop2Result r) {
        SettlementGroup group = r.getGroup();
        String bankInfo = r.getPairing().isPaired()
                ? ("bkRow#" + r.getPairing().getBankRecord().getSourceRowNumber())
                : "—";
        int pass = 0, fail = 0, unavailable = 0;
        for (Evidence e : r.getAllEvidence()) {
            switch (e.getCategory()) {
                case PASS -> pass++;
                case FAIL -> fail++;
                case UNAVAILABLE -> unavailable++;
            }
        }
        return String.format(" G id=%-12s n=%-3d exp=%-12s due=%s%-10s %-19s conf=%.2f %-26s [P%d/F%d/U%d]%s%s%n",
                String.valueOf(group.getSettlementId()),
                group.getRecordCount(),
                MoneyUtils.paiseToRupeeString(group.getExpectedSettlementAmountPaise()),
                group.isExpectedDateDerived() ? "~" : " ",
                String.valueOf(group.getExpectedSettlementDate()),
                r.getStatus(),
                r.getPairing().getPairingConfidence(),
                r.getPairing().getMethod() + "/" + bankInfo,
                pass, fail, unavailable,
                // "!N" — N members of this batch were never reconciled by Hop 1, so
                // that much of the expected total rests on the gateway's word alone.
                group.hasUnreconciledMembers() ? ("!" + group.getUnreconciledCount()) : "",
                r.getExceptions().isEmpty() ? "" : (" " + r.getExceptions()));
    }
}
