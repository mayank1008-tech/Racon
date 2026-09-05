package com.recon.ai.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * AI ka answer
 *
 * <p>Unknown properties are ignored, and both enums fall back to {@code UNKNOWN}, so a
 * model that adds a field or invents a token degrades this object rather than destroying
 * it.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiExplanation {

    private final String explanation;
    private final AiSeverity severity;
    private final String recommendedAction;
    private final RootCauseCategory rootCauseCategory;
    private final String financialImpactNote;

    @JsonCreator
    public AiExplanation(
            @JsonProperty("explanation") String explanation,
            @JsonProperty("severity") AiSeverity severity,
            @JsonProperty("recommended_action") String recommendedAction,
            @JsonProperty("root_cause_category") RootCauseCategory rootCauseCategory,
            @JsonProperty("financial_impact_note") String financialImpactNote) {
        this.explanation = explanation;
        // Absent enums normalise here rather than at every read site, so no caller can
        // forget the null check and print "null" into a report.
        this.severity = (severity == null) ? AiSeverity.UNKNOWN : severity;
        this.recommendedAction = recommendedAction;
        this.rootCauseCategory =
                (rootCauseCategory == null) ? RootCauseCategory.UNKNOWN : rootCauseCategory;
        this.financialImpactNote = financialImpactNote;
    }

    /** Plain-language account of what appears to have happened. */
    public String getExplanation() {
        return explanation;
    }

    public AiSeverity getSeverity() {
        return severity;
    }

    /** What a human should do next. */
    public String getRecommendedAction() {
        return recommendedAction;
    }

    public RootCauseCategory getRootCauseCategory() {
        return rootCauseCategory;
    }

    /**
     * A qualitative remark about the exposure — who is out of pocket, whether it is
     * recoverable, whether it recurs. Explicitly <b>not</b> an amount; see the class note.
     */
    public String getFinancialImpactNote() {
        return financialImpactNote;
    }

    /**
     * Whether this explanation carries anything worth printing. A response that parsed
     * but contained only empty strings is a failure wearing a success's clothes.
     */
    public boolean hasContent() {
        return (explanation != null && !explanation.isBlank())
                || (recommendedAction != null && !recommendedAction.isBlank());
    }

    @Override
    public String toString() {
        return "AiExplanation{severity=" + severity
                + ", rootCause=" + rootCauseCategory
                + ", explanation='" + explanation + "'}";
    }
}
