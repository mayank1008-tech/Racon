package com.recon.ingest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How one source column maps to a canonical field, plus the transform and any
 * transform parameters (a {@code value_map} for status normalization, a
 * {@code format} for date parsing).
 *
 * <p>Deserialized from the mapping JSON produced by the LLM (Step 1.2) or from
 * a hand-written manual mapping config.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ColumnMapping {

    @JsonProperty("canonical_field")
    private String canonicalField;

    @JsonProperty("transform")
    private String transform;

    @JsonProperty("format")
    private String format;

    @JsonProperty("value_map")
    private Map<String, String> valueMap = new LinkedHashMap<>();

    public ColumnMapping() {
    }

    public ColumnMapping(String canonicalField, String transform) {
        this.canonicalField = canonicalField;
        this.transform = transform;
    }

    public String getCanonicalField() {
        return canonicalField;
    }

    public void setCanonicalField(String canonicalField) {
        this.canonicalField = canonicalField;
    }

    public String getTransform() {
        return transform;
    }

    public void setTransform(String transform) {
        this.transform = transform;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public Map<String, String> getValueMap() {
        return valueMap;
    }

    public void setValueMap(Map<String, String> valueMap) {
        this.valueMap = (valueMap == null) ? new LinkedHashMap<>() : valueMap;
    }

    public CanonicalField resolveField() {
        return CanonicalField.fromJson(canonicalField);
    }

    public TransformType resolveTransform() {
        return TransformType.fromJson(transform);
    }
}
