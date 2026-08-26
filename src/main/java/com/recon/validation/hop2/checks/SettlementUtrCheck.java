package com.recon.validation.hop2.checks;

import com.recon.config.ReconConfig;
import com.recon.model.CanonicalRecord;
import com.recon.model.Evidence;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.hop2.SettlementGroup;
import com.recon.validation.hop2.Hop2ValidationCheck;

import java.util.ArrayList;
import java.util.List;

/**
 * CHECK 3 (Step 2.7) — UTR Cross-Confirmation.
 *
 * <ul>
 *   <li>both sides have a UTR and they match → {@code UTR_CONFIRMED} (PASS)</li>
 *   <li>both have one and they differ → {@code UTR_MISMATCH(gateway_utr, bank_utr)}
 *       (FAIL)</li>
 *   <li>either side lacks one → {@code UTR_DATA_UNAVAILABLE} (UNAVAILABLE)</li>
 * </ul>
 *
 * <p>This is an <b>identity</b> check, not a money check. A mismatch does not mean
 * the amount is wrong — Step 2.8 routes it to CLEAN_UNVERIFIED, not EXCEPTION,
 * precisely because the sum can be correct while the reference differs.
 *
 * <p>A group whose members disagree on the UTR carries none (see
 * {@link SettlementGroup#hasConflictingUtrs()}), so this check reports UNAVAILABLE
 * rather than picking one member's UTR and asserting a mismatch against a guess.
 */
public class SettlementUtrCheck implements Hop2ValidationCheck {

    @Override
    public int order() {
        return 3;
    }

    @Override
    public List<Evidence> validate(SettlementGroup group, CanonicalRecord bank, ReconConfig config) {
        List<Evidence> evidence = new ArrayList<>();

        String gatewayUtr = group.getUtr();
        String bankUtr = bank.getUtr();
        boolean gatewayMissing = (gatewayUtr == null || gatewayUtr.isBlank());
        boolean bankMissing = (bankUtr == null || bankUtr.isBlank());

        if (gatewayMissing || bankMissing) {
            Evidence.Builder builder = Evidence.of(EvidenceType.UTR_DATA_UNAVAILABLE,
                    EvidenceCategory.UNAVAILABLE);
            if (group.hasConflictingUtrs()) {
                builder.detail("reason", "gateway records in this batch carry conflicting UTRs");
            } else if (gatewayMissing && bankMissing) {
                builder.detail("reason", "neither the gateway batch nor the bank row carries a UTR");
            } else if (gatewayMissing) {
                builder.detail("reason", "no gateway record in this batch carries a UTR");
            } else {
                builder.detail("reason", "bank row carries no UTR");
            }
            evidence.add(builder.build());
            return evidence;
        }

        if (gatewayUtr.equals(bankUtr)) {
            evidence.add(Evidence.of(EvidenceType.UTR_CONFIRMED, EvidenceCategory.PASS)
                    .detail("utr", gatewayUtr)
                    .build());
        } else {
            evidence.add(Evidence.of(EvidenceType.UTR_MISMATCH, EvidenceCategory.FAIL)
                    .detail("gateway_utr", gatewayUtr)
                    .detail("bank_utr", bankUtr)
                    .build());
        }
        return evidence;
    }
}
