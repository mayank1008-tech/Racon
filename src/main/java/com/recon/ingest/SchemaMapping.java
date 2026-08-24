package com.recon.ingest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The full column → canonical-field mapping for one source (Step 1.2 output).
 * Keys are the exact source header strings; values describe the target field
 * and transform. A {@link LinkedHashMap} preserves column order for
 * deterministic processing and logging.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class SchemaMapping {

    @JsonProperty("mappings")
    private Map<String, ColumnMapping> mappings = new LinkedHashMap<>();

    public SchemaMapping() {
    }

    public SchemaMapping(Map<String, ColumnMapping> mappings) {
        this.mappings = (mappings == null) ? new LinkedHashMap<>() : new LinkedHashMap<>(mappings);
    }

    public Map<String, ColumnMapping> getMappings() {
        return mappings;
    }

    public void setMappings(Map<String, ColumnMapping> mappings) {
        this.mappings = (mappings == null) ? new LinkedHashMap<>() : mappings;
    }

    public boolean isEmpty() {
        return mappings.isEmpty();
    }
}
