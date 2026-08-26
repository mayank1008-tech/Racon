package com.recon.matching.hop2.candidates;

import com.recon.config.ReconConfig;
import com.recon.matching.hop2.Hop2CandidateFilter;
import com.recon.matching.hop2.Hop2CandidateSource;
import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.enums.PairingFlag;
import com.recon.model.enums.PairingMethod;
import com.recon.model.hop2.SettlementCandidatePair;
import com.recon.model.hop2.SettlementGroup;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Attempt 2 (Step 2.6): the settlement group's UTR — taken from the gateway data —
 * matched exactly against a bank row's UTR. Confidence <b>0.95</b>: a UTR is a
 * strong identifier but, unlike Attempt 1, it comes from the gateway's claim rather
 * than the bank's own narration, so it ranks just below it.
 *
 * <p>When more than one bank credit carries the same UTR, every one becomes a
 * candidate and each is flagged {@link PairingFlag#MULTIPLE_BANK_CREDITS_SAME_UTR}.
 * The assigner still locks exactly one, but the flag records that the bank feed
 * itself was ambiguous rather than pretending the choice was obvious.
 */
public class SettlementUtrSource implements Hop2CandidateSource {

    @Override
    public int priority() {
        return 2;
    }

    @Override
    public List<SettlementCandidatePair> generateCandidates(SettlementGroup group,
                                                            SourcePool bankPool,
                                                            Hop2CandidateFilter filter,
                                                            ReconConfig config) {
        List<SettlementCandidatePair> candidates = new ArrayList<>();
        String utr = group.getUtr();
        if (utr == null || utr.isBlank()) {
            return candidates;
        }

        List<CanonicalRecord> eligible = new ArrayList<>();
        for (CanonicalRecord bank : bankPool.findByUtr(utr)) {
            if (filter.isValidBankCandidate(bank)) {
                eligible.add(bank);
            }
        }

        Set<PairingFlag> flags = (eligible.size() > 1)
                ? EnumSet.of(PairingFlag.MULTIPLE_BANK_CREDITS_SAME_UTR)
                : EnumSet.noneOf(PairingFlag.class);

        for (CanonicalRecord bank : eligible) {
            candidates.add(new SettlementCandidatePair(
                    group, bank, 0.95, PairingMethod.UTR_MATCH, flags));
        }
        return candidates;
    }
}
