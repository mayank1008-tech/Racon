package com.recon.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recon.ai.model.AiCaseReview;
import com.recon.ai.model.AiExplanation;
import com.recon.ai.model.AiReviewReport;
import com.recon.ai.model.AiReviewStatus;
import com.recon.ai.model.BatchSummary;
import com.recon.ai.model.ExceptionCase;
import com.recon.config.ReconConfig;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Report;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 3 — the AI review layer.
 *
 * <p><b>Steps 3.1 and 3.3.</b> 3.1 explains individual exceptions; 3.3 writes the
 * batch-level summary. Step 3.2 (pattern analysis) is deliberately not implemented: it asks
 * a language model to do statistics across hundreds of rows — clustering, rate-drift
 * detection, outlier spotting — and put the result in a financial report, which is the
 * highest hallucination risk in the design for output the architecture itself calls
 * advisory. Where numbers are needed here they are computed in Java
 * ({@link FinancialImpactCalculator}, {@link AiPromptBuilder}) and the model only narrates
 * them.
 *
 * <p><b>Additive by construction.</b> Both reports arrive as read-only inputs and the output
 * is a separate {@link AiReviewReport}. No code path in this package can reach a setter on a
 * Hop 1 or Hop 2 result, because none exists. That is the architecture's "cannot modify any
 * deterministic result; can only ADD" rule expressed as structure rather than as a comment.
 *
 * <p><b>Never throws, never fails the run.</b> No key, no network, an HTTP error, a
 * malformed reply, an unrecognised enum value — each degrades to "no explanation for this
 * case", logged once, and the reconciliation still exits 0 with every deterministic verdict
 * intact. An AI commentary layer must not be able to take down the engine underneath it.
 */
@Component
public class AiReviewService {

    private static final Logger log = LoggerFactory.getLogger(AiReviewService.class);

    private final ExceptionCaseAssembler assembler;
    private final AiPromptBuilder promptBuilder;
    private final LlmClient llmClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AiReviewService(ExceptionCaseAssembler assembler,
                           AiPromptBuilder promptBuilder,
                           LlmClient llmClient) {
        this.assembler = assembler;
        this.promptBuilder = promptBuilder;
        this.llmClient = llmClient;
    }

    /**
     * Review one reconciliation run.
     *
     * @return the AI layer's own report; never null, and never empty of cases when
     *         exceptions exist — an unavailable model suppresses the commentary, not the
     *         case list
     */
    public AiReviewReport review(Hop1Report hop1Report, Hop2Report hop2Report, ReconConfig config) {
        List<ExceptionCase> ranked = assembler.assemble(hop1Report, hop2Report);

        String skipReason = skipReasonFor(config, ranked);
        if (skipReason != null) {
            // Still returns every case, ranked and priced. The deterministic facts are the
            // useful part; the AI text was only ever commentary on top of them.
            return new AiReviewReport(unavailableReviews(ranked), null, AiReviewStatus.UNAVAILABLE,
                    config.isAiReviewEnabled(), llmClient.isConfigured(), llmClient.getModelName(),
                    config.getAiMaxExplainedCases(), skipReason);
        }

        int limit = Math.min(config.getAiMaxExplainedCases(), ranked.size());
        log.info("Phase 3: explaining top {} of {} exception case(s) with {}",
                limit, ranked.size(), llmClient.getModelName());

        List<AiCaseReview> reviews = explainTopCases(ranked, limit);
        BatchSummary summary = config.isAiBatchSummaryEnabled()
                ? requestBatchSummary(hop1Report, hop2Report, ranked)
                : null;

        return new AiReviewReport(reviews, summary, batchSummaryStatus(config, summary),
                true, true, llmClient.getModelName(),
                config.getAiMaxExplainedCases(), null);
    }

    /**
     * Why the AI layer will produce nothing this run, or null when it will run.
     */
    private String skipReasonFor(ReconConfig config, List<ExceptionCase> ranked) {
        if (!config.isAiReviewEnabled()) {
            return "AI review disabled by configuration (recon.ai-review-enabled)";
        }
        if (!llmClient.isConfigured()) {
            return "no LLM API key configured — set the RECON_LLM_API_KEY environment variable";
        }
        if (ranked.isEmpty()) {
            return "no exception cases to review";
        }
        if (config.getAiMaxExplainedCases() <= 0) {
            return "explained-case limit is 0 (recon.ai-max-explained-cases)";
        }
        return null;
    }

    /**
     * One call per case, <b>sequentially</b> in ranked order.
     */
    private List<AiCaseReview> explainTopCases(List<ExceptionCase> ranked, int limit) {
        List<AiCaseReview> reviews = new ArrayList<>(ranked.size());
        for (int i = 0; i < ranked.size(); i++) {
            ExceptionCase c = ranked.get(i);
            if (i >= limit) {
                // Beyond the budget. NOT_REQUESTED, not FAILED: nothing went wrong, we
                // simply did not ask, and conflating the two would hide real failures.
                reviews.add(AiCaseReview.notRequested(c));
                continue;
            }
            reviews.add(explainOne(c));
        }
        return reviews;
    }

    private AiCaseReview explainOne(ExceptionCase c) {
        String json = llmClient.completeJson(
                promptBuilder.buildCasePrompt(c), promptBuilder.caseResponseSchema());
        if (json == null) {
            log.warn("No AI explanation for case {} — the model call did not complete", c.getCaseId());
            return AiCaseReview.failed(c);
        }
        try {
            AiExplanation explanation = objectMapper.readValue(json, AiExplanation.class);
            if (!explanation.hasContent()) {
                // Schema-valid but substantively empty. Reporting an explanation heading
                // with nothing under it is worse than reporting the failure.
                log.warn("AI explanation for case {} was empty", c.getCaseId());
                return AiCaseReview.failed(c);
            }
            return AiCaseReview.generated(c, explanation);
        } catch (Exception e) {
            // Caught broadly on purpose: every Jackson failure mode here — malformed JSON,
            // a wrong type, a missing field — has the same correct handling, and none of
            // them may be allowed to abort the remaining cases.
            log.warn("Could not parse the AI explanation for case {}: {}",
                    c.getCaseId(), e.getMessage());
            return AiCaseReview.failed(c);
        }
    }

    private BatchSummary requestBatchSummary(Hop1Report hop1Report,
                                             Hop2Report hop2Report,
                                             List<ExceptionCase> ranked) {
        String json = llmClient.completeJson(
                promptBuilder.buildBatchSummaryPrompt(hop1Report, hop2Report, ranked),
                promptBuilder.batchSummaryResponseSchema());
        if (json == null) {
            log.warn("No AI batch summary — the model call did not complete");
            return null;
        }
        try {
            BatchSummary summary = objectMapper.readValue(json, BatchSummary.class);
            if (!summary.hasContent()) {
                log.warn("AI batch summary was empty");
                return null;
            }
            return summary;
        } catch (Exception e) {
            log.warn("Could not parse the AI batch summary: {}", e.getMessage());
            return null;
        }
    }

    private AiReviewStatus batchSummaryStatus(ReconConfig config, BatchSummary summary) {
        if (!config.isAiBatchSummaryEnabled()) {
            return AiReviewStatus.NOT_REQUESTED;
        }
        return (summary == null) ? AiReviewStatus.FAILED : AiReviewStatus.GENERATED;
    }

    private List<AiCaseReview> unavailableReviews(List<ExceptionCase> ranked) {
        List<AiCaseReview> reviews = new ArrayList<>(ranked.size());
        for (ExceptionCase c : ranked) {
            reviews.add(AiCaseReview.unavailable(c));
        }
        return reviews;
    }
}
