package com.recon.validation.hop1;

import com.recon.model.Evidence;
import com.recon.model.PairingResult;
import com.recon.model.TransactionGroup;
import com.recon.model.enums.EvidenceCategory;
import com.recon.model.enums.EvidenceType;
import com.recon.model.enums.PairingFlag;
import com.recon.model.hop1.Hop1Result;
import com.recon.model.hop1.enums.Hop1Exception;
import com.recon.model.hop1.enums.Hop1Status;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Step 2.4 Hop 1 Status Assignment — three-tier logic.
 *
 * <ul>
 *   <li>UNPAIRED → UNMATCHED, exception MISSING_IN_GATEWAY.</li>
 *   <li>PAIRED with any FAIL evidence → EXCEPTION, exceptions mapped from each
 *       FAIL type (+ PAYMENT_RETRY_AMBIGUITY if the pairing flag was set).</li>
 *   <li>PAIRED, no FAIL, some UNAVAILABLE → CLEAN_UNVERIFIED (+ note listing the
 *       unverified checks).</li>
 *   <li>PAIRED, no FAIL, no UNAVAILABLE → CLEAN_VERIFIED.</li>
 * </ul>
 */
@Component
public class StatusAssigner {

    /**
     * Assign a final {@link Hop1Result} from a pairing, its evidence, and the
     * gateway group (used to detect retry ambiguity via pairing flags).
     */
    public Hop1Result assign(PairingResult pairing, List<Evidence> evidence, TransactionGroup gatewayGroup) {
        if (!pairing.isPaired()) {
            return new Hop1Result(pairing, Hop1Status.UNMATCHED,
                    List.of(Hop1Exception.MISSING_IN_GATEWAY),
                    evidence == null ? List.of() : evidence,
                    null);
        }

        List<Evidence> failItems = byCategory(evidence, EvidenceCategory.FAIL);
        List<Evidence> unavailableItems = byCategory(evidence, EvidenceCategory.UNAVAILABLE);

        if (!failItems.isEmpty()) {
            Set<Hop1Exception> exceptions = new LinkedHashSet<>();
            for (Evidence e : failItems) {
                Hop1Exception mapped = mapFailToException(e.getType());
                if (mapped != null) {
                    exceptions.add(mapped);
                }
            }
            // Add retry ambiguity from pairing flags.
            if (pairing.getFlags().contains(PairingFlag.MULTIPLE_CAPTURES_SAME_ORDER)
                    || pairing.getFlags().contains(PairingFlag.PAYMENT_RETRY_AMBIGUITY)) {
                exceptions.add(Hop1Exception.PAYMENT_RETRY_AMBIGUITY);
            }
            return new Hop1Result(pairing, Hop1Status.EXCEPTION,
                    new ArrayList<>(exceptions), evidence, null);
        }

        if (!unavailableItems.isEmpty()) {
            String note = "Passed all available checks. Unverified fields: "
                    + unavailableItems.stream()
                    .map(e -> e.getType().name())
                    .collect(Collectors.joining(", "));
            return new Hop1Result(pairing, Hop1Status.CLEAN_UNVERIFIED, List.of(), evidence, note);
        }

        return new Hop1Result(pairing, Hop1Status.CLEAN_VERIFIED, List.of(), evidence, null);
    }

    private List<Evidence> byCategory(List<Evidence> evidence, EvidenceCategory category) {
        List<Evidence> out = new ArrayList<>();
        if (evidence == null) {
            return out;
        }
        for (Evidence e : evidence) {
            if (e.getCategory() == category) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * Map a FAIL {@link EvidenceType} to its business {@link Hop1Exception}
     * exactly per the Step 2.4 table. Non-FAIL types map to null.
     */
    private Hop1Exception mapFailToException(EvidenceType type) {
        return switch (type) {
            case MDR_OVERCHARGE -> Hop1Exception.FEE_OVERCHARGE;
            case MDR_UNDERCHARGE -> Hop1Exception.FEE_UNDERCHARGE;
            case GST_MISMATCH -> Hop1Exception.GST_ERROR;
            case TDS_MISMATCH -> Hop1Exception.TDS_ERROR;
            case NET_VS_CONTRACT_MISMATCH -> Hop1Exception.NET_AMOUNT_ERROR;
            case FEE_INTERNALLY_INCONSISTENT -> Hop1Exception.FEE_ARITHMETIC_ERROR;
            case AMOUNT_MISMATCH -> Hop1Exception.AMOUNT_MISMATCH;
            case STATUS_CONFLICT -> Hop1Exception.STATUS_CONFLICT;
            case STATUS_CONFLICT_STALE_LEDGER -> Hop1Exception.STALE_LEDGER_STATUS;
            case DATE_DISTANT -> Hop1Exception.DATE_ANOMALY;
            case PAYMENT_METHOD_MISMATCH -> Hop1Exception.PAYMENT_METHOD_MISMATCH;
            case REFUND_MISSING_IN_GATEWAY -> Hop1Exception.REFUND_NOT_FOUND;
            case REFUND_MISSING_IN_LEDGER -> Hop1Exception.UNRECORDED_REFUND;
            case REFUND_AMOUNT_MISMATCH -> Hop1Exception.REFUND_DISCREPANCY;
            default -> null;
        };
    }
}
