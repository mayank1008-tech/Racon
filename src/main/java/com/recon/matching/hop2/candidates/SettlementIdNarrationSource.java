package com.recon.matching.hop2.candidates;

import com.recon.config.ReconConfig;
import com.recon.matching.hop2.Hop2CandidateFilter;
import com.recon.matching.hop2.Hop2CandidateSource;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.PairingMethod;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Attempt 1 (Step 2.6): the settlement id parsed out of the bank narration.
 * Confidence <b>1.0</b> — the bank itself named the batch, which is the strongest
 * evidence available in Hop 2.
 *
 * <p>The architecture prescribes three case-insensitive patterns against
 * {@code bank.description}:
 * <pre>
 *   "STL[-]?\s*{id}"        "setl[-]?\s*{id}"        "SETTLEMENT[:\s]*{id}"
 * </pre>
 *
 * <p><b>Deviation, deliberate and narrow.</b> In those patterns {@code {id}} is a
 * <i>bare</i> token: the prefix is part of the pattern, not the id. Real settlement
 * ids usually carry their own prefix ({@code SETL-001}), which makes
 * {@code setl[-]?\s*SETL-001} unmatchable against a narration reading
 * {@code "NEFT SETL-001 PAYOUT"} — the literal {@code SETL} would have to appear
 * twice. Substituting the raw id verbatim would therefore make Attempt 1 silently
 * never fire on exactly the data it exists for. So the id is first reduced to its
 * bare token by stripping a leading {@code STL}/{@code SETL}/{@code SETTLEMENT}
 * plus separator, the three prescribed patterns are built from that token, and a
 * fourth word-bounded match on the <i>full</i> id is added to cover ids whose
 * prefix does not follow the spec's vocabulary at all. Every pattern still requires
 * the id's own digits to be present, so nothing is matched more loosely than the
 * spec intends.
 */
public class SettlementIdNarrationSource implements Hop2CandidateSource {

    /** Leading STL / SETL / SETTLEMENT plus an optional separator. */
    private static final Pattern ID_PREFIX =
            Pattern.compile("^(?:SETTLEMENT|SETL|STL)[-_:\\s]*", Pattern.CASE_INSENSITIVE);

    @Override
    public int priority() {
        return 1;
    }

    @Override
    public List<SettlementCandidatePair> generateCandidates(SettlementGroup group,
                                                            SourcePool bankPool,
                                                            Hop2CandidateFilter filter,
                                                            ReconConfig config) {
        List<SettlementCandidatePair> candidates = new ArrayList<>();
        String settlementId = group.getSettlementId();
        if (settlementId == null || settlementId.isBlank()) {
            return candidates;
        }

        List<Pattern> patterns = patternsFor(settlementId);
        if (patterns.isEmpty()) {
            return candidates;
        }

        for (CanonicalRecord bank : bankPool.getRecords()) {
            if (!filter.isValidBankCandidate(bank)) {
                continue;
            }
            String narration = bank.getDescription();
            if (narration == null || narration.isBlank()) {
                continue;
            }
            if (matchesAny(patterns, narration)) {
                candidates.add(new SettlementCandidatePair(
                        group, bank, 1.0, PairingMethod.SETTLEMENT_ID_PARSED));
            }
        }
        return candidates;
    }

    /**
     * Trailing boundary for the three bare-token patterns, and the whole reason they are not
     * a substring trap.
     *
     * <p>{@link Matcher#find()} matches anywhere in the narration, so without this a batch
     * whose id is a <b>prefix</b> of another batch's id silently claims the other one's bank
     * row. Observed on real data: batch {@code STL-20260814-1} produced the pattern
     * {@code STL[-]?\s*20260814\-1}, which happily found a match inside the narration
     * {@code ACH/CR/UTR-499103FF/PG_SETTLEMENT/STL-20260814-10}. Both batch 1 and batch 10
     * then held a 1.0-confidence candidate for that one credit line, the global assigner's
     * UTR tiebreak handed it to batch 1, and the damage compounded three ways: batch 10 was
     * reported {@code SETTLEMENT_MISSING} for money that had plainly arrived, batch 1's own
     * genuine credit line was left over as an {@code UNMATCHED_BANK_CREDIT}, and the AI layer
     * faithfully advised chasing a bank for a payment sitting in the statement.
     *
     * <p>A negative lookahead rather than {@code \b}: the ids end in digits and letters, so
     * {@code \b} between {@code "1"} and {@code "0"} is not a boundary at all. This asserts
     * the id is not continued by a further alphanumeric character, while still allowing the
     * separators and end-of-string that legitimately follow it.
     */
    private static final String ID_END = "(?![A-Za-z0-9])";

    /**
     * The spec's three patterns over the bare token, plus a word-bounded match on
     * the full id. Deduplicated by pattern text (an id with no recognizable prefix
     * makes several of them identical) so a narration cannot be tested twice.
     */
    static List<Pattern> patternsFor(String settlementId) {
        String full = settlementId.trim();
        if (full.isEmpty()) {
            return List.of();
        }
        Matcher prefixMatcher = ID_PREFIX.matcher(full);
        String bare = prefixMatcher.lookingAt() ? full.substring(prefixMatcher.end()) : full;
        if (bare.isBlank()) {
            bare = full; // the id was nothing but a prefix — fall back to the whole thing
        }

        String quotedBare = Pattern.quote(bare);
        Set<String> regexes = new LinkedHashSet<>();
        regexes.add("STL[-]?\\s*" + quotedBare + ID_END);
        regexes.add("SETL[-]?\\s*" + quotedBare + ID_END);
        regexes.add("SETTLEMENT[:\\s]*" + quotedBare + ID_END);
        regexes.add("\\b" + Pattern.quote(full) + "\\b");

        List<Pattern> patterns = new ArrayList<>(regexes.size());
        for (String regex : regexes) {
            patterns.add(Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
        }
        return patterns;
    }

    private static boolean matchesAny(List<Pattern> patterns, String narration) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(narration).find()) {
                return true;
            }
        }
        return false;
    }
}
