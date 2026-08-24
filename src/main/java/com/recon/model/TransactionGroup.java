package com.recon.model;

import com.recon.model.enums.RefundLinkMethod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A capture row together with any refund/chargeback child rows linked to it
 * within the same source (Step 1.6).
 *
 * <p>Only the {@link #primaryCapture} enters cross-source pairing. The
 * {@link #refundChildren} are carried along for refund-aware validation
 * (Checks 4 and 6) and must NOT independently enter pairing.
 */
public class TransactionGroup {

    private final CanonicalRecord primaryCapture;
    private final List<CanonicalRecord> refundChildren = new ArrayList<>();
    private RefundLinkMethod linkMethod;

    public TransactionGroup(CanonicalRecord primaryCapture) {
        this.primaryCapture = primaryCapture;
    }

    public CanonicalRecord getPrimaryCapture() {
        return primaryCapture;
    }

    public List<CanonicalRecord> getRefundChildren() {
        return Collections.unmodifiableList(refundChildren);
    }

    public void addRefundChild(CanonicalRecord child) {
        refundChildren.add(child);
    }

    public boolean hasRefundChildren() {
        return !refundChildren.isEmpty();
    }

    public RefundLinkMethod getLinkMethod() {
        return linkMethod;
    }

    public void setLinkMethod(RefundLinkMethod linkMethod) {
        this.linkMethod = linkMethod;
    }

    /**
     * Sum of the absolute gross amounts of all refund children, in paise.
     * Returns {@code null} if any child is missing a gross amount (absent, not
     * fabricated to zero).
     */
    public Long totalRefundAmountPaise() {
        long total = 0L;
        for (CanonicalRecord child : refundChildren) {
            if (child.getGrossAmount() == null) {
                return null;
            }
            total += Math.abs(child.getGrossAmount());
        }
        return total;
    }
}
