package com.recon.engine;

import com.recon.ai.AiReviewService;
import com.recon.ai.model.AiCaseReview;
import com.recon.ai.model.AiReviewReport;
import com.recon.ai.model.ExceptionCase;
import com.recon.config.ReconConfig;
import com.recon.eval.EvaluationReport;
import com.recon.eval.ExceptionEvaluator;
import com.recon.ingest.SchemaMapper;
import com.recon.ingest.SourceDescriptor;
import com.recon.model.enums.FileFormat;
import com.recon.model.enums.SourceType;
import com.recon.pipeline.hop1.Hop1Pipeline;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Pipeline;
import com.recon.pipeline.hop2.Hop2Report;
import com.recon.preprocess.PreparedSource;
import com.recon.preprocess.PreprocessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs one full reconciliation — ingest, Hop 1, Hop 2, AI review, evaluation — and returns
 * everything it produced as a {@link ReconRun}.
 *
 * <p>Extracted from {@code DemoRunner} so the console batch run and the HTTP endpoint execute
 * <b>identical</b> code. That matters for more than tidiness: the demo's claim is a measured
 * accuracy figure, and if the browser ran its own slightly different assembly of the same
 * steps, the number on screen would no longer be the number the console prints. There is one
 * ordering of phases in this codebase and it is here.
 *
 * <p><b>Phase order is load-bearing, not stylistic.</b> Hop 2 consumes Hop 1's report rather
 * than re-deriving settlement groups; the AI layer consumes both finished reports; the
 * evaluator scores the very case list the AI layer ranked. Each phase receives its predecessor's
 * output as a read-only value, so a later phase cannot revise an earlier verdict even by
 * accident — the "can only ADD" rule holds by construction.
 *
 * <p><b>Timing.</b> Each phase is wall-clocked separately because throughput is a scored
 * criterion and a single total would hide where the time goes. The AI phase is timed but kept
 * out of the records-per-second figure: it is one network round trip per explained case, so
 * folding it in would report the LLM's latency as the engine's speed.
 */
@Service
public class ReconEngine {

    private static final Logger log = LoggerFactory.getLogger(ReconEngine.class);

    /**
     * The date the bundled demo is judged against. Fixed rather than {@code LocalDate.now()}
     * so the settlement-age thresholds (PENDING / OVERDUE / MISSING) and the pre-match date
     * sanity check give the same verdicts today as on demo day.
     */
    public static final LocalDate DEMO_REFERENCE_DATE = LocalDate.of(2026, 8, 31);

    private final PreprocessService preprocessService;
    private final Hop1Pipeline hop1Pipeline;
    private final Hop2Pipeline hop2Pipeline;
    private final AiReviewService aiReviewService;
    private final ExceptionEvaluator exceptionEvaluator;
    private final SchemaMapper schemaMapper;
    private final ReconConfig reconConfig;

    public ReconEngine(PreprocessService preprocessService,
                       Hop1Pipeline hop1Pipeline,
                       Hop2Pipeline hop2Pipeline,
                       AiReviewService aiReviewService,
                       ExceptionEvaluator exceptionEvaluator,
                       SchemaMapper schemaMapper,
                       ReconConfig reconConfig) {
        this.preprocessService = preprocessService;
        this.hop1Pipeline = hop1Pipeline;
        this.hop2Pipeline = hop2Pipeline;
        this.aiReviewService = aiReviewService;
        this.exceptionEvaluator = exceptionEvaluator;
        this.schemaMapper = schemaMapper;
        this.reconConfig = reconConfig;
    }

    public ReconConfig config() {
        return reconConfig;
    }

    /**
     * Reconcile three feeds already on disk.
     *
     * @param runId    id to stamp on the result
     * @param ledger   internal ledger CSV/Excel
     * @param gateway  payment gateway CSV/Excel
     * @param bank     bank statement CSV/Excel
     * @param today    reference date for settlement-age thresholds
     */
    public ReconRun run(String runId, Path ledger, Path gateway, Path bank, LocalDate today) {
        List<ReconRun.SourceStat> sources = new ArrayList<>();

        long t0 = System.nanoTime();
        PreparedSource ledgerSource = prepare("demo_ledger", SourceType.INTERNAL_LEDGER, ledger, today);
        PreparedSource gatewaySource = prepare("demo_gateway", SourceType.PAYMENT_GATEWAY, gateway, today);
        PreparedSource bankSource = prepare("demo_bank", SourceType.BANK_STATEMENT, bank, today);
        long ingestMs = millisSince(t0);

        sources.add(stat(ledgerSource, "demo_ledger", SourceType.INTERNAL_LEDGER, ledger));
        sources.add(stat(gatewaySource, "demo_gateway", SourceType.PAYMENT_GATEWAY, gateway));
        sources.add(stat(bankSource, "demo_bank", SourceType.BANK_STATEMENT, bank));

        long t1 = System.nanoTime();
        Hop1Report hop1Report = hop1Pipeline.run(
                ledgerSource.getPool(),
                gatewaySource.getPool(),
                gatewaySource.getRefundLinkage(),
                reconConfig);
        long hop1Ms = millisSince(t1);

        // Hop 2 takes Hop 1's report, including its orphans: a capture with no ledger row is
        // still paid out by the bank, so dropping it here would understate the batch total and
        // report an otherwise-correct payout as short-paid.
        long t2 = System.nanoTime();
        Hop2Report hop2Report = hop2Pipeline.run(
                hop1Report,
                gatewaySource.getRefundLinkage(),
                bankSource.getPool(),
                today,
                reconConfig);
        long hop2Ms = millisSince(t2);

        long t3 = System.nanoTime();
        AiReviewReport aiReport = aiReviewService.review(hop1Report, hop2Report, reconConfig);
        long aiMs = millisSince(t3);

        List<ExceptionCase> cases = aiReport.getCaseReviews().stream()
                .map(AiCaseReview::getExceptionCase)
                .toList();

        long t4 = System.nanoTime();
        EvaluationReport evaluation = exceptionEvaluator.evaluate(hop1Report, hop2Report, cases);
        long evalMs = millisSince(t4);

        ReconRun.Timings timings =
                new ReconRun.Timings(ingestMs, hop1Ms, hop2Ms, aiMs, evalMs);

        log.info("Run {} complete: {} records, hop1 {}%, hop2 {}%, {} exception cases, {} ms deterministic",
                runId, sources.stream().mapToInt(ReconRun.SourceStat::recordCount).sum(),
                String.format("%.2f", hop1Report.getMatchRate() * 100),
                String.format("%.2f", hop2Report.getMatchRate() * 100),
                cases.size(), ingestMs + hop1Ms + hop2Ms);

        return new ReconRun(runId, today, List.copyOf(sources), timings,
                hop1Report, hop2Report, aiReport, evaluation, cases);
    }

    private PreparedSource prepare(String sourceName, SourceType type, Path file, LocalDate today) {
        SourceDescriptor descriptor = new SourceDescriptor(
                sourceName, type, file.toString(), formatOf(file));
        return preprocessService.prepare(descriptor, today, reconConfig);
    }

    private ReconRun.SourceStat stat(PreparedSource prepared,
                                     String sourceName,
                                     SourceType type,
                                     Path file) {
        return new ReconRun.SourceStat(
                sourceName,
                type.name(),
                file.getFileName().toString(),
                formatOf(file).name(),
                prepared.getPool().getRecords().size(),
                mappingStrategy());
    }

    /**
     * How column names were resolved for this run. Reported rather than assumed because the
     * two paths are behaviourally different: the classpath mapping is deterministic and needs
     * no key, the LLM path can rewrite the mapping for an unseen header row. Claiming the
     * latter while silently running the former would be the kind of overstatement this whole
     * evaluation layer exists to avoid.
     */
    private String mappingStrategy() {
        if (schemaMapper instanceof com.recon.ingest.LlmSchemaMapper llm && llm.isConfigured()) {
            return "LLM (with deterministic fallback)";
        }
        return "deterministic mapping file";
    }

    private FileFormat formatOf(Path file) {
        String name = file.getFileName().toString().toLowerCase();
        if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
            return FileFormat.EXCEL;
        }
        if (name.endsWith(".tsv")) {
            return FileFormat.TSV;
        }
        if (name.endsWith(".json")) {
            return FileFormat.JSON;
        }
        return FileFormat.CSV;
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
