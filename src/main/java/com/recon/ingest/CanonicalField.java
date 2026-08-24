package com.recon.ingest;

import java.util.HashMap;
import java.util.Map;

/**
 * The set of canonical fields a source column may map to (Step 1.2 / 1.3).
 * Each constant carries the snake_case JSON name used in mapping configs.
 */
public enum CanonicalField {
    ORDER_ID("order_id"),
    PAYMENT_ID("payment_id"),
    SETTLEMENT_ID("settlement_id"),
    UTR("utr"),
    GROSS_AMOUNT("gross_amount"),
    NET_AMOUNT("net_amount"),
    MDR_FEE("mdr_fee"),
    GST_ON_MDR("gst_on_mdr"),
    TDS_DEDUCTED("tds_deducted"),
    ADJUSTMENT_AMOUNT("adjustment_amount"),
    CURRENCY("currency"),
    TRANSACTION_DATE("transaction_date"),
    SETTLEMENT_DATE("settlement_date"),
    STATUS("status"),
    PAYMENT_METHOD("payment_method"),
    DESCRIPTION("description"),
    REFERENCE_PAYMENT_ID("reference_payment_id"),
    TRANSACTION_TYPE("transaction_type");

    private final String jsonName;

    private static final Map<String, CanonicalField> BY_JSON = new HashMap<>();

    static {
        for (CanonicalField f : values()) {
            BY_JSON.put(f.jsonName, f);
        }
    }

    CanonicalField(String jsonName) {
        this.jsonName = jsonName;
    }

    public String getJsonName() {
        return jsonName;
    }

    /**
     * Resolve a canonical field from its snake_case JSON name.
     *
     * @throws IllegalArgumentException if the name is unknown (fail fast on a
     *         bad mapping config rather than silently dropping a column)
     */
    public static CanonicalField fromJson(String jsonName) {
        CanonicalField f = jsonName == null ? null : BY_JSON.get(jsonName.trim());
        if (f == null) {
            throw new IllegalArgumentException("Unknown canonical_field: " + jsonName);
        }
        return f;
    }
}
