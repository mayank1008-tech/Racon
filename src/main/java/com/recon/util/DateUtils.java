package com.recon.util;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Small date helpers used by pre-match validation, fuzzy matching, the date
 * alignment check, and Hop 2's settlement windows. Kept deterministic and
 * null-tolerant.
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

    // ------------------------------------------------------------------
    // Business-day arithmetic (Hop 2, Steps 2.5 – 2.8)
    //
    // Settlement windows are contractual banking windows, so "T+2" means two
    // BUSINESS days, not two calendar days. Weekends (Sat/Sun) are skipped.
    // There is deliberately NO holiday calendar: the architecture does not
    // define one, and silently inventing bank holidays would make a settlement
    // look on time (or late) on evidence the spec never supplied.
    // ------------------------------------------------------------------

    /**
     * Whether {@code date} falls on a weekday (Mon–Fri).
     */
    public static boolean isBusinessDay(LocalDate date) {
        if (date == null) {
            return false;
        }
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY;
    }

    /**
     * Advance {@code start} by {@code businessDays} weekdays, skipping weekends.
     * A negative count walks backwards. Zero returns {@code start} unchanged
     * (even when {@code start} itself is a weekend — the caller asked for no
     * movement, so none is applied).
     *
     * @return null if {@code start} is null
     */
    public static LocalDate addBusinessDays(LocalDate start, int businessDays) {
        if (start == null) {
            return null;
        }
        int step = (businessDays >= 0) ? 1 : -1;
        int remaining = Math.abs(businessDays);
        LocalDate cursor = start;
        while (remaining > 0) {
            cursor = cursor.plusDays(step);
            if (isBusinessDay(cursor)) {
                remaining--;
            }
        }
        return cursor;
    }

    /**
     * Signed number of business days from {@code from} to {@code to} (positive
     * if {@code to} is later). The start date is exclusive and the end date
     * inclusive, so it counts "how many weekdays did we advance", matching
     * {@link #addBusinessDays(LocalDate, int)}:
     * {@code businessDaysBetween(d, addBusinessDays(d, n)) == n} for any weekday
     * {@code d} and {@code n >= 0}.
     *
     * <p>Returns 0 if either date is null, mirroring
     * {@link #daysBetween(LocalDate, LocalDate)} — callers should guard nulls
     * first.
     */
    public static long businessDaysBetween(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.equals(to)) {
            return 0L;
        }
        boolean forward = to.isAfter(from);
        LocalDate cursor = forward ? from : to;
        LocalDate end = forward ? to : from;
        long count = 0L;
        while (cursor.isBefore(end)) {
            cursor = cursor.plusDays(1);
            if (isBusinessDay(cursor)) {
                count++;
            }
        }
        return forward ? count : -count;
    }

    /**
     * Absolute business-day distance between two dates. Returns
     * {@link Long#MAX_VALUE} if either date is null so that a missing date can
     * never be mistaken for a close match (same contract as
     * {@link #absDaysBetween(LocalDate, LocalDate)}).
     */
    public static long absBusinessDaysBetween(LocalDate a, LocalDate b) {
        if (a == null || b == null) {
            return Long.MAX_VALUE;
        }
        return Math.abs(businessDaysBetween(a, b));
    }
}
