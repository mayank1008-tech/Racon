package com.recon.ai.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * The model's Step 3.3 answer: one batch-level narrative over the whole run.
 *
 * <p>Built from <b>Java-computed statistics only</b> — status distributions, an
 * exception-frequency table, and the top ranked impacts. The model is given no raw rows,
 * so it can narrate the numbers but cannot recount them.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class BatchSummary {

    private final String healthAssessment;
    private final List<String> systemicIssues;
    private final List<String> recommendations;

    @JsonCreator
    public BatchSummary(
            @JsonProperty("health_assessment") String healthAssessment,
            @JsonProperty("systemic_issues") List<String> systemicIssues,
            @JsonProperty("recommendations") List<String> recommendations) {
        this.healthAssessment = healthAssessment;
        this.systemicIssues = (systemicIssues == null) ? List.of() : List.copyOf(systemicIssues);
        this.recommendations = (recommendations == null) ? List.of() : List.copyOf(recommendations);
    }

    /** Overall read on the batch, in a sentence or two. */
    public String getHealthAssessment() {
        return healthAssessment;
    }

    /** Problems that appear to affect many records rather than one. */
    public List<String> getSystemicIssues() {
        return systemicIssues;
    }

    /** Suggested next actions for the operations team. */
    public List<String> getRecommendations() {
        return recommendations;
    }

    public boolean hasContent() {
        return (healthAssessment != null && !healthAssessment.isBlank())
                || !systemicIssues.isEmpty()
                || !recommendations.isEmpty();
    }

    @Override
    public String toString() {
        return "BatchSummary{issues=" + systemicIssues.size()
                + ", recommendations=" + recommendations.size() + "}";
    }
}
