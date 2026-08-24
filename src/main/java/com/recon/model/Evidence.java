package com.recon.model;

import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One finding from a validation check (Step 2.3). The {@code details} map holds
 * structured key/values (expected, actual, delta, note, ...) preserved for the
 * audit trail and later AI review.
 *
 * <p>{@code details} is a {@link LinkedHashMap} to keep deterministic ordering
 * of keys in logs and reports.
 */
public class Evidence {

    private final EvidenceType type;
    private final EvidenceCategory category;
    private final Map<String, Object> details;

    public Evidence(EvidenceType type, EvidenceCategory category, Map<String, Object> details) {
        this.type = type;
        this.category = category;
        this.details = (details == null) ? new LinkedHashMap<>() : new LinkedHashMap<>(details);
    }

    public Evidence(EvidenceType type, EvidenceCategory category) {
        this(type, category, new LinkedHashMap<>());
    }

    /**
     * Fluent builder for the common "type + category + a few details" pattern,
     * preserving insertion order.
     */
    public static Builder of(EvidenceType type, EvidenceCategory category) {
        return new Builder(type, category);
    }

    public EvidenceType getType() {
        return type;
    }

    public EvidenceCategory getCategory() {
        return category;
    }

    public Map<String, Object> getDetails() {
        return Collections.unmodifiableMap(details);
    }

    @Override
    public String toString() {
        return type + "(" + category + ")" + (details.isEmpty() ? "" : " " + details);
    }

    public static final class Builder {
        private final EvidenceType type;
        private final EvidenceCategory category;
        private final Map<String, Object> details = new LinkedHashMap<>();

        private Builder(EvidenceType type, EvidenceCategory category) {
            this.type = type;
            this.category = category;
        }

        public Builder detail(String key, Object value) {
            this.details.put(key, value);
            return this;
        }

        public Evidence build() {
            return new Evidence(type, category, details);
        }
    }
}
