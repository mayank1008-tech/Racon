package com.recon.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LLM-based {@link SchemaMapper} (Step 1.2 "AI" path) — scaffold.
 *
 * <p>The intended behavior: send ONLY the header row plus 3–5 sample data rows
 * to an LLM and receive a {@link SchemaMapping} JSON back (the LLM never sees
 * the full data set). That single-shot call is intentionally NOT wired to a
 * live provider here.
 *
 * <p><b>No API keys are hardcoded.</b> The key is read from the
 * {@code RECON_LLM_API_KEY} environment variable. When the key is absent (the
 * default for this hackathon build), this mapper transparently delegates to the
 * provided {@link #fallback} mapper (the {@link ManualSchemaMapper}), keeping
 * the pipeline fully deterministic and runnable with zero secrets.
 *
 * <p>To enable a live call later: set {@code RECON_LLM_API_KEY} and implement
 * {@link #callLlmForMapping(SourceDescriptor, RawTable)} using any Java LLM
 * client (openai-java, Google Gen AI SDK, etc.).
 */
public class LlmSchemaMapper implements SchemaMapper {

    private static final Logger log = LoggerFactory.getLogger(LlmSchemaMapper.class);

    /** Env var name — NEVER hardcode the key value itself. */
    public static final String API_KEY_ENV = "RECON_LLM_API_KEY";

    private static final int SAMPLE_ROW_COUNT = 5;

    private final SchemaMapper fallback;
    private final String apiKey;

    /**
     * @param fallback mapper used when no API key is configured or on any LLM
     *                 error (typically a {@link ManualSchemaMapper})
     */
    public LlmSchemaMapper(SchemaMapper fallback) {
        this(fallback, System.getenv(API_KEY_ENV));
    }

    LlmSchemaMapper(SchemaMapper fallback, String apiKey) {
        this.fallback = fallback;
        this.apiKey = apiKey;
    }

    @Override
    public SchemaMapping mapSchema(SourceDescriptor descriptor, RawTable rawTable) {
        if (!isConfigured()) {
            log.info("{} not set — using manual/fallback schema mapping for source '{}'",
                    API_KEY_ENV, descriptor.getSourceName());
            return fallback.mapSchema(descriptor, rawTable);
        }
        try {
            log.info("Requesting LLM schema mapping for source '{}' (headers + {} sample rows)",
                    descriptor.getSourceName(), Math.min(SAMPLE_ROW_COUNT, rawTable.rowCount()));
            SchemaMapping mapping = callLlmForMapping(descriptor, rawTable);
            if (mapping == null || mapping.isEmpty()) {
                log.warn("LLM returned an empty mapping for '{}' — falling back to manual",
                        descriptor.getSourceName());
                return fallback.mapSchema(descriptor, rawTable);
            }
            return mapping;
        } catch (RuntimeException e) {
            log.warn("LLM schema mapping failed for '{}' ({}). Falling back to manual.",
                    descriptor.getSourceName(), e.toString());
            return fallback.mapSchema(descriptor, rawTable);
        }
    }

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !"YOUR_API_KEY_HERE".equals(apiKey);
    }

    /**
     * Single-shot LLM call producing a {@link SchemaMapping} from the header row
     * and a handful of sample rows. Intentionally unimplemented in this build.
     *
     * <p>Implementation sketch:
     * <ol>
     *   <li>Build a prompt containing {@code rawTable.getHeaders()} and
     *       {@code rawTable.sampleRows(SAMPLE_ROW_COUNT)}.</li>
     *   <li>Instruct the model to return ONLY the mapping JSON in the
     *       {@link SchemaMapping} shape.</li>
     *   <li>Deserialize with Jackson into {@link SchemaMapping}.</li>
     * </ol>
     */
    protected SchemaMapping callLlmForMapping(SourceDescriptor descriptor, RawTable rawTable) {
        throw new UnsupportedOperationException(
                "Live LLM schema mapping is not wired in this build. "
                        + "Set " + API_KEY_ENV + " and implement callLlmForMapping(). "
                        + "Until then, LlmSchemaMapper delegates to the fallback mapper.");
    }
}
