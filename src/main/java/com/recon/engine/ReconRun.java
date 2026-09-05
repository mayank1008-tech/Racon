package com.recon.engine;

import com.recon.ai.model.AiReviewReport;
import com.recon.ai.model.ExceptionCase;
import com.recon.eval.EvaluationReport;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Report;

import java.time.LocalDate;
import java.util.List;

/**
 * Everything one reconciliation run produced, in one value.
 *
 * <p>This is the seam between the engine and its two front ends. The console runner prints
 * these fields; the REST layer projects them into JSON. Neither can reach into the pipeline
 * itself, so adding the browser did not add a second code path that could drift from the one
 * the console exercises.
 *
 */
public record ReconRun(String runId,
                       LocalDate referenceDate,
                       List<SourceStat> sources,
                       Timings timings,
                       Hop1Report hop1Report,
                       Hop2Report hop2Report,
                       AiReviewReport aiReport,
                       EvaluationReport evaluation,
                       List<ExceptionCase> cases) {

    /**
     * One ingested feed. {@code mappingStrategy} records how the columns were resolved —
     * the deterministic classpath mapping, or the LLM — because "which schema mapper ran"
     * is the one thing about ingest a reader cannot infer from the numbers.
     */
    public record SourceStat(String sourceName,
                             String sourceType,
                             String fileName,
                             String fileFormat,
                             int recordCount,
                             String mappingStrategy) {
    }

    /** Wall-clock per phase, in milliseconds. Throughput is a scored criterion, so it is measured. */
    public record Timings(long ingestMs, long hop1Ms, long hop2Ms, long aiMs, long evalMs) {

        public long totalMs() {
            return ingestMs + hop1Ms + hop2Ms + aiMs + evalMs;
        }

        /**
         * Records processed per second over the deterministic phases only. The AI phase is
         * excluded because it is network-bound and optional: including it would let a slow
         * LLM response make the engine look slow at the thing it is actually being measured on.
         */
        public double recordsPerSecond(int totalRecords) {
            long ms = ingestMs + hop1Ms + hop2Ms;
            return ms <= 0 ? 0.0 : totalRecords * 1000.0 / ms;
        }
    }

    /** Total records ingested across all feeds. */
    public int totalRecords() {
        return sources.stream().mapToInt(SourceStat::recordCount).sum();
    }
}
