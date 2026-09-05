package com.recon.demo;

import com.recon.ai.AiReviewPrinter;
import com.recon.engine.ReconEngine;
import com.recon.engine.ReconRun;
import com.recon.eval.EvaluationPrinter;
import com.recon.pipeline.hop1.ReportPrinter;
import com.recon.pipeline.hop2.Hop2ReportPrinter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Console entry point (Section 8: "invoked from a main() method"). Copies the bundled synthetic
 * CSVs off the classpath, hands them to {@link ReconEngine}, and prints all four report sections.
 *
 * <p><b>This class no longer contains any pipeline logic.</b> Phase ordering, timing and the
 * handoffs between hops all live in {@link ReconEngine}, which the web layer calls too. That
 * matters because the demo's central claim is a measured accuracy figure: if the console and the
 * browser each assembled the phases themselves, the two could drift and the number on screen
 * would stop being the number printed here. There is one ordering in this codebase and both front
 * ends call it.
 *
 * <p>Active only under {@code --recon.console=true}. The default startup mode is the web server —
 * see {@link com.recon.Application}. Without the flag, running the jar would perform a full
 * reconciliation (including LLM calls) before the port opened, which is a poor default when the
 * intended use is to click "Run" in the UI.
 *
 * <p><b>What the bundled data can and cannot show.</b> {@code gateway.csv} names its payouts, so
 * all of Steps 2.5–2.10 run for real. Three limits are inherent to the feed rather than the
 * engine, and the reports state them rather than papering over them: the gateway publishes a
 * single fee with no GST/TDS split and carries no settlement UTR column, so those checks report
 * UNAVAILABLE and cap otherwise-clean records at {@code CLEAN_UNVERIFIED}; and some rows carry
 * {@code PENDING_SETTLEMENT} in place of a batch id, which Step 2.5 treats as "no batch yet".
 *
 * <p><b>Phase 3 adds only commentary.</b> It receives both finished reports as read-only inputs
 * and returns a separate report, so with no API key set the two sections above print exactly as
 * they do with one, and the AI section states why it is empty.
 */
@Component
@ConditionalOnProperty(name = "recon.console", havingValue = "true")
public class DemoRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoRunner.class);

    private final ReconEngine engine;
    private final ReportPrinter reportPrinter;
    private final Hop2ReportPrinter hop2ReportPrinter;
    private final AiReviewPrinter aiReviewPrinter;
    private final EvaluationPrinter evaluationPrinter;

    public DemoRunner(ReconEngine engine,
                      ReportPrinter reportPrinter,
                      Hop2ReportPrinter hop2ReportPrinter,
                      AiReviewPrinter aiReviewPrinter,
                      EvaluationPrinter evaluationPrinter) {
        this.engine = engine;
        this.reportPrinter = reportPrinter;
        this.hop2ReportPrinter = hop2ReportPrinter;
        this.aiReviewPrinter = aiReviewPrinter;
        this.evaluationPrinter = evaluationPrinter;
    }

    @Override
    public void run(String... args) throws Exception {
        log.info("Starting console reconciliation run...");
        Path tempDir = Files.createTempDirectory("recon-demo");

        ReconRun run = engine.run(
                "console",
                copyResource("data/ledger.json", tempDir.resolve("ledger.json")),
                copyResource("data/gateway.csv", tempDir.resolve("gateway.csv")),
                copyResource("data/bank_statement.xlsx", tempDir.resolve("bank_statement.xlsx")),
                ReconEngine.DEMO_REFERENCE_DATE);

        // Deterministic reports first, then commentary, then measurement — the same order the
        // engine produced them in, so each section reads against what the reader has already seen.
        System.out.println(reportPrinter.render(run.hop1Report()));
        System.out.println(hop2ReportPrinter.render(run.hop2Report()));
        System.out.println(aiReviewPrinter.render(run.aiReport()));
        System.out.println(evaluationPrinter.render(run.evaluation()));
    }

    private Path copyResource(String classpathLocation, Path target) throws Exception {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }
}
