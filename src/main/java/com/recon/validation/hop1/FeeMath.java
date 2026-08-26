package com.recon.validation.hop1;

import com.recon.config.ReconConfig;
import com.recon.model.enums.PaymentMethod;

/**
 * Centralized fee arithmetic in integer paise (Check 2 helpers). Keeping the
 * rate→paise truncation in one place guarantees Checks 2a–2e use identical math
 * and the same {@code (long)} truncation semantics the spec prescribes.
 */
public final class FeeMath {

    private FeeMath() {
    }

    /**
     * Contracted MDR on a gross amount for a payment method, truncated to paise.
     */
    public static long computeExpectedMdr(long grossAmount, ReconConfig config, PaymentMethod method) {
        double rate = config.mdrRateFor(method);
        return (long) (grossAmount * rate);
    }

    /**
     * GST computed on an MDR amount, truncated to paise.
     */
    public static long computeGstOnMdr(long mdrAmount, ReconConfig config) {
        return (long) (mdrAmount * config.getGstRate());
    }

    /**
     * TDS computed on a gross amount, truncated to paise.
     */
    public static long computeTds(long grossAmount, ReconConfig config) {
        return (long) (grossAmount * config.getTdsRate());
    }

    /**
     * @return true if |a - b| is within the configured fee tolerance.
     */
    public static boolean withinFeeTolerance(long a, long b, ReconConfig config) {
        return Math.abs(a - b) <= config.getFeeTolerancePaise();
    }
}
