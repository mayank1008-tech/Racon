package com.recon.eval;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Renders the {@code MEASURED ACCURACY} console section — the confusion matrix, the three
 * derived rates, and every miss and false positive by name.
 *
 * <p>Misses are printed in full and never truncated. An evaluation that hid its failures
 * behind a "… and N more" would defeat its own purpose; the whole reason to compute this is
 * to be able to point at what the engine got wrong.
 */
@Component
public class EvaluationPrinter {

    private static final String RULE =
            "============================================================";
    private static final String THIN =
            "------------------------------------------------------------";

    public String render(EvaluationReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append('\n').append(RULE).append('\n');
        sb.append(" MEASURED ACCURACY (vs. labelled ground truth)").append('\n');
        sb.append(RULE).append('\n');

        if (!report.applicable()) {
            sb.append(" Not measured — ").append(report.inapplicableReason()).append('\n');
            sb.append(RULE).append('\n');
            return sb.toString();
        }

        sb.append(String.format(" Rows scored    : %d distinct orders  (%d labelled anomalies, "
                        + "%d expected clean)%n",
                report.totalScored(), report.labelledAnomalies(), report.labelledClean()));
        sb.append(String.format(" Precision      : %s   (%d correct of %d flagged)%n",
                pct(report.precision()), report.truePositives(),
                report.truePositives() + report.falsePositives()));
        sb.append(String.format(" Recall         : %s   (%d caught of %d seeded)%n",
                pct(report.recall()), report.truePositives(), report.labelledAnomalies()));
        sb.append(String.format(" F1             : %s%n", pct(report.f1())));
        sb.append(String.format(" Row accuracy   : %s%n", pct(report.accuracy())));
        sb.append('\n');
        sb.append(String.format(" Confusion      : TP=%d  FN=%d  FP=%d  TN=%d%n",
                report.truePositives(), report.falseNegatives(),
                report.falsePositives(), report.trueNegatives()));
        if (report.misdiagnosed() > 0) {
            sb.append(String.format("                  of the %d FN, %d were flagged but "
                            + "with a code that does not describe the seeded fault%n",
                    report.falseNegatives(), report.misdiagnosed()));
        }

        appendOutcomes(sb, " MISSED — seeded anomaly the engine passed as clean",
                report.outcomesWith(EvaluationReport.Verdict.MISSED));
        appendOutcomes(sb, " MISDIAGNOSED — flagged, but not as the seeded fault",
                report.outcomesWith(EvaluationReport.Verdict.MISDIAGNOSED));
        appendOutcomes(sb, " FALSE POSITIVES — clean rows the engine flagged",
                report.outcomesWith(EvaluationReport.Verdict.FALSE_POSITIVE));

        sb.append(RULE).append('\n');
        return sb.toString();
    }

    private void appendOutcomes(StringBuilder sb, String heading,
                                List<EvaluationReport.CaseOutcome> outcomes) {
        if (outcomes.isEmpty()) {
            return;
        }
        sb.append('\n').append(THIN).append('\n');
        sb.append(heading).append(String.format("  (%d)%n", outcomes.size()));
        sb.append(THIN).append('\n');
        for (EvaluationReport.CaseOutcome o : outcomes) {
            sb.append(String.format("  %-16s %s%n", o.orderId(), o.expectedDescription()));
            if (!o.expectedCodes().isEmpty()) {
                sb.append(String.format("  %-16s expected one of: %s%n", "",
                        String.join(", ", o.expectedCodes())));
            }
            sb.append(String.format("  %-16s engine reported: %s%n", "",
                    o.actualCodes().isEmpty() ? "(nothing)" : String.join(", ", o.actualCodes())));
        }
    }

    private String pct(double ratio) {
        return String.format("%6.2f%%", ratio * 100.0);
    }
}
