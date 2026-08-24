package com.recon.util;

import org.apache.commons.text.similarity.JaroWinklerSimilarity;

/**
 * Thin, deterministic wrapper around Apache Commons Text's Jaro-Winkler
 * similarity, used by the text-similarity candidate source (Source 5).
 * Comparison is case-insensitive and whitespace-trimmed; null inputs score 0.
 */
public final class JaroWinkler {

    private static final JaroWinklerSimilarity DELEGATE = new JaroWinklerSimilarity();

    private JaroWinkler() {
    }

    public static double similarity(String a, String b) {
        if (a == null || b == null) {
            return 0.0;
        }
        String left = a.trim().toLowerCase();
        String right = b.trim().toLowerCase();
        if (left.isEmpty() || right.isEmpty()) {
            return 0.0;
        }
        return DELEGATE.apply(left, right);
    }
}
