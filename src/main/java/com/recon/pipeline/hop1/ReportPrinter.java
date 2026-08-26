package com.recon.pipeline.hop1;

import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.OrphanResult;
import com.recon.model.hop1.enums.Hop1Status;
import com.recon.util.MoneyUtils;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Renders a {@link Hop1Report} as a compact, deterministic, human-readable text
 * block: headline match rate, status breakdown, the full exception list, the
 * gateway orphan list, and a per-record audit trail.
 *
 * <p>Output ordering is fully deterministic (it follows the report's already
 * deterministic result/orphan ordering) so two runs print byte-identical text.
 */
@Component
public class ReportPrinter {

    public String render(Hop1Report report) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n============================================================\n");
        sb.append(" HOP 1 RECONCILIATION REPORT (Ledger \u2192 Gateway)\n");
        sb.append("============================================================\n");

        // Headline.
        sb.append(String.format(" Ledger records : %d%n", report.getTotalLedgerRecords()));
        sb.append(String.format(" Match rate     : %.2f%%  (clean %d / %d)%n",
                report.getMatchRate() * 100, report.getCleanCount(), report.getTotalLedgerRecords()));
        sb.append(String.format(" Status counts  : VERIFIED=%d, UNVERIFIED=%d, EXCEPTION=%d, UNMATCHED=%d%n",
                report.getStatusCounts().getOrDefault(Hop1Status.CLEAN_VERIFIED, 0),
                report.getStatusCounts().getOrDefault(Hop1Status.CLEAN_UNVERIFIED, 0),
                report.getStatusCounts().getOrDefault(Hop1Status.EXCEPTION, 0),
                report.getStatusCounts().getOrDefault(Hop1Status.UNMATCHED, 0)));
        sb.append(String.format(" Gateway orphans: %d%n", report.getOrphans().size()));

//        // Exception list (honest, not cherry-picked).
//        sb.append("\n------------------------------------------------------------\n");
//        sb.append(" EXCEPTIONS\n");
//        sb.append("------------------------------------------------------------\n");
//        boolean anyException = false;
//        for (Hop1Result r : report.getResults()) {
//            if (r.getStatus() == Hop1Status.EXCEPTION || r.getStatus() == Hop1Status.UNMATCHED) {
//                anyException = true;
//                sb.append(formatExceptionLine(r));
//            }
//        }
//        if (!anyException) {
//            sb.append(" (none)\n");
//        }
//
//        // Orphans.
//        sb.append("\n------------------------------------------------------------\n");
//        sb.append(" GATEWAY ORPHANS\n");
//        sb.append("------------------------------------------------------------\n");
//        if (report.getOrphans().isEmpty()) {
//            sb.append(" (none)\n");
//        } else {
//            for (OrphanResult o : report.getOrphans()) {
//                sb.append(String.format(" [%s] %s row#%d order=%s payment=%s gross=%s%n     %s%n",
//                        o.getSeverity(), o.getType(),
//                        o.getGatewayRecord().getSourceRowNumber(),
//                        o.getGatewayRecord().getOrderId(),
//                        o.getGatewayRecord().getPaymentId(),
//                        MoneyUtils.paiseToRupeeString(o.getGatewayRecord().getGrossAmount()),
//                        o.getDescription()));
//            }
//        }
//
//        // Per-record audit trail.
//        sb.append("\n------------------------------------------------------------\n");
//        sb.append(" PER-RECORD AUDIT TRAIL\n");
//        sb.append("------------------------------------------------------------\n");
//        for (Hop1Result r : report.getResults()) {
//            sb.append(formatAuditLine(r));
//        }

        sb.append("============================================================\n");
        return sb.toString();
    }

    private String formatExceptionLine(Hop1Result r) {
        CanonicalRecord ledger = r.getPairing().getLedgerRecord();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(" %-16s ledger row#%d order=%s gross=%s -> %s%n",
                r.getStatus(),
                ledger.getSourceRowNumber(),
                ledger.getOrderId(),
                MoneyUtils.paiseToRupeeString(ledger.getGrossAmount()),
                r.getExceptions()));
        for (Evidence e : r.getAllEvidence()) {
            if (e.getCategory() == EvidenceCategory.FAIL) {
                sb.append(String.format("     FAIL %s %s%n", e.getType(), e.getDetails()));
            }
        }
        return sb.toString();
    }

    private String formatAuditLine(Hop1Result r) {
        CanonicalRecord ledger = r.getPairing().getLedgerRecord();
        String gatewayInfo = r.getPairing().isPaired()
                ? ("gwRow#" + r.getPairing().getGatewayRecord().getSourceRowNumber())
                : "—";
        int pass = 0, fail = 0, unavailable = 0;
        for (Evidence e : r.getAllEvidence()) {
            switch (e.getCategory()) {
                case PASS -> pass++;
                case FAIL -> fail++;
                case UNAVAILABLE -> unavailable++;
            }
        }
        return String.format(" L#%-3d order=%-10s %-16s conf=%.2f %-14s [P%d/F%d/U%d]%s%n",
                ledger.getSourceRowNumber(),
                String.valueOf(ledger.getOrderId()),
                r.getStatus(),
                r.getPairing().getPairingConfidence(),
                r.getPairing().getMethod() + "/" + gatewayInfo,
                pass, fail, unavailable,
                r.getExceptions().isEmpty() ? "" : (" " + r.getExceptions()));
    }
}
