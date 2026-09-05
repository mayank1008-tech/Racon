package com.recon.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.recon.ai.model.AiSeverity;
import com.recon.ai.model.ExceptionCase;
import com.recon.ai.model.RootCauseCategory;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop1.enums.Hop1Status;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Exception;
import com.recon.model.hop2.enums.Hop2Status;
import com.recon.pipeline.hop1.Hop1Report;
import com.recon.pipeline.hop2.Hop2Report;
import com.recon.util.MoneyUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Builds the two prompts Phase 3 sends, and the JSON Schemas that constrain the replies.
 *
 * <p><b>The prompts state what the model may not do.</b> Three standing rules appear in
 * both: the deterministic status is final and may not be disputed; no monetary amount may
 * be computed or restated beyond the ones supplied; answer only with the requested JSON.
 * They are there because the failure mode that matters here is not a refusal — it is a
 * fluent, plausible paragraph that quietly contradicts the engine or invents a figure, in a
 * report someone will act on.
 *
 * <p>Every amount is rendered through
 * {@link MoneyUtils#paiseToRupeeString(Long)} — the same formatter the deterministic reports
 * use, so a figure a reader sees in the AI section is character-for-character the figure
 * they saw above it.
 */
@Component
public class AiPromptBuilder {

    private static final int PASS_EVIDENCE_NAME_LIMIT = 6;

    private static final int SUMMARY_TOP_CASE_LIMIT = 10;

    private final ObjectMapper objectMapper = new ObjectMapper();

    // ------------------------------------------------------------------
    // Step 3.1 — one exception case
    // ------------------------------------------------------------------

    public String buildCasePrompt(ExceptionCase c) {
        StringBuilder sb = new StringBuilder();

        sb.append("You are a senior payment reconciliation analyst reviewing one exception "
                + "raised by an automated reconciliation engine.\n\n");
        sb.append("RULES — these override anything you infer from the data:\n");
        sb.append("1. The engine has already decided this record's status deterministically. "
                + "Explain it; do not dispute, re-derive or contradict it.\n");
        sb.append("2. Do not compute, estimate or restate any monetary amount other than the "
                + "amounts given below. The financial impact has already been calculated.\n");
        sb.append("3. If the evidence does not support a confident root cause, say so and "
                + "choose UNKNOWN. A hedged honest answer is more useful than a confident "
                + "guess.\n");
        sb.append("4. Reply with the requested JSON object only.\n\n");

        sb.append("severity must be one of: ").append(severityVocabulary()).append('\n');
        sb.append("root_cause_category must be one of: ")
                .append(joinNames(RootCauseCategory.values())).append("\n\n");

        sb.append("=== CASE ").append(c.getCaseId())
                .append("  (").append(c.getKind()).append(") ===\n");
        appendVerdict(sb, c);
        appendRecords(sb, c);
        appendSettlementBatch(sb, c.getSettlementGroup());
        appendEvidence(sb, "HOP 1 EVIDENCE (record level)", c.getHop1Evidence());
        appendEvidence(sb, "HOP 2 EVIDENCE (settlement-batch level)", c.getHop2Evidence());
        appendNotes(sb, c);

        sb.append("\nExplain what most likely happened, how serious it is, what a human "
                + "should do next, and who is exposed financially.\n");
        return sb.toString();
    }

    private void appendVerdict(StringBuilder sb, ExceptionCase c) {
        sb.append("Engine verdict (final, not up for revision):\n");
        sb.append("  Hop 1 (ledger -> gateway)    : ").append(nullSafe(c.getHop1Status())).append('\n');
        sb.append("  Hop 2 (settlement -> bank)   : ").append(nullSafe(c.getHop2Status())).append('\n');
        sb.append("  Combined                     : ").append(nullSafe(c.getCombinedStatus())).append('\n');
        sb.append("  Exception codes              : ").append(c.getAllExceptionCodes()).append('\n');
        sb.append("  Quantified financial impact  : INR ")
                .append(MoneyUtils.paiseToRupeeString(c.getFinancialImpactPaise()))
                .append("  [basis: ").append(c.getImpactBasis()).append("]\n");
        if (c.getHop1PairingMethod() != null) {
            sb.append(String.format("  Hop 1 pairing                : %s (confidence %.2f)%n",
                    c.getHop1PairingMethod(), c.getHop1PairingConfidence()));
        }
        if (c.getHop2PairingMethod() != null) {
            sb.append(String.format("  Hop 2 pairing                : %s (confidence %.2f)%n",
                    c.getHop2PairingMethod(), c.getHop2PairingConfidence()));
        }
    }

    private void appendRecords(StringBuilder sb, ExceptionCase c) {
        appendRecord(sb, "LEDGER RECORD (our books)", c.getLedgerRecord());
        appendRecord(sb, "GATEWAY RECORD (payment processor)", c.getGatewayRecord());
        appendRecord(sb, "BANK RECORD (credit line)", c.getBankRecord());
    }

    /**
     * One record's fields, omitting absent ones.
     *
     * <p>Absent fields are left out rather than printed as "null": a missing field is often
     * the point of the exception, and a wall of nulls invites the model to explain the wrong
     * one. What is present is what the sources actually said.
     */
    private void appendRecord(StringBuilder sb, String heading, CanonicalRecord r) {
        if (r == null) {
            return;
        }
        sb.append('\n').append(heading).append(":\n");
        appendField(sb, "source", r.getSourceName() + " row#" + r.getSourceRowNumber());
        appendField(sb, "order_id", r.getOrderId());
        appendField(sb, "payment_id", r.getPaymentId());
        appendField(sb, "reference_payment_id", r.getReferencePaymentId());
        appendField(sb, "settlement_id", r.getSettlementId());
        appendField(sb, "utr", r.getUtr());
        appendMoney(sb, "gross_amount", r.getGrossAmount());
        appendMoney(sb, "net_amount", r.getNetAmount());
        appendMoney(sb, "mdr_fee", r.getMdrFee());
        appendMoney(sb, "gst_on_mdr", r.getGstOnMdr());
        appendMoney(sb, "tds_deducted", r.getTdsDeducted());
        appendMoney(sb, "adjustment_amount", r.getAdjustmentAmount());
        appendField(sb, "currency", r.getCurrency());
        appendField(sb, "transaction_date", r.getTransactionDate());
        appendField(sb, "settlement_date", r.getSettlementDate());
        appendField(sb, "status", r.getStatus());
        appendField(sb, "payment_method", r.getPaymentMethod());
        appendField(sb, "transaction_type", r.getTransactionType());
        appendField(sb, "description", r.getDescription());
        if (r.getPreMatchFlags() != null && !r.getPreMatchFlags().isEmpty()) {
            appendField(sb, "pre_match_flags", r.getPreMatchFlags());
        }
    }

    /**
     * The batch a record was settled in. Included because Hop 2's verdict is about the
     * batch, not the record: without the batch total and member count, a settlement
     * shortfall printed against one row is unexplainable.
     */
    private void appendSettlementBatch(StringBuilder sb, SettlementGroup group) {
        if (group == null) {
            return;
        }
        sb.append("\nSETTLEMENT BATCH ").append(group.getSettlementId()).append(":\n");
        appendField(sb, "records_in_batch", group.getRecordCount());
        appendMoney(sb, "expected_payout_sum_of_net", group.getExpectedSettlementAmountPaise());
        appendMoney(sb, "refund_sum_in_batch", group.getRefundSumInBatchPaise());
        appendField(sb, "refunds_in_batch", group.getRefundsInBatch().size());
        appendField(sb, "expected_settlement_date",
                group.getExpectedSettlementDate()
                        + (group.isExpectedDateDerived() ? " (derived from transaction dates)" : ""));
        appendField(sb, "batch_utr", group.getUtr());
        if (group.hasConflictingUtrs()) {
            appendField(sb, "utr_conflict", "members carry more than one UTR");
        }
        if (group.hasUnreconciledMembers()) {
            appendField(sb, "unreconciled_members", group.getUnreconciledCount()
                    + " of " + group.getRecordCount()
                    + " captures in this batch were never matched to a ledger record");
        }
    }

    /**
     * Findings from one hop. FAIL and UNAVAILABLE are listed in full with their detail maps;
     * PASS findings are named up to a cap and then counted.
     *
     * <p>PASS evidence is included at all because "the gross amount matched exactly" is
     * genuinely useful context for explaining a fee break — it rules out a whole class of
     * cause. It is capped because on a clean-but-for-one-thing record it is most of the
     * evidence and would crowd out the failures.
     */
    private void appendEvidence(StringBuilder sb, String heading, List<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return;
        }
        sb.append('\n').append(heading).append(":\n");
        List<String> passTypes = new ArrayList<>();
        for (Evidence e : evidence) {
            if (e.getCategory() == EvidenceCategory.PASS) {
                passTypes.add(String.valueOf(e.getType()));
                continue;
            }
            sb.append("  [").append(e.getCategory()).append("] ").append(e.getType());
            if (!e.getDetails().isEmpty()) {
                sb.append(' ').append(e.getDetails());
            }
            sb.append('\n');
        }
        if (!passTypes.isEmpty()) {
            int shown = Math.min(PASS_EVIDENCE_NAME_LIMIT, passTypes.size());
            sb.append("  [PASS] ").append(String.join(", ", passTypes.subList(0, shown)));
            if (passTypes.size() > shown) {
                sb.append(" (and ").append(passTypes.size() - shown).append(" more checks passed)");
            }
            sb.append('\n');
        }
    }

    private void appendNotes(StringBuilder sb, ExceptionCase c) {
        if (isBlank(c.getHop1Note()) && isBlank(c.getHop2Note())
                && isBlank(c.getOrphanDescription())) {
            return;
        }
        sb.append("\nENGINE NOTES:\n");
        if (!isBlank(c.getHop1Note())) {
            sb.append("  hop 1: ").append(c.getHop1Note()).append('\n');
        }
        if (!isBlank(c.getHop2Note())) {
            sb.append("  hop 2: ").append(c.getHop2Note()).append('\n');
        }
        if (!isBlank(c.getOrphanDescription())) {
            sb.append("  orphan: ").append(c.getOrphanDescription()).append('\n');
        }
    }

    /**
     * The Step 3.1 reply shape.
     */
    public ObjectNode caseResponseSchema() {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");

        stringProperty(properties, "explanation",
                "What most likely happened, in two to four sentences, grounded in the evidence given.");
        enumProperty(properties, "severity", severityChoices(),
                "How urgently a human should act on this.");
        stringProperty(properties, "recommended_action",
                "The concrete next step for the operations team.");
        enumProperty(properties, "root_cause_category", namesOf(RootCauseCategory.values()),
                "The single best-fitting root cause category.");
        stringProperty(properties, "financial_impact_note",
                "Who is out of pocket and whether the amount is recoverable. "
                        + "Do not state a number.");

        requireAll(schema, "explanation", "severity", "recommended_action",
                "root_cause_category", "financial_impact_note");
        return schema;
    }

    // ------------------------------------------------------------------
    // Step 3.3 — batch-level summary
    // ------------------------------------------------------------------

    /**
     * The Step 3.3 prompt: <b>statistics only</b>, all computed in Java.
     */
    public String buildBatchSummaryPrompt(Hop1Report hop1Report,
                                          Hop2Report hop2Report,
                                          List<ExceptionCase> ranked) {
        StringBuilder sb = new StringBuilder();

        sb.append("You are a senior payment reconciliation analyst writing the management "
                + "summary for one reconciliation run.\n\n");
        sb.append("RULES — these override anything you infer from the data:\n");
        sb.append("1. Every figure below was computed by the reconciliation engine. Use them "
                + "as given; do not recompute, re-add or adjust any of them.\n");
        sb.append("2. Do not introduce any number that is not below.\n");
        sb.append("3. Judge only what the statistics support. If the run looks healthy, say "
                + "so plainly rather than manufacturing concerns.\n");
        sb.append("4. Reply with the requested JSON object only.\n\n");

        sb.append("=== HOP 1 (ledger -> payment gateway), per ledger record ===\n");
        appendField(sb, "ledger_records", hop1Report.getTotalLedgerRecords());
        appendField(sb, "match_rate", String.format("%.2f%%", hop1Report.getMatchRate() * 100));
        for (Hop1Status status : Hop1Status.values()) {
            appendField(sb, status.name().toLowerCase(),
                    hop1Report.getStatusCounts().getOrDefault(status, 0));
        }
        appendField(sb, "gateway_orphans_no_ledger_row", hop1Report.getOrphans().size());

        sb.append("\n=== HOP 2 (settlement batch -> bank), per settlement batch ===\n");
        appendField(sb, "settlement_batches", hop2Report.getTotalGroups());
        appendField(sb, "gateway_records_covered", hop2Report.getTotalGroupedRecords());
        appendField(sb, "match_rate", String.format("%.2f%%", hop2Report.getMatchRate() * 100));
        for (Hop2Status status : Hop2Status.values()) {
            appendField(sb, status.name().toLowerCase(),
                    hop2Report.getStatusCounts().getOrDefault(status, 0));
        }
        appendField(sb, "batches_containing_unreconciled_captures",
                hop2Report.getGroupsWithUnreconciledMembersCount());
        appendField(sb, "captures_awaiting_a_payout_batch", hop2Report.getUnbatchedCount());
        appendField(sb, "records_with_no_settlement_id", hop2Report.getUngroupableCount());
        appendField(sb, "bank_credits_no_batch_claimed", hop2Report.getOrphans().size());

        sb.append("\n=== COMBINED STATUS (hop 1 x hop 2), per gateway record ===\n");
        for (CombinedStatus status : CombinedStatus.values()) {
            appendField(sb, status.name().toLowerCase(),
                    hop2Report.getCombinedStatusCounts().getOrDefault(status, 0));
        }

        appendExceptionFrequency(sb, ranked);
        appendTopCases(sb, ranked);

        sb.append("\nAssess the overall health of this run, identify the issues that look "
                + "systemic rather than one-off, and recommend what the operations team "
                + "should do.\n");
        return sb.toString();
    }

    /**
     * How often each exception code occurs across every case.
     *
     * <p>The single most useful input to "what is systemic here?": one code accounting for
     * most of the list is a process problem, whereas a flat spread is ordinary noise. Counted
     * in Java for the reason in the method-level note above.
     */
    private void appendExceptionFrequency(StringBuilder sb, List<ExceptionCase> ranked) {
        Map<Hop1Exception, Integer> hop1Counts = new EnumMap<>(Hop1Exception.class);
        Map<Hop2Exception, Integer> hop2Counts = new EnumMap<>(Hop2Exception.class);
        for (ExceptionCase c : ranked) {
            for (Hop1Exception e : c.getHop1Exceptions()) {
                hop1Counts.merge(e, 1, Integer::sum);
            }
            for (Hop2Exception e : c.getHop2Exceptions()) {
                hop2Counts.merge(e, 1, Integer::sum);
            }
        }

        sb.append("\n=== EXCEPTION CODE FREQUENCY across ").append(ranked.size())
                .append(" exception cases ===\n");
        if (hop1Counts.isEmpty() && hop2Counts.isEmpty()) {
            sb.append("  (no exception codes raised)\n");
            return;
        }
        // EnumMap iteration is declaration order — a fixed sequence, not a hash order, so
        // the prompt is byte-identical across runs on the same data.
        for (Map.Entry<Hop1Exception, Integer> entry : hop1Counts.entrySet()) {
            appendField(sb, "hop1." + entry.getKey().name().toLowerCase(), entry.getValue());
        }
        for (Map.Entry<Hop2Exception, Integer> entry : hop2Counts.entrySet()) {
            appendField(sb, "hop2." + entry.getKey().name().toLowerCase(), entry.getValue());
        }
    }

    private void appendTopCases(StringBuilder sb, List<ExceptionCase> ranked) {
        long totalImpact = 0;
        for (ExceptionCase c : ranked) {
            totalImpact += c.getFinancialImpactPaise();
        }

        sb.append("\n=== LARGEST EXPOSURES (engine-computed, ranked) ===\n");
        appendField(sb, "total_quantified_exposure_inr", MoneyUtils.paiseToRupeeString(totalImpact));
        sb.append("  (a sum of per-case magnitudes; a settlement-batch discrepancy is counted "
                + "against each member record rather than divided between them)\n");
        int shown = Math.min(SUMMARY_TOP_CASE_LIMIT, ranked.size());
        for (int i = 0; i < shown; i++) {
            ExceptionCase c = ranked.get(i);
            sb.append(String.format("  %2d. %-24s INR %-14s %-26s %s%n",
                    i + 1,
                    c.getCaseId(),
                    MoneyUtils.paiseToRupeeString(c.getFinancialImpactPaise()),
                    nullSafe(c.getCombinedStatus()),
                    c.getAllExceptionCodes()));
        }
        if (ranked.size() > shown) {
            // Always stated: a truncated list presented without its remainder reads as a
            // complete one.
            sb.append("  ... and ").append(ranked.size() - shown)
                    .append(" further exception cases of lower quantified impact\n");
        }
    }

    public ObjectNode batchSummaryResponseSchema() {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");

        stringProperty(properties, "health_assessment",
                "Two to four sentences on the overall health of this reconciliation run.");
        stringArrayProperty(properties, "systemic_issues",
                "Issues that appear to affect many records rather than one. Empty if none do.");
        stringArrayProperty(properties, "recommendations",
                "Concrete next steps for the operations team, most important first.");

        requireAll(schema, "health_assessment", "systemic_issues", "recommendations");
        return schema;
    }

    // ------------------------------------------------------------------
    // Schema and formatting helpers
    // ------------------------------------------------------------------

    private void stringProperty(ObjectNode properties, String name, String description) {
        ObjectNode node = properties.putObject(name);
        node.put("type", "string");
        node.put("description", description);
    }

    private void stringArrayProperty(ObjectNode properties, String name, String description) {
        ObjectNode node = properties.putObject(name);
        node.put("type", "array");
        node.put("description", description);
        node.putObject("items").put("type", "string");
    }

    private void enumProperty(ObjectNode properties, String name,
                              List<String> values, String description) {
        ObjectNode node = properties.putObject(name);
        node.put("type", "string");
        node.put("description", description);
        ArrayNode allowed = node.putArray("enum");
        for (String value : values) {
            allowed.add(value);
        }
    }

    private void requireAll(ObjectNode schema, String... names) {
        ArrayNode required = schema.putArray("required");
        for (String name : names) {
            required.add(name);
        }
    }

    /** Every severity except the parse-fallback {@code UNKNOWN} — see the schema note. */
    private List<String> severityChoices() {
        List<String> choices = new ArrayList<>();
        for (AiSeverity severity : AiSeverity.values()) {
            if (severity != AiSeverity.UNKNOWN) {
                choices.add(severity.name());
            }
        }
        return choices;
    }

    private String severityVocabulary() {
        return String.join(" | ", severityChoices());
    }

    private List<String> namesOf(Enum<?>[] values) {
        List<String> names = new ArrayList<>(values.length);
        for (Enum<?> value : values) {
            names.add(value.name());
        }
        return names;
    }

    private String joinNames(Enum<?>[] values) {
        StringJoiner joiner = new StringJoiner(" | ");
        for (Enum<?> value : values) {
            joiner.add(value.name());
        }
        return joiner.toString();
    }

    private void appendField(StringBuilder sb, String key, Object value) {
        if (value == null) {
            return;
        }
        String text = String.valueOf(value);
        if (text.isBlank() || "null".equals(text)) {
            return;
        }
        sb.append("  ").append(key).append(": ").append(text).append('\n');
    }

    private void appendMoney(StringBuilder sb, String key, Long paise) {
        if (paise == null) {
            return;
        }
        sb.append("  ").append(key).append(": INR ")
                .append(MoneyUtils.paiseToRupeeString(paise)).append('\n');
    }

    private String nullSafe(Object value) {
        return (value == null) ? "n/a" : String.valueOf(value);
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
