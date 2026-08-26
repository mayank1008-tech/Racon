package com.recon.matching.hop2;

import com.recon.model.CanonicalRecord;
import com.recon.model.SourcePool;
import com.recon.model.hop2.Hop2OrphanResult;
import com.recon.model.hop2.SettlementPairing;
import com.recon.util.MoneyUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Step 2.9 — Bank Orphan Detection. Scans the bank pool for <b>credit lines</b>
 * never claimed by any settlement group and tags each
 * {@code UNMATCHED_BANK_CREDIT}, with the full bank record preserved.
 *
 * <p>Two deliberate scoping decisions:
 * <ul>
 *   <li><b>Credits only.</b> Debits (bank charges, transfers out) are not
 *       settlements the gateway failed to claim — they were never candidates. Listing
 *       them as orphans would pad the exception list with rows nothing is wrong
 *       with.</li>
 *   <li><b>One tag, no subcategories.</b> The architecture specifies a single tag.
 *       An unexplained credit's cause — a customer deposit, another PSP, an
 *       unreported payout — is not knowable from the narration, and guessing at it
 *       would assert a cause the evidence does not support. The narration is
 *       preserved verbatim in the description so a human can make that call.</li>
 * </ul>
 *
 * <p>Mirrors {@link com.recon.matching.hop1.OrphanDetector}, which does the same for
 * unclaimed gateway rows in Hop 1.
 */
public class Hop2OrphanDetector {

    private static final Logger log = LoggerFactory.getLogger(Hop2OrphanDetector.class);

    /**
     * @param bankPool the BANK_STATEMENT pool
     * @param pairings the Stage B results, used to derive which bank rows were claimed
     */
    public List<Hop2OrphanResult> detect(SourcePool bankPool,
                                         Collection<SettlementPairing> pairings) {

        // Claimed rows compared by identity — a bank feed can carry two genuinely
        // distinct rows with the same date and amount.
        Set<CanonicalRecord> claimedBank = Collections.newSetFromMap(new IdentityHashMap<>());
        for (SettlementPairing pairing : pairings) {
            if (pairing.isPaired()) {
                claimedBank.add(pairing.getBankRecord());
            }
        }

        List<Hop2OrphanResult> orphans = new ArrayList<>();
        for (CanonicalRecord bank : Hop2CandidateFilter.creditLinesOf(bankPool)) {
            if (claimedBank.contains(bank)) {
                continue;
            }
            orphans.add(new Hop2OrphanResult(bank, describe(bank)));
        }

        log.info("Step 2.9: {} unmatched bank credit lines", orphans.size());
        return orphans;
    }

    private static String describe(CanonicalRecord bank) {
        String narration = (bank.getDescription() == null || bank.getDescription().isBlank())
                ? "(no narration)"
                : bank.getDescription();
        return "Bank credit of " + MoneyUtils.paiseToRupeeString(bank.getGrossAmount())
                + " on " + bank.getTransactionDate()
                + " claimed by no settlement group. Narration: '" + narration + "'.";
    }
}
