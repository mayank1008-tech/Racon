package com.recon.model;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The output of {@code RefundLinker} for a single source pool (Step 1.6).
 *
 * <p>Wraps the linked {@link TransactionGroup}s and provides identity-based
 * lookups needed downstream:
 * <ul>
 *   <li>{@link #getGroupForCapture(CanonicalRecord)} — used by refund-aware
 *       validation Checks 4 and 6.</li>
 *   <li>{@link #isLinkedRefundChild(CanonicalRecord)} — used by the universal
 *       candidate pre-filter to reject already-linked refund children.</li>
 * </ul>
 *
 * <p>All lookups use {@link IdentityHashMap} semantics on purpose: two distinct
 * rows can be value-equal, so we key strictly by object identity.
 */
public class RefundLinkage {

    private final List<TransactionGroup> groups;
    private final Map<CanonicalRecord, TransactionGroup> byPrimaryCapture;
    private final Set<CanonicalRecord> linkedChildren;

    public RefundLinkage(List<TransactionGroup> groups) {
        this.groups = groups;
        this.byPrimaryCapture = new IdentityHashMap<>();
        // newSetFromMap requires an EMPTY backing map — create the set first,
        // then populate it (never pre-fill the map and wrap it afterwards).
        this.linkedChildren = Collections.newSetFromMap(new IdentityHashMap<>());
        for (TransactionGroup group : groups) {
            byPrimaryCapture.put(group.getPrimaryCapture(), group);
            linkedChildren.addAll(group.getRefundChildren());
        }
    }

    public List<TransactionGroup> getGroups() {
        return Collections.unmodifiableList(groups);
    }

    /**
     * @return the group whose primary capture is exactly {@code capture}
     *         (by identity), or {@code null} if none.
     */
    public TransactionGroup getGroupForCapture(CanonicalRecord capture) {
        return byPrimaryCapture.get(capture);
    }

    /**
     * @return {@code true} if {@code record} is a refund/chargeback child that
     *         has already been linked into some group.
     */
    public boolean isLinkedRefundChild(CanonicalRecord record) {
        return linkedChildren.contains(record);
    }
}
