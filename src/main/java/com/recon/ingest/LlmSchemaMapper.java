package com.recon.ingest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.recon.ai.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * LLM-based {@link SchemaMapper} (Step 1.2 "AI" path).
 *
 * <p>Sends ONLY the header row plus 3–5 sample data rows to the {@link LlmClient}
 * and receives a {@link SchemaMapping} JSON back. The full dataset is NEVER sent
 * to the LLM. 
 *
 * <p>If the LLM client is unconfigured or a call fails, this gracefully falls
 * back to the provided {@link ManualSchemaMapper} to preserve determinism.
 */
public class LlmSchemaMapper implements SchemaMapper {

    private static final Logger log = LoggerFactory.getLogger(LlmSchemaMapper.class);

    public static final String API_KEY_ENV = "RECON_LLM_API_KEY";

    private static final int SAMPLE_ROW_COUNT = 5;

    private final SchemaMapper fallback;
    private final LlmClient llmClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public LlmSchemaMapper(SchemaMapper fallback, LlmClient llmClient) {
        this.fallback = fallback;
        this.llmClient = llmClient;
    }

    public boolean isConfigured() {
        return llmClient.isConfigured();
    }

    @Override
    public SchemaMapping mapSchema(SourceDescriptor descriptor, RawTable rawTable) {
        // Disabling LLM mapper temporarily as requested by the user, falling back to manual mapping.
        log.info("LLM schema mapper bypassed by configuration — using manual schema mapping for source '{}'",
                descriptor.getSourceName());
        return fallback.mapSchema(descriptor, rawTable);
    }

    protected SchemaMapping callLlmForMapping(SourceDescriptor descriptor, RawTable rawTable) {
        String prompt = buildPrompt(descriptor, rawTable);
        ObjectNode schema = buildResponseSchema();

        String jsonResponse = llmClient.completeJson(prompt, schema);
        if (jsonResponse == null || jsonResponse.isBlank()) {
            throw new RuntimeException("LLM returned empty completion");
        }

        try {
            return mapper.readValue(jsonResponse, SchemaMapping.class);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to parse LLM JSON response into SchemaMapping: " + e.getMessage(), e);
        }
    }

    private String buildPrompt(SourceDescriptor descriptor, RawTable rawTable) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are an expert data integration engineer. Map the columns of this financial file to our canonical schema.\n");
        sb.append("Source Name: ").append(descriptor.getSourceName()).append("\n");
        sb.append("Source Type: ").append(descriptor.getSourceType().name()).append("\n\n");
        
        sb.append("The canonical fields you can use are: ");
        java.util.List<String> canonicalNames = java.util.Arrays.stream(CanonicalField.values())
            .map(CanonicalField::getJsonName).collect(java.util.stream.Collectors.toList());
        sb.append(String.join(", ", canonicalNames)).append(".\n");
        
        sb.append("The transform types you can use are: ");
        java.util.List<String> transformNames = java.util.Arrays.stream(TransformType.values())
            .map(TransformType::getJsonName).collect(java.util.stream.Collectors.toList());
        sb.append(String.join(", ", transformNames)).append(".\n");
        sb.append("Only include mappings for relevant headers. Omit headers that should be ignored.\n\n");
        
        sb.append("File Headers:\n").append(String.join(", ", rawTable.getHeaders())).append("\n\n");
        
        sb.append("Sample Rows:\n");
        List<Map<String, String>> samples = rawTable.sampleRows(SAMPLE_ROW_COUNT);
        try {
            sb.append(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(samples)).append("\n\n");
        } catch (JsonProcessingException e) {
            sb.append("(failed to serialize samples)\n\n");
        }

        sb.append("Provide a mapping for each relevant header. Include 'format' for dates (e.g. 'yyyy-MM-dd') and 'value_map' for statuses if necessary. Output ONLY the requested JSON schema.");
        return sb.toString();
    }

    private ObjectNode buildResponseSchema() {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "object");
        
        ObjectNode properties = schema.putObject("properties");
        ObjectNode mappingsProp = properties.putObject("mappings");
        mappingsProp.put("type", "object");
        
        ObjectNode mappingDef = mappingsProp.putObject("additionalProperties");
        mappingDef.put("type", "object");
        ObjectNode mappingProps = mappingDef.putObject("properties");
        
        mappingProps.putObject("canonical_field").put("type", "string");
        mappingProps.putObject("transform").put("type", "string");
        mappingProps.putObject("format").put("type", "string");
        
        ObjectNode valueMapProp = mappingProps.putObject("value_map");
        valueMapProp.put("type", "object");
        valueMapProp.putObject("additionalProperties").put("type", "string");
        
        ArrayNode requiredMapping = mappingDef.putArray("required");
        requiredMapping.add("canonical_field");
        requiredMapping.add("transform");
        
        ArrayNode requiredRoot = schema.putArray("required");
        requiredRoot.add("mappings");
        
        return schema;
    }
}
