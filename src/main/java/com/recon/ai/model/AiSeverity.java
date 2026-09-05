package com.recon.ai.model;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Locale;

/**
 * How urgent the model judges an exception to be.
 */
public enum AiSeverity {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL,

    /**
     * The model returned nothing usable here. A distinct value rather than a null or a
     * silent default, because "the model did not tell us" and "the model said LOW" are
     * different facts and a report that conflates them is lying by omission.
     */
    UNKNOWN;

    /**
     * Lenient parse: anything unrecognised becomes {@link #UNKNOWN}.
     */
    @JsonCreator
    public static AiSeverity fromJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }
}
