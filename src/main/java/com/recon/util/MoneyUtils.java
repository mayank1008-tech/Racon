package com.recon.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Money conversion helpers. All monetary values in the system are integer
 * <b>paise</b> stored as {@code long}. This class is the ONLY place rupee
 * strings are turned into paise, and it does so without ever exposing a
 * {@code double} to the rest of the pipeline.
 *
 * <p>Parsing uses {@link BigDecimal} purely to interpret the decimal text
 * exactly (e.g. "966.40"); the result is immediately scaled to paise and
 * returned as {@code long}. Downstream arithmetic is pure integer math.
 */
public final class MoneyUtils {

    private static final BigDecimal PAISE_PER_RUPEE = BigDecimal.valueOf(100);

    private MoneyUtils() {
    }

    /**
     * Convert a rupee string (e.g. "1000.00", "966.40", "1,234.50", "-20.00")
     * into integer paise. Returns {@code null} for null/blank input — absent,
     * never fabricated to zero.
     *
     * @throws NumberFormatException if the text is present but not a number
     */
    public static Long rupeesToPaise(String rupees) {
        if (rupees == null) {
            return null;
        }
        String cleaned = rupees.trim().replace(",", "");
        if (cleaned.isEmpty()) {
            return null;
        }
        // Strip a leading currency symbol if present (₹, Rs, INR).
        cleaned = cleaned.replace("₹", "").replaceAll("(?i)^(rs\\.?|inr)\\s*", "").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        BigDecimal rupeeValue = new BigDecimal(cleaned);
        // Scale to paise with exact rounding; HALF_UP guards against a stray
        // third decimal in dirty input without silently truncating a paisa.
        BigDecimal paise = rupeeValue.multiply(PAISE_PER_RUPEE).setScale(0, RoundingMode.HALF_UP);
        return paise.longValueExact();
    }

    /**
     * Format integer paise back to a human-readable rupee string for reports
     * and logs (e.g. 96640 -> "966.40"). Handles negatives.
     */
    public static String paiseToRupeeString(Long paise) {
        if (paise == null) {
            return "null";
        }
        long abs = Math.abs(paise);
        String sign = paise < 0 ? "-" : "";
        return sign + (abs / 100) + "." + String.format("%02d", abs % 100);
    }
}
