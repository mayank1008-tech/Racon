package com.recon.model;

import com.recon.model.enums.OrphanType;

/**
 * An unclaimed gateway record after Stage B assignment, subcategorized by
 * Step 2.2 Reverse Orphan Detection.
 */
public class OrphanResult {

    private final CanonicalRecord gatewayRecord;
    private final OrphanType type;
    private final String severity; // "HIGH" | "MEDIUM" (kept as spec's free text)
    private final String description;

    public OrphanResult(CanonicalRecord gatewayRecord,
                        OrphanType type,
                        String severity,
                        String description) {
        this.gatewayRecord = gatewayRecord;
        this.type = type;
        this.severity = severity;
        this.description = description;
    }

    public CanonicalRecord getGatewayRecord() {
        return gatewayRecord;
    }

    public OrphanType getType() {
        return type;
    }

    public String getSeverity() {
        return severity;
    }

    public String getDescription() {
        return description;
    }

    @Override
    public String toString() {
        return "OrphanResult{" +
                "type=" + type +
                ", severity=" + severity +
                ", gateway=" + gatewayRecord +
                ", description='" + description + '\'' +
                '}';
    }
}
