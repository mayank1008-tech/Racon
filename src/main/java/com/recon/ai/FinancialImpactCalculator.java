package com.recon.ai;

import com.recon.ai.model.ExceptionCase;
import com.recon.ai.model.ExceptionCaseKind;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop2.enums.CombinedStatus;
import com.recon.model.hop2.enums.Hop2Exception;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Puts a rupee figure on an {@link ExceptionCase}, in Java, deterministically.
 *
 * <p><b>Precedence.</b> Four rules, first match wins:
 *
 * <ol>
 *   <li>the largest {@code |delta|} on any <b>FAIL</b> evidence — the discrepancy the
 *       engine itself named;</li>
 *   <li>else the largest {@code |amount|} on any FAIL evidence;</li>
 *   <li>else, when the money is wholly unaccounted for rather than merely wrong (an
 *       orphan, an unmatched record, an unconfirmed settlement), the record's own net
 *       amount — falling back to gross;</li>
 *   <li>else zero, with a basis saying so.</li>
 * </ol>
 *
 * <p>Rules 1 and 2 read FAIL evidence only. PASS evidence also carries deltas — a fee that
 * matched within tolerance has a delta of a few paise — and counting those would rank
 * healthy records against broken ones.
 *
 * <p><b>Every result carries a basis string</b> naming the rule that produced it, because
 * the same figure means different things: "the gateway overcharged ₹40" and "₹40,000 of
 * this payout is unconfirmed" cannot share one unlabelled column.
 *
 * <p><b>Group-level impacts are not apportioned.</b> A settlement shortfall is a fact about
 * a batch, so each member record carries the batch's whole delta, labelled as batch-level.
 * Dividing it across members would invent a per-record number the engine never computed and
 * that no source supports.
 *
 * <p>Driven entirely off exception codes and evidence keys, never off any dataset's shape,
 * so it behaves identically on a new file.
 */
@Component
public class FinancialImpactCalculator {

    /** Evidence detail key holding an engine-computed discrepancy, in paise. */
    private static final String KEY_DELTA = "delta";

    /** Evidence detail key holding a standalone monetary figure, in paise. */
    private static final String KEY_AMOUNT = "amount";

    private static final String NO_IMPACT_BASIS = "no monetary discrepancy quantified by the engine";

    /**
     * Hop 1 codes meaning the money has no counterpart at all, as opposed to having one
     * that disagrees.
     */
    private static final Set<Hop1Exception> HOP1_WHOLLY_UNACCOUNTED =
            EnumSet.of(Hop1Exception.MISSING_IN_GATEWAY);

    /**
     * Hop 2 codes meaning the payout was never confirmed against the bank — so the whole
     * amount, not a delta, is what is at stake.
     */
    private static final Set<Hop2Exception> HOP2_WHOLLY_UNACCOUNTED = EnumSet.of(
            Hop2Exception.NO_SETTLEMENT_ID,
            Hop2Exception.SETTLEMENT_NOT_YET_BATCHED,
            Hop2Exception.SETTLEMENT_NOT_IN_BANK,
            Hop2Exception.SETTLEMENT_MISSING,
            Hop2Exception.UNMATCHED_BANK_CREDIT);

    /** The computed exposure and the rule that produced it. */
    public record Impact(long paise, String basis) {
    }

    public Impact compute(ExceptionCase c) {
        Candidate delta = largestFailValue(c, KEY_DELTA);
        if (delta != null) {
            return new Impact(delta.paise,
                    "engine-computed delta on " + delta.evidenceType + scopeSuffix(delta.fromHop2));
        }

        Candidate amount = largestFailValue(c, KEY_AMOUNT);
        if (amount != null) {
            return new Impact(amount.paise,
                    "amount reported by " + amount.evidenceType + scopeSuffix(amount.fromHop2));
        }

        Impact unaccounted = whollyUnaccountedFor(c);
        if (unaccounted != null) {
            return unaccounted;
        }

        return new Impact(0L, NO_IMPACT_BASIS);
    }

    /**
     * The largest absolute value stored under {@code key} across FAIL evidence, Hop 1
     * first then Hop 2.
     *
     * <p>Largest rather than summed: several checks can describe the same broken record
     * from different angles — an MDR overcharge also shows up as a net-amount error and as
     * a fee-arithmetic error — and adding them would count one rupee three times. The
     * largest single named discrepancy is the honest floor on the exposure.
     *
     * <p>Ties keep the first encountered, which is deterministic because both evidence
     * lists are.
     */
    private Candidate largestFailValue(ExceptionCase c, String key) {
        Candidate best = scanFailEvidence(c.getHop1Evidence(), key, false, null);
        return scanFailEvidence(c.getHop2Evidence(), key, true, best);
    }

    private Candidate scanFailEvidence(List<Evidence> evidence,
                                       String key,
                                       boolean fromHop2,
                                       Candidate incumbent) {
        Candidate best = incumbent;
        for (Evidence e : evidence) {
            if (e.getCategory() != EvidenceCategory.FAIL) {
                continue;
            }
            Long value = asPaise(e.getDetails().get(key));
            if (value == null) {
                continue;
            }
            long magnitude = Math.abs(value);
            if (best == null || magnitude > best.paise) {
                best = new Candidate(magnitude, String.valueOf(e.getType()), fromHop2);
            }
        }
        return best;
    }

    /**
     * Rule 3 — the whole amount is at stake because nothing corroborates it.
     *
     * @return the impact, or null when this case is not of that kind
     */
    private Impact whollyUnaccountedFor(ExceptionCase c) {
        if (c.getKind() == ExceptionCaseKind.BANK_ORPHAN) {
            return amountOf(c.getBankRecord(),
                    "unmatched bank credit — the entire amount is unexplained");
        }
        if (c.getKind() == ExceptionCaseKind.GATEWAY_ORPHAN) {
            // All four orphan subtypes share the same exposure: the gateway moved money
            // our books never recorded, so the whole row is in question. The subtype
            // changes what a human should do about it, not how much is at stake.
            return amountOf(c.getGatewayRecord(),
                    "gateway record with no ledger counterpart (" + c.getOrphanType()
                            + ") — the entire amount is unreconciled");
        }
        if (c.getCombinedStatus() == CombinedStatus.UNMATCHED) {
            return amountOf(c.getPrimaryRecord(),
                    "ledger record with no gateway counterpart — the entire amount is unreconciled");
        }
        for (Hop1Exception e : c.getHop1Exceptions()) {
            if (HOP1_WHOLLY_UNACCOUNTED.contains(e)) {
                return amountOf(c.getPrimaryRecord(),
                        e + " — the entire amount is unreconciled");
            }
        }
        for (Hop2Exception e : c.getHop2Exceptions()) {
            if (HOP2_WHOLLY_UNACCOUNTED.contains(e)) {
                return amountOf(c.getPrimaryRecord(),
                        e + " — the payout is unconfirmed, so the entire amount is at stake");
            }
        }
        return null;
    }

    /**
     * Net amount preferred over gross: net is what should actually have reached the bank,
     * so it is the figure genuinely at risk when a payout cannot be confirmed. Gross is
     * the fallback for a record whose net was never populated.
     */
    private Impact amountOf(CanonicalRecord record, String reason) {
        if (record == null) {
            return new Impact(0L, reason + ", but no record is available to size it");
        }
        if (record.getNetAmount() != null) {
            return new Impact(Math.abs(record.getNetAmount()), reason + " (net amount)");
        }
        if (record.getGrossAmount() != null) {
            return new Impact(Math.abs(record.getGrossAmount()), reason + " (gross amount)");
        }
        // Never fabricate a figure: the case is real, its size is genuinely unknown, and
        // saying so is more useful than a confident zero.
        return new Impact(0L, reason + ", but the record carries no amount");
    }

    /**
     * Marks a batch-level figure as such. Without this a reader would take a settlement
     * shortfall printed against one record as that record's own loss.
     */
    private String scopeSuffix(boolean fromHop2) {
        return fromHop2 ? " (settlement-batch level, not apportioned per record)" : "";
    }

    /**
     * Read a detail value as paise.
     */
    private Long asPaise(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** A winning evidence value plus enough context to explain where it came from. */
    private record Candidate(long paise, String evidenceType, boolean fromHop2) {
    }
}
