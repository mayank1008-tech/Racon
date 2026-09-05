package com.recon.ai;

import com.recon.ai.model.AiCaseReview;
import com.recon.ai.model.AiExplanation;
import com.recon.ai.model.AiReviewReport;
import com.recon.ai.model.AiReviewStatus;
import com.recon.ai.model.BatchSummary;
import com.recon.ai.model.ExceptionCase;
import com.recon.util.MoneyUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders an {@link AiReviewReport} as a console section, in the same shape as the Hop 1 and
 * Hop 2 printers: banner, computed headline, then detail blocks.
 */
@Component
public class AiReviewPrinter {

    /** How many un-reviewed cases to name per status before summarising the remainder. */
    private static final int CASE_SAMPLE_LIMIT = 5;

    /** Wrap width for model prose. Keeps the section readable in an 80-column terminal. */
    private static final int WRAP_WIDTH = 74;

    private static final String AI = "     AI_REVIEW  ";

    public String render(AiReviewReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n============================================================\n");
        sb.append(" AI REVIEW LAYER (Phase 3)\n");
        sb.append("============================================================\n");

        appendHeadline(sb, report);

        if (report.getCaseCount() == 0) {
            return sb.toString();
        }

        List<AiCaseReview> explained = new ArrayList<>();
        List<AiCaseReview> remainder = new ArrayList<>();
        for (AiCaseReview review : report.getCaseReviews()) {
            (review.hasExplanation() ? explained : remainder).add(review);
        }

        if (!explained.isEmpty()) {
            sb.append("\n------------------------------------------------------------\n");
            sb.append(" EXPLAINED CASES (ranked by quantified financial impact)\n");
            sb.append("------------------------------------------------------------\n");
            int rank = 1;
            for (AiCaseReview review : explained) {
                appendExplainedCase(sb, rank++, review);
            }
        }

        if (!remainder.isEmpty()) {
            sb.append("\n------------------------------------------------------------\n");
            sb.append(String.format(" REMAINING CASES — %d, deterministic verdicts only%n", remainder.size()));
            sb.append("------------------------------------------------------------\n");
            appendRemainder(sb, remainder);
        }

        appendBatchSummary(sb, report);
        return sb.toString();
    }

    /**
     * The headline. Coverage is printed as a computed ratio, never a fixed number, so it
     * stays truthful when the dataset changes and shows at a glance whether coverage was
     * limited by the configured budget or by how many exceptions exist at all.
     */
    private void appendHeadline(StringBuilder sb, AiReviewReport report) {
        sb.append(String.format(" Exception cases: %d  (total quantified exposure INR %s)%n",
                report.getCaseCount(),
                MoneyUtils.paiseToRupeeString(report.getTotalImpactPaise())));

        if (report.getSkipReason() != null) {
            sb.append(String.format(" AI review      : skipped — %s%n", report.getSkipReason()));
            // Stated explicitly. A missing AI section is easy to read as "nothing to
            // report", and a reader needs to know the engine's verdicts are complete
            // regardless.
            sb.append(" Every deterministic verdict above is unaffected; cases below carry "
                    + "engine findings only.\n");
            return;
        }

        sb.append(String.format(" AI explanations: %d of %d cases  (top %d by financial impact)%n",
                report.getExplainedCount(), report.getCaseCount(), report.getRequestedCaseLimit()));
        sb.append(String.format(" Model          : %s%n", report.getModelName()));
        if (report.getFailedCount() > 0) {
            // Surfaced in the headline, not just the log: a partial AI section that looks
            // complete is the failure mode worth spending a line on.
            sb.append(String.format(" Not explained  : %d case(s) the model could not "
                    + "complete (see WARN log lines)%n", report.getFailedCount()));
        }
    }

    private void appendExplainedCase(StringBuilder sb, int rank, AiCaseReview review) {
        ExceptionCase c = review.getExceptionCase();
        AiExplanation ai = review.getExplanation();

        sb.append(String.format("%n%3d. %-22s INR %-14s %s%n",
                rank, c.getCaseId(),
                MoneyUtils.paiseToRupeeString(c.getFinancialImpactPaise()),
                nullSafe(c.getCombinedStatus())));
        sb.append(String.format("     hop1=%-16s hop2=%-20s %s%n",
                nullSafe(c.getHop1Status()), nullSafe(c.getHop2Status()), c.getAllExceptionCodes()));
        sb.append(String.format("     impact basis: %s%n", c.getImpactBasis()));

        sb.append(String.format("%sseverity=%s  root_cause=%s%n",
                AI, ai.getSeverity(), ai.getRootCauseCategory()));
        appendWrapped(sb, "explanation", ai.getExplanation());
        appendWrapped(sb, "action", ai.getRecommendedAction());
        appendWrapped(sb, "exposure", ai.getFinancialImpactNote());
    }

    /**
     * Cases the model never saw, grouped by combined status.
     *
     * <p>A {@link LinkedHashMap} keyed in first-encounter order, so the groups appear in
     * impact order (the case list is already ranked) rather than in a hash order that could
     * differ between JVMs.
     */
    private void appendRemainder(StringBuilder sb, List<AiCaseReview> remainder) {
        Map<String, List<ExceptionCase>> byStatus = new LinkedHashMap<>();
        for (AiCaseReview review : remainder) {
            ExceptionCase c = review.getExceptionCase();
            byStatus.computeIfAbsent(groupKeyOf(c), key -> new ArrayList<>()).add(c);
        }

        for (Map.Entry<String, List<ExceptionCase>> entry : byStatus.entrySet()) {
            List<ExceptionCase> cases = entry.getValue();
            long total = 0;
            for (ExceptionCase c : cases) {
                total += c.getFinancialImpactPaise();
            }
            sb.append(String.format("%n %-28s %d case(s), INR %s quantified%n",
                    entry.getKey(), cases.size(), MoneyUtils.paiseToRupeeString(total)));

            int shown = Math.min(CASE_SAMPLE_LIMIT, cases.size());
            for (int i = 0; i < shown; i++) {
                ExceptionCase c = cases.get(i);
                sb.append(String.format("     %-22s INR %-14s %s%n",
                        c.getCaseId(),
                        MoneyUtils.paiseToRupeeString(c.getFinancialImpactPaise()),
                        c.getAllExceptionCodes()));
            }
            int suppressed = cases.size() - shown;
            if (suppressed > 0) {
                // Always stated — a truncated list shown without its remainder reads as
                // the complete set.
                sb.append(String.format("     ... and %d more with the same status%n", suppressed));
            }
        }
    }

    /**
     * Grouping label: the combined status, or the case kind for the orphan types that never
     * receive one. An orphan has no Step 2.10 verdict, and labelling it with a status the
     * engine never assigned would be Phase 3 inventing a deterministic result.
     */
    private String groupKeyOf(ExceptionCase c) {
        return (c.getCombinedStatus() == null)
                ? String.valueOf(c.getKind())
                : String.valueOf(c.getCombinedStatus());
    }

    private void appendBatchSummary(StringBuilder sb, AiReviewReport report) {
        BatchSummary summary = report.getBatchSummary();
        if (summary == null) {
            if (report.getBatchSummaryStatus() == AiReviewStatus.FAILED) {
                sb.append(String.format("%n%sbatch summary unavailable — the model call did "
                        + "not complete%n", AI));
            }
            return;
        }

        sb.append("\n------------------------------------------------------------\n");
        sb.append(" BATCH SUMMARY\n");
        sb.append("------------------------------------------------------------\n");
        appendWrapped(sb, "health", summary.getHealthAssessment());
        appendList(sb, "systemic", summary.getSystemicIssues());
        appendList(sb, "recommend", summary.getRecommendations());
    }

    private void appendList(StringBuilder sb, String label, List<String> items) {
        if (items.isEmpty()) {
            // Printed rather than omitted: "the model found no systemic issues" and "we
            // never asked" look identical if the heading simply disappears.
            sb.append(String.format("%s%-11s (none identified)%n", AI, label + ":"));
            return;
        }
        for (String item : items) {
            appendWrapped(sb, label, item);
        }
    }

    /**
     * One labelled, wrapped {@code AI_REVIEW} paragraph. Wrapped on word boundaries so a
     * long model sentence does not force horizontal scrolling; every continuation line
     * repeats the marker so no wrapped fragment can be read as engine output.
     */
    private void appendWrapped(StringBuilder sb, String label, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String continuation = AI + " ".repeat(11);
        int width = 0;
        boolean lineStart = true;

        sb.append(String.format("%s%-11s", AI, label + ":"));
        for (String word : text.trim().split("\\s+")) {
            if (!lineStart && width + 1 + word.length() > WRAP_WIDTH) {
                sb.append('\n').append(continuation);
                width = 0;
                lineStart = true;
            }
            if (!lineStart) {
                sb.append(' ');
                width++;
            }
            sb.append(word);
            width += word.length();
            lineStart = false;
        }
        sb.append('\n');
    }

    private String nullSafe(Object value) {
        return (value == null) ? "n/a" : String.valueOf(value);
    }
}
