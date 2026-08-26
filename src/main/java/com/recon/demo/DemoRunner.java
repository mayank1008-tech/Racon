package com.recon.demo;

import com.recon.config.ReconConfig;
import com.recon.ingest.SourceDescriptor;
import com.recon.model.enums.FileFormat;
import com.recon.model.enums.SourceType;
import com.recon.pipeline.hop1.Hop1Pipeline;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop1.ReportPrinter;
import com.recon.pipeline.hop2.Hop2Pipeline;
import com.recon.pipeline.hop2.Hop2Report;
import com.recon.pipeline.hop2.Hop2ReportPrinter;
import com.recon.preprocess.PreparedSource;
import com.recon.preprocess.PreprocessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;

/**
 * Demo entry point (Section 8: "invoked from a main() method"). Loads the
 * bundled synthetic CSVs from the classpath, runs the full Hop 1 pipeline
 * (ledger → gateway) and then the full Hop 2 pipeline (settlement groups → bank
 * statement), and prints both reports to the console.
 *
 * <p>The sample data lives on the classpath; since parsers read from the
 * filesystem, the resources are copied to a temp directory first. The manual
 * schema mapper resolves {@code mappings/<source>.mapping.json} from the
 * classpath, so no API key is required to run this demo.
 *
 * <p><b>Hop 2 has no input file of its own.</b> It consumes Hop 1's output — the
 * gateway records, grouped by {@code settlement_id} — plus {@code bank_statement.csv}.
 * So Hop 1's result and the gateway's refund linkage are carried forward to Hop 2
 * rather than re-derived. Note that grouping takes Hop 1's <i>orphans</i> too: a
 * capture with no ledger row is still paid out by the bank, so excluding it would
 * understate the batch total and report the batch as short-paid.
 *
 * <p><b>What the bundled data can and cannot show.</b> {@code gateway.csv} names its
 * payouts ({@code Settlement_Batch_ID} / {@code Settlement_Date}), so all of Steps
 * 2.5 – 2.10 run for real, including the settlement matching and checks of 2.6 – 2.8.
 * Three limits are inherent to the feed rather than to the engine, and the reports
 * state them rather than papering over them: the gateway publishes a single
 * {@code Gateway_Fee} with no GST/TDS split, and carries no settlement UTR column, so
 * those checks report UNAVAILABLE and cap otherwise-clean records at
 * {@code CLEAN_UNVERIFIED}; and some rows carry {@code PENDING_SETTLEMENT} in place of
 * a batch id, which Step 2.5 treats as "no batch yet" and judges by age per record.
 */
@Component
public class DemoRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoRunner.class);

    private static final String LEDGER_SOURCE = "demo_ledger";
    private static final String GATEWAY_SOURCE = "demo_gateway";
    private static final String BANK_SOURCE = "demo_bank";

    private final PreprocessService preprocessService;
    private final Hop1Pipeline hop1Pipeline;
    private final ReportPrinter reportPrinter;
    private final Hop2Pipeline hop2Pipeline;
    private final Hop2ReportPrinter hop2ReportPrinter;
    private final ReconConfig reconConfig;

    public DemoRunner(PreprocessService preprocessService,
                      Hop1Pipeline hop1Pipeline,
                      ReportPrinter reportPrinter,
                      Hop2Pipeline hop2Pipeline,
                      Hop2ReportPrinter hop2ReportPrinter,
                      ReconConfig reconConfig) {
        this.preprocessService = preprocessService;
        this.hop1Pipeline = hop1Pipeline;
        this.reportPrinter = reportPrinter;
        this.hop2Pipeline = hop2Pipeline;
        this.hop2ReportPrinter = hop2ReportPrinter;
        this.reconConfig = reconConfig;
    }

    @Override
    public void run(String... args) throws Exception {
        // A fixed reference date keeps the pre-match date sanity check and Hop 2's
        // PENDING / OVERDUE / MISSING thresholds deterministic regardless of when the
        // demo is run.
        LocalDate today = LocalDate.of(2026, 8, 31);
        Path tempDir = Files.createTempDirectory("recon-demo");

        Hop1Outcome hop1 = runHop1(tempDir, today);
        runHop2(tempDir, today, hop1);
    }

    private Hop1Outcome runHop1(Path tempDir, LocalDate today) throws Exception {
        log.info("Starting Hop 1 demo run...");

        Path ledgerCsv = copyResource("data/ledger.csv", tempDir.resolve("ledger.csv"));
        Path gatewayCsv = copyResource("data/gateway.csv", tempDir.resolve("gateway.csv"));

        SourceDescriptor ledgerDescriptor = new SourceDescriptor(
                LEDGER_SOURCE, SourceType.INTERNAL_LEDGER, ledgerCsv.toString(), FileFormat.CSV);
        SourceDescriptor gatewayDescriptor = new SourceDescriptor(
                GATEWAY_SOURCE, SourceType.PAYMENT_GATEWAY, gatewayCsv.toString(), FileFormat.CSV);

        PreparedSource ledger = preprocessService.prepare(ledgerDescriptor, today, reconConfig);
        PreparedSource gateway = preprocessService.prepare(gatewayDescriptor, today, reconConfig);

        Hop1Report report = hop1Pipeline.run(
                ledger.getPool(), gateway.getPool(), gateway.getRefundLinkage(), reconConfig);

        // Print the full human-readable report.
        System.out.println(reportPrinter.render(report));

        return new Hop1Outcome(report, gateway);
    }

    private void runHop2(Path tempDir, LocalDate today, Hop1Outcome hop1) throws Exception {
        log.info("Starting Hop 2 demo run...");

        Path bankCsv = copyResource("data/bank_statement.csv", tempDir.resolve("bank_statement.csv"));

        SourceDescriptor bankDescriptor = new SourceDescriptor(
                BANK_SOURCE, SourceType.BANK_STATEMENT, bankCsv.toString(), FileFormat.CSV);
        PreparedSource bank = preprocessService.prepare(bankDescriptor, today, reconConfig);

        Hop2Report hop2Report = hop2Pipeline.run(
                hop1.report(),
                hop1.gateway().getRefundLinkage(),
                bank.getPool(),
                today,
                reconConfig);

        System.out.println(hop2ReportPrinter.render(hop2Report));
    }

    private Path copyResource(String classpathLocation, Path target) throws Exception {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    /**
     * What Hop 1 hands to Hop 2: its report, and the prepared gateway source whose
     * refund linkage Check 1b needs. Kept as a record so the handoff is explicit
     * rather than re-preparing the gateway file a second time.
     */
    private record Hop1Outcome(Hop1Report report, PreparedSource gateway) {
    }
}
