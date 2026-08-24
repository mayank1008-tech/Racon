package com.recon.ingest;

import java.util.HashMap;
import java.util.Map;

/**
 * The transform applied to a raw cell value before it is stored in the
 * canonical record (Step 1.2). Mirrors the {@code transform} strings used in
 * mapping configs.
 */
public enum TransformType {
    NONE("none"),
    RUPEES_TO_PAISE("rupees_to_paise"),
    PARSE_DATE("parse_date"),
    STATUS_NORMALIZE("status_normalize"),
    PAYMENT_METHOD_NORMALIZE("payment_method_normalize"),
    TRANSACTION_TYPE_NORMALIZE("transaction_type_normalize");

    private final String jsonName;

    private static final Map<String, TransformType> BY_JSON = new HashMap<>();

    static {
        for (TransformType t : values()) {
            BY_JSON.put(t.jsonName, t);
        }
    }

    TransformType(String jsonName) {
        this.jsonName = jsonName;
    }

    public String getJsonName() {
        return jsonName;
    }

    public static TransformType fromJson(String jsonName) {
        if (jsonName == null || jsonName.trim().isEmpty()) {
            return NONE;
        }
        TransformType t = BY_JSON.get(jsonName.trim());
        if (t == null) {
            throw new IllegalArgumentException("Unknown transform: " + jsonName);
        }
        return t;
    }
}
