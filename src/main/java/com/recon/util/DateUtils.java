package com.recon.util;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Small date helpers used by pre-match validation, fuzzy matching and the date
 * alignment check. Kept deterministic and null-tolerant.
 */
public final class DateUtils {

    private DateUtils() {
    }

    /**
     * Absolute number of calendar days between two dates. Returns
     * {@link Long#MAX_VALUE} if either date is null so that a missing date can
     * never be mistaken for a close match.
     */
    public static long absDaysBetween(LocalDate a, LocalDate b) {
        if (a == null || b == null) {
            return Long.MAX_VALUE;
        }
        return Math.abs(ChronoUnit.DAYS.between(a, b));
    }

    /**
     * Signed days from {@code from} to {@code to} (positive if {@code to} is
     * later). Returns 0 if either is null (callers should guard nulls first).
     */
    public static long daysBetween(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            return 0L;
        }
        return ChronoUnit.DAYS.between(from, to);
    }
}
