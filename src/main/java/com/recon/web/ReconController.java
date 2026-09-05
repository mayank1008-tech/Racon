package com.recon.web;

import com.recon.ai.model.BatchSummary;
import com.recon.ai.model.ExceptionCase;
import com.recon.engine.ReconEngine;
import com.recon.engine.ReconRun;
import com.recon.eval.EvaluationReport;
import com.recon.ingest.ManualSchemaMapper;
import com.recon.ingest.SchemaMapping;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.recon.web.dto.CaseDetailDto;
import com.recon.web.dto.ExceptionRowDto;
import com.recon.web.dto.SummaryDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE;

/**
 * The HTTP surface: run a batch, read its scoreboard, page its exception queue, open one case.
 *
 * <p><b>Read-only by design.</b> Only the two run endpoints accept input, and what they accept is
 * a set of input files — never a verdict, a status override, or a case annotation. Everything else
 * is a GET. So the browser cannot become a second way to decide whether a row reconciled, which
 * keeps the engine the single author of every figure the UI displays.
 *
 * <p><b>No authentication.</b> This is an unauthenticated local demo server: anyone who can reach
 * the port can upload files and read results. That is acceptable for a laptop-bound demo and is
 * called out here rather than left implicit — before this were exposed beyond localhost it would
 * need auth on the upload endpoint at minimum, since {@code POST /api/run/upload} writes
 * caller-supplied bytes to a temp directory and reconciles them.
 *
 * <p>Uploads are capped (see {@link #MAX_UPLOAD_BYTES}) and written to a per-run temp directory
 * under names this class chooses, not names the caller supplies — an uploaded filename is
 * attacker-controlled and joining it onto a path is how a demo becomes a directory traversal.
 */
@RestController
@RequestMapping("/api")
public class ReconController {

    private static final Logger log = LoggerFactory.getLogger(ReconController.class);

    /**
     * Per-file upload ceiling. Generous for a reconciliation batch, small enough that a stray
     * multi-gigabyte upload cannot fill the disk mid-demo.
     */
    private static final long MAX_UPLOAD_BYTES = 32L * 1024 * 1024;

    /**
     * Ceiling for a mapping file. A schema mapping is a few hundred bytes of JSON; anything
     * approaching a megabyte is not one, and rejecting it early keeps a hostile upload from
     * reaching the JSON parser at all.
     */
    private static final long MAX_MAPPING_BYTES = 256L * 1024;

    private static final List<String> DEMO_RESOURCES =
            List.of("data/ledger.json", "data/gateway.csv", "data/bank_statement.xlsx");

    /**
     * The source names {@link ReconEngine#run} stamps on the three feeds. Mapping uploads are
     * registered under these, and both run endpoints clear them first.
     */
    private static final List<String> SOURCE_NAMES = List.of("demo_ledger", "demo_gateway", "demo_bank");

    private final ReconEngine engine;
    private final ReconRunStore store;
    private final ReconDtoMapper mapper;
    private final ManualSchemaMapper schemaMapper;
    private final ObjectMapper json = new ObjectMapper();

    public ReconController(ReconEngine engine,
                           ReconRunStore store,
                           ReconDtoMapper mapper,
                           ManualSchemaMapper schemaMapper) {
        this.engine = engine;
        this.store = store;
        this.mapper = mapper;
        this.schemaMapper = schemaMapper;
    }

    // ------------------------------------------------------------------- run

    /**
     * Reconcile the bundled synthetic batch — the labelled feed the accuracy figures are measured
     * against. Uses the fixed reference date so settlement-age verdicts are reproducible.
     */
    @PostMapping("/run/demo")
    public SummaryDto runDemo() throws IOException {
        // Before anything else, drop mappings a previous upload registered. The bundled batch
        // must be read through its own bundled mappings or the accuracy figure describes a
        // different feed than the one it names.
        clearRegisteredMappings();

        Path tempDir = Files.createTempDirectory("recon-web-demo");
        ReconRun run = engine.run(
                store.nextRunId(),
                copyResource(DEMO_RESOURCES.get(0), tempDir.resolve("ledger.json")),
                copyResource(DEMO_RESOURCES.get(1), tempDir.resolve("gateway.csv")),
                copyResource(DEMO_RESOURCES.get(2), tempDir.resolve("bank_statement.xlsx")),
                ReconEngine.DEMO_REFERENCE_DATE);
        store.put(run);
        return mapper.toSummary(run);
    }

    /**
     * Reconcile three uploaded feeds, optionally with the three mapping files that describe
     * their columns.
     *
     * <p>{@code referenceDate} is accepted rather than defaulted to today because settlement-age
     * thresholds are relative to it: a batch exported last month judged against today's date would
     * report every pending settlement as overdue, which is an artefact of the clock, not a finding.
     *
     * <p>Each mapping part is optional and independent: omit one and that source falls back to the
     * bundled {@code mappings/demo_*.mapping.json} on the classpath. Column names are resolved
     * only from mapping files — there is no inference step — so an upload whose headers differ
     * from the demo's needs its mapping supplied here.
     *
     * <p>The accuracy section will report itself inapplicable for an unlabelled feed, with the
     * reason stated. That is the honest outcome — the ground truth belongs to the bundled batch,
     * and scoring an arbitrary upload against it would produce a meaningless number.
     */
    @PostMapping("/run/upload")
    public SummaryDto runUpload(@RequestParam("ledger") MultipartFile ledgerFile,
                                @RequestParam("gateway") MultipartFile gatewayFile,
                                @RequestParam("bank") MultipartFile bankFile,
                                @RequestParam(value = "ledgerMapping", required = false) MultipartFile ledgerMapping,
                                @RequestParam(value = "gatewayMapping", required = false) MultipartFile gatewayMapping,
                                @RequestParam(value = "bankMapping", required = false) MultipartFile bankMapping,
                                @RequestParam(value = "referenceDate", required = false) String referenceDate)
            throws IOException {

        LocalDate today = parseReferenceDate(referenceDate);

        // Clear first, then register only what this request supplied, so a mapping left over
        // from an earlier upload cannot silently reinterpret this one.
        clearRegisteredMappings();
        registerMapping("demo_ledger", ledgerMapping, "ledgerMapping");
        registerMapping("demo_gateway", gatewayMapping, "gatewayMapping");
        registerMapping("demo_bank", bankMapping, "bankMapping");

        Path dir = Files.createTempDirectory("recon-web-upload");

        Path ledger = store(ledgerFile, dir, "ledger");
        Path gateway = store(gatewayFile, dir, "gateway");
        Path bank = store(bankFile, dir, "bank_statement");

        ReconRun run = engine.run(store.nextRunId(), ledger, gateway, bank, today);
        this.store.put(run);
        return mapper.toSummary(run);
    }

    /**
     * The bundled mapping file for one source, so a user can download a working example, edit it
     * for their own column names, and upload it back on the next run.
     *
     * @param source one of {@code ledger}, {@code gateway}, {@code bank}
     */
    @GetMapping(value = "/mapping/template/{source}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> mappingTemplate(@PathVariable String source) throws IOException {
        String name = "demo_" + source;
        if (!SOURCE_NAMES.contains(name)) {
            throw new ResponseStatusException(BAD_REQUEST,
                    "source must be one of ledger, gateway, bank");
        }
        ClassPathResource resource = new ClassPathResource("mappings/" + name + ".mapping.json");
        if (!resource.exists()) {
            throw new ResponseStatusException(NOT_FOUND, "No bundled mapping for '" + source + "'");
        }
        try (InputStream in = resource.getInputStream()) {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + name + ".mapping.json\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(in.readAllBytes());
        }
    }

    // ------------------------------------------------------------------ read

    @GetMapping("/summary")
    public SummaryDto summary(@RequestParam(value = "runId", required = false) String runId) {
        return mapper.toSummary(requireRun(runId));
    }

    /**
     * The exception queue, ranked by financial impact.
     *
     * @param code   optional exception-code filter, matched against the case's codes
     * @param kind   optional {@code ExceptionCaseKind} filter
     * @param limit  optional cap; the total is always reported so a truncated view says so
     */
    @GetMapping("/exceptions")
    public Map<String, Object> exceptions(@RequestParam(value = "runId", required = false) String runId,
                                          @RequestParam(value = "code", required = false) String code,
                                          @RequestParam(value = "kind", required = false) String kind,
                                          @RequestParam(value = "limit", required = false) Integer limit) {
        ReconRun run = requireRun(runId);
        List<ExceptionRowDto> all = mapper.toExceptionRows(run);

        List<ExceptionRowDto> filtered = all.stream()
                .filter(r -> code == null || code.isBlank() || r.codes().contains(code))
                .filter(r -> kind == null || kind.isBlank() || kind.equals(r.kind()))
                .toList();

        List<ExceptionRowDto> page = (limit == null || limit <= 0 || limit >= filtered.size())
                ? filtered
                : filtered.subList(0, limit);

        // total and returned are both reported so a capped response is self-describing — a
        // truncated exception list that looked complete would undercut the "honest" claim.
        return Map.of(
                "runId", run.runId(),
                "total", all.size(),
                "matching", filtered.size(),
                "returned", page.size(),
                "rows", page);
    }

    @GetMapping("/case/{caseId}")
    public CaseDetailDto caseDetail(@PathVariable String caseId,
                                    @RequestParam(value = "runId", required = false) String runId) {
        ReconRun run = requireRun(runId);
        ExceptionCase c = store.findCase(run.runId(), caseId)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND,
                        "No case '" + caseId + "' in run " + run.runId()));
        return mapper.toCaseDetail(run, c);
    }

    /**
     * The evaluation detail: every miss, misdiagnosis and false positive, by name.
     *
     * <p>Returned in full and never truncated. This endpoint exists so the accuracy claim can be
     * checked rather than believed, and a paged list of failures would defeat that.
     */
    @GetMapping("/evaluation")
    public Map<String, Object> evaluation(@RequestParam(value = "runId", required = false) String runId) {
        ReconRun run = requireRun(runId);
        EvaluationReport e = run.evaluation();
        return Map.of(
                "runId", run.runId(),
                "applicable", e.applicable(),
                "inapplicableReason", e.inapplicableReason() == null ? "" : e.inapplicableReason(),
                "outcomes", e.outcomes());
    }

    /** The AI's run-level commentary, or an empty object when the layer did not run. */
    @GetMapping("/ai/summary")
    public Map<String, Object> aiSummary(@RequestParam(value = "runId", required = false) String runId) {
        ReconRun run = requireRun(runId);
        BatchSummary summary = run.aiReport().getBatchSummary();
        return Map.of(
                "runId", run.runId(),
                "status", run.aiReport().getBatchSummaryStatus().name(),
                "skipReason", run.aiReport().getSkipReason() == null ? "" : run.aiReport().getSkipReason(),
                "healthAssessment", summary == null ? "" : nullToEmpty(summary.getHealthAssessment()),
                "systemicIssues", summary == null ? List.of() : summary.getSystemicIssues(),
                "recommendations", summary == null ? List.of() : summary.getRecommendations());
    }

    /**
     * The exception queue as CSV, for the reviewer who will actually work it in a spreadsheet.
     *
     * <p>Exported in ranked order with the impact basis attached, so the file is as auditable as
     * the screen it came from.
     */
    @GetMapping(value = "/exceptions.csv", produces = "text/csv")
    public ResponseEntity<String> exceptionsCsv(
            @RequestParam(value = "runId", required = false) String runId) {
        ReconRun run = requireRun(runId);
        StringBuilder sb = new StringBuilder();
        sb.append("case_id,kind,order_id,settlement_id,source,row,txn_date,amount,"
                + "impact,impact_basis,codes,hop1_status,combined_status,seeded_anomaly\n");
        for (ExceptionRowDto r : mapper.toExceptionRows(run)) {
            sb.append(csv(r.caseId())).append(',')
                    .append(csv(r.kind())).append(',')
                    .append(csv(r.orderId())).append(',')
                    .append(csv(r.settlementId())).append(',')
                    .append(csv(r.sourceName())).append(',')
                    .append(r.sourceRowNumber()).append(',')
                    .append(csv(r.transactionDate())).append(',')
                    .append(csv(r.amountDisplay())).append(',')
                    .append(csv(r.impactDisplay())).append(',')
                    .append(csv(r.impactBasis())).append(',')
                    .append(csv(String.join(" | ", r.codes()))).append(',')
                    .append(csv(r.hop1Status())).append(',')
                    .append(csv(r.combinedStatus())).append(',')
                    .append(r.seededAnomaly())
                    .append('\n');
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"exceptions-" + run.runId() + ".csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(sb.toString());
    }

    // ---------------------------------------------------------------- helpers

    private void clearRegisteredMappings() {
        SOURCE_NAMES.forEach(schemaMapper::unregister);
    }

    /**
     * Parse one uploaded mapping file and register it against a source name. A null or empty
     * part means "use the bundled mapping", which is the common case and not an error.
     *
     * <p>A malformed mapping produces a 400 naming the parse failure rather than a 500 with a
     * stack trace: the caller wrote the file, so the caller is the one who can fix it.
     */
    private void registerMapping(String sourceName, MultipartFile file, String partName) throws IOException {
        if (file == null || file.isEmpty()) {
            return;
        }
        if (file.getSize() > MAX_MAPPING_BYTES) {
            throw new ResponseStatusException(PAYLOAD_TOO_LARGE,
                    partName + " exceeds the " + (MAX_MAPPING_BYTES / 1024) + " KB mapping limit");
        }
        String filename = file.getOriginalFilename();
        if (filename != null && !filename.toLowerCase().endsWith(".json")) {
            throw new ResponseStatusException(BAD_REQUEST, partName + " must be a .json mapping file");
        }
        SchemaMapping mapping;
        try {
            mapping = json.readValue(file.getBytes(), SchemaMapping.class);
        } catch (IOException | IllegalArgumentException e) {
            throw new ResponseStatusException(BAD_REQUEST,
                    partName + " is not a valid schema mapping: " + e.getMessage());
        }
        if (mapping.getMappings() == null || mapping.getMappings().isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST,
                    partName + " contains no column mappings");
        }
        schemaMapper.register(sourceName, mapping);
        log.info("Registered uploaded mapping for '{}' ({} columns)", sourceName, mapping.getMappings().size());
    }

    private ReconRun requireRun(String runId) {
        return store.find(runId).orElseThrow(() -> new ResponseStatusException(NOT_FOUND,
                "No reconciliation run available yet — POST /api/run/demo first."));
    }

    private LocalDate parseReferenceDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now();
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (RuntimeException e) {
            throw new ResponseStatusException(BAD_REQUEST,
                    "referenceDate must be an ISO date such as 2026-08-31");
        }
    }

    /**
     * Persist one uploaded feed under a name this method chooses.
     *
     * <p>Only the extension is taken from the upload, and only after being matched against a
     * known set — the parser selects on file format, so the extension has to survive, but the
     * caller-supplied basename is discarded rather than joined onto a path.
     */
    private Path store(MultipartFile file, Path dir, String role) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "Missing upload for '" + role + "'");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(PAYLOAD_TOO_LARGE,
                    role + " exceeds the " + (MAX_UPLOAD_BYTES / (1024 * 1024)) + " MB limit");
        }
        Path target = dir.resolve(role + extensionOf(file.getOriginalFilename()));
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        log.info("Stored upload for '{}' ({} bytes) as {}", role, file.getSize(), target.getFileName());
        return target;
    }

    private String extensionOf(String originalFilename) {
        if (originalFilename == null) {
            return ".csv";
        }
        String lower = originalFilename.toLowerCase();
        if (lower.endsWith(".xlsx")) {
            return ".xlsx";
        }
        if (lower.endsWith(".xls")) {
            return ".xls";
        }
        if (lower.endsWith(".tsv")) {
            return ".tsv";
        }
        if (lower.endsWith(".json")) {
            return ".json";
        }
        if (lower.endsWith(".pdf")) {
            return ".pdf";
        }
        return ".csv";
    }

    private Path copyResource(String classpathLocation, Path target) throws IOException {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    private static String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
