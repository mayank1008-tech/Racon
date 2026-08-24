package com.recon.demo;

import com.recon.config.ReconConfig;
import com.recon.ingest.SourceDescriptor;
import com.recon.model.enums.FileFormat;
import com.recon.model.enums.SourceType;
import com.recon.pipeline.Hop1Pipeline;
import com.recon.pipeline.Hop1Report;
import com.recon.pipeline.ReportPrinter;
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
 * Demo entry point (Section 8: "invoked from a main() method"). Loads the two
 * bundled synthetic CSVs (ledger + gateway) from the classpath, runs the full
 * Hop 1 pipeline, and prints the report to the console.
 *
 * <p>The sample data lives on the classpath; since parsers read from the
 * filesystem, the resources are copied to a temp directory first. The manual
 * schema mapper resolves {@code mappings/<source>.mapping.json} from the
 * classpath, so no API key is required to run this demo.
 */
@Component
public class DemoRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoRunner.class);

    private static final String LEDGER_SOURCE = "demo_ledger";
    private static final String GATEWAY_SOURCE = "demo_gateway";

    private final PreprocessService preprocessService;
    private final Hop1Pipeline hop1Pipeline;
    private final ReportPrinter reportPrinter;
    private final ReconConfig reconConfig;

    public DemoRunner(PreprocessService preprocessService,
                      Hop1Pipeline hop1Pipeline,
                      ReportPrinter reportPrinter,
                      ReconConfig reconConfig) {
        this.preprocessService = preprocessService;
        this.hop1Pipeline = hop1Pipeline;
        this.reportPrinter = reportPrinter;
        this.reconConfig = reconConfig;
    }

    @Override
    public void run(String... args) throws Exception {
        log.info("Starting Hop 1 demo run...");

        Path tempDir = Files.createTempDirectory("recon-demo");
        Path ledgerCsv = copyResource("data/ledger.csv", tempDir.resolve("ledger.csv"));
        Path gatewayCsv = copyResource("data/gateway.csv", tempDir.resolve("gateway.csv"));

        // A fixed reference date keeps the pre-match date sanity check deterministic
        // regardless of when the demo is run.
        LocalDate today = LocalDate.of(2026, 8, 31);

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
    }

    private Path copyResource(String classpathLocation, Path target) throws Exception {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }
}
