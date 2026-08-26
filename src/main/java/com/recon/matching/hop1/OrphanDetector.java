package com.recon.matching.hop1;

import com.recon.model.CanonicalRecord;
import com.recon.model.PairingResult;
import com.recon.model.RefundLinkage;
import com.recon.model.SourcePool;
import com.recon.model.enums.TransactionStatus;
import com.recon.model.enums.TransactionType;
import com.recon.model.hop1.OrphanResult;
import com.recon.model.hop1.enums.OrphanType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Step 2.2 Reverse Orphan Detection with subcategorization. Scans the gateway
 * pool for records never claimed during Stage B assignment and classifies each.
 *
 * <p>Sub-checks are evaluated in order (first match wins):
 * <ol>
 *   <li>orderId matches an already-paired ledger record → DUPLICATE_CHARGE_SUSPECTED (HIGH)</li>
 *   <li>type is REFUND/CHARGEBACK → ORPHAN_REFUND (MEDIUM)</li>
 *   <li>orderId AND paymentId both null → UNIDENTIFIABLE_GATEWAY_RECORD (MEDIUM)</li>
 *   <li>otherwise → MISSING_IN_LEDGER (HIGH)</li>
 * </ol>
 */
public class OrphanDetector {

    private static final Logger log = LoggerFactory.getLogger(OrphanDetector.class);

    /**
     * @param gatewayPool the gateway source pool
     * @param pairingResults the Stage B results (used to derive claimed gateway
     *                        records and the set of paired ledger orderIds)
     * @param gatewayLinkage the gateway refund linkage (Step 1.6); linked refund
     *                       children are excluded from orphan detection because
     *                       they are already accounted for in their parent's
     *                       group and never enter matching independently
     */
    public List<OrphanResult> detect(SourcePool gatewayPool,
                                     Collection<PairingResult> pairingResults,
                                     RefundLinkage gatewayLinkage) {

        // Gateway records that were claimed (identity-based).
        Set<CanonicalRecord> claimedGateway =
                Collections.newSetFromMap(new IdentityHashMap<>());
        // orderIds of ledger records that were successfully paired.
        Set<String> pairedLedgerOrderIds = new HashSet<>();

        for (PairingResult result : pairingResults) {
            if (result.isPaired()) {
                claimedGateway.add(result.getGatewayRecord());
                String ledgerOrderId = result.getLedgerRecord().getOrderId();
                if (ledgerOrderId != null) {
                    pairedLedgerOrderIds.add(ledgerOrderId);
                }
            }
        }

        List<OrphanResult> orphans = new ArrayList<>();
        for (CanonicalRecord gateway : gatewayPool.getRecords()) {
            if (claimedGateway.contains(gateway)) {
                continue;
            }
            // Linked refund children are represented via their parent group and
            // must not be reported as standalone orphans.
            if (gatewayLinkage != null && gatewayLinkage.isLinkedRefundChild(gateway)) {
                continue;
            }
            // Terminal FAILED gateway rows are not "missing money" — a failed
            // charge attempt (e.g. the failed leg of a retry) is expected to be
            // unmatched and must not raise a false orphan.
            if (gateway.getStatus() == TransactionStatus.FAILED) {
                continue;
            }
            orphans.add(classify(gateway, pairedLedgerOrderIds));
        }

        log.info("Orphan detection: {} unclaimed gateway records classified", orphans.size());
        return orphans;
    }


    private OrphanResult classify(CanonicalRecord gateway, Set<String> pairedLedgerOrderIds) {
        // Sub-check A — duplicate charge suspected.
        if (gateway.getOrderId() != null && pairedLedgerOrderIds.contains(gateway.getOrderId())) {
            return new OrphanResult(gateway, OrphanType.DUPLICATE_CHARGE_SUSPECTED, "HIGH",
                    "Gateway record shares order_id '" + gateway.getOrderId()
                            + "' with an already-paired ledger record — likely a double charge.");
        }

        // Sub-check B — orphan refund/chargeback.
        if (gateway.getTransactionType() == TransactionType.REFUND
                || gateway.getTransactionType() == TransactionType.CHARGEBACK) {
            return new OrphanResult(gateway, OrphanType.ORPHAN_REFUND, "MEDIUM",
                    "Unlinked " + gateway.getTransactionType()
                            + " with no traceable parent capture in the ledger.");
        }

        // Sub-check C — unidentifiable record.
        if (gateway.getOrderId() == null && gateway.getPaymentId() == null) {
            return new OrphanResult(gateway, OrphanType.UNIDENTIFIABLE_GATEWAY_RECORD, "MEDIUM",
                    "Gateway record has neither order_id nor payment_id — data quality issue.");
        }

        // Sub-check D — true mystery: gateway processed a payment the ledger never saw.
        return new OrphanResult(gateway, OrphanType.MISSING_IN_LEDGER, "HIGH",
                "Gateway processed a payment with no corresponding ledger record.");
    }
}
