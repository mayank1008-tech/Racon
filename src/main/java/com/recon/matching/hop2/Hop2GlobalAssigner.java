package com.recon.matching.hop2;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.enums.PairingFlag;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;
import com.recon.model.hop2.SettlementPairing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Hop 2's Stage B Global Optimal Assignment (Step 2.6). Collects every
 * (settlement group, bank credit) candidate, sorts with a FULLY-SPECIFIED
 * comparator so no ties can remain, then greedily locks the best available pair —
 * <b>consuming</b> each bank record as it is claimed, exactly as Hop 1 does.
 *
 * <p>Consumption is what makes the Many:1 model honest: once a bank credit belongs
 * to one batch it cannot also explain another, so a single credit can never be used
 * to make two settlement groups both look reconciled.
 *
 * <p>Separate from {@link com.recon.matching.GlobalAssigner} rather than a
 * generified version of it: that class is typed {@code CanonicalRecord} on both
 * sides, and its tiebreak 2 is the gateway {@code paymentId} — a field bank rows do
 * not have. The architecture specifies Hop 2's own tiebreaks (later date, then
 * higher UTR lexicographically, then lower row number), so the two comparators are
 * genuinely different rules and are kept visibly separate.
 *
 * <p>Determinism: tiebreaks 1–3 cannot tie for two distinct bank records, and
 * tiebreaks 4–5 disambiguate two candidates sharing a bank record but differing on
 * the group side. Nothing relies on sort stability.
 */
public class Hop2GlobalAssigner {

    private static final Logger log = LoggerFactory.getLogger(Hop2GlobalAssigner.class);

    /**
     * Fully-specified descending comparator. Primary: confidence DESC; tiebreaks
     * per spec, all on the bank record, then on the group.
     */
    static final Comparator<SettlementCandidatePair> CANDIDATE_ORDER = (a, b) -> {
        int byConfidence = Double.compare(b.getConfidence(), a.getConfidence());
        if (byConfidence != 0) {
            return byConfidence;
        }
        // Tiebreak 1 — prefer later bank.transactionDate (nulls first so a dated
        // record outranks an undated one).
        int byDate = Comparator.nullsFirst(Comparator.<LocalDate>naturalOrder())
                .compare(b.getBankRecord().getTransactionDate(),
                        a.getBankRecord().getTransactionDate());
        if (byDate != 0) {
            return byDate;
        }
        // Tiebreak 2 — prefer higher bank UTR lexicographically (nulls first).
        int byUtr = Comparator.nullsFirst(Comparator.<String>naturalOrder())
                .compare(b.getBankRecord().getUtr(), a.getBankRecord().getUtr());
        if (byUtr != 0) {
            return byUtr;
        }
        // Tiebreak 3 — prefer lower bank sourceRowNumber.
        int byBankRow = Integer.compare(a.getBankRecord().getSourceRowNumber(),
                b.getBankRecord().getSourceRowNumber());
        if (byBankRow != 0) {
            return byBankRow;
        }
        // Tiebreaks 4 & 5 — disambiguate two candidates that share a bank record
        // but differ on the group side, so NO ties can ever remain.
        int byGroupRow = Integer.compare(a.getGroup().getFirstMemberRowNumber(),
                b.getGroup().getFirstMemberRowNumber());
        if (byGroupRow != 0) {
            return byGroupRow;
        }
        return Comparator.nullsFirst(Comparator.<String>naturalOrder())
                .compare(a.getGroup().getSettlementId(), b.getGroup().getSettlementId());
    };

    /**
     * @param allCandidates every candidate from every settlement group
     * @param allGroups     every settlement group (so unpaired ones are emitted too)
     * @param config        supplies the ambiguous-pairing confidence cap
     * @return a deterministic map (LinkedHashMap in group order) of group → pairing
     */
    public Map<SettlementGroup, SettlementPairing> assign(List<SettlementCandidatePair> allCandidates,
                                                          List<SettlementGroup> allGroups,
                                                          ReconConfig config) {
        List<SettlementCandidatePair> sorted = new ArrayList<>(allCandidates);
        sorted.sort(CANDIDATE_ORDER);

        // Count, per group, how many candidates share that group's best confidence.
        // More than one means the winner was not clearly better than its runner-up.
        Map<SettlementGroup, Integer> bestConfidenceTies = countBestConfidenceTies(sorted);

        Set<SettlementGroup> assignedGroups = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<CanonicalRecord> claimedBank = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<SettlementGroup, SettlementPairing> resultByGroup = new IdentityHashMap<>();

        for (SettlementCandidatePair pair : sorted) {
            SettlementGroup group = pair.getGroup();
            CanonicalRecord bank = pair.getBankRecord();
            if (assignedGroups.contains(group) || claimedBank.contains(bank)) {
                continue;
            }
            assignedGroups.add(group);
            claimedBank.add(bank);
            resultByGroup.put(group, lock(pair, bestConfidenceTies, config));
            log.debug("LOCK settlement {} <-> {} @ {} ({})",
                    group.getSettlementId(), bank, pair.getConfidence(), pair.getMethod());
        }

        // Emit in group order; unpaired groups included.
        Map<SettlementGroup, SettlementPairing> ordered = new LinkedHashMap<>();
        int paired = 0;
        for (SettlementGroup group : allGroups) {
            SettlementPairing pairing = resultByGroup.get(group);
            if (pairing == null) {
                pairing = SettlementPairing.unpaired(group);
            } else {
                paired++;
            }
            ordered.put(group, pairing);
        }
        log.info("Step 2.6 assignment: {} settlement groups, {} paired to bank, {} unpaired",
                allGroups.size(), paired, allGroups.size() - paired);
        return ordered;
    }

    /**
     * When the winning candidate tied on confidence with at least one other
     * candidate for the same group, the pairing is ambiguous: the tiebreaks picked
     * a bank row, but they picked it on row order, not on evidence. Cap the
     * confidence and flag it so a downstream reader sees the doubt rather than a
     * clean-looking 1.0.
     */
    private SettlementPairing lock(SettlementCandidatePair pair,
                                   Map<SettlementGroup, Integer> bestConfidenceTies,
                                   ReconConfig config) {
        boolean ambiguous = bestConfidenceTies.getOrDefault(pair.getGroup(), 1) > 1;
        if (!ambiguous) {
            return SettlementPairing.fromCandidate(pair);
        }
        Set<PairingFlag> flags = EnumSet.copyOf(pair.getFlags());
        flags.add(PairingFlag.AMBIGUOUS_PAIR);
        double capped = Math.min(pair.getConfidence(), config.getHop2AmbiguousConfidenceCap());
        return new SettlementPairing(pair.getGroup(), pair.getBankRecord(), capped,
                pair.getMethod(), flags);
    }

    private static Map<SettlementGroup, Integer> countBestConfidenceTies(
            List<SettlementCandidatePair> sorted) {
        Map<SettlementGroup, Double> bestConfidence = new IdentityHashMap<>();
        Map<SettlementGroup, Integer> tieCount = new IdentityHashMap<>();
        for (SettlementCandidatePair pair : sorted) {
            SettlementGroup group = pair.getGroup();
            Double best = bestConfidence.get(group);
            if (best == null) {
                bestConfidence.put(group, pair.getConfidence());
                tieCount.put(group, 1);
            } else if (Double.compare(best, pair.getConfidence()) == 0) {
                tieCount.merge(group, 1, Integer::sum);
            }
        }
        return tieCount;
    }
}
