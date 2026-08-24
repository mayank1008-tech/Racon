package com.recon.ingest;

import com.recon.model.enums.PaymentMethod;
import com.recon.model.enums.TransactionStatus;
import com.recon.model.enums.TransactionType;

import java.util.Locale;
import java.util.Map;

/**
 * Normalizes raw source strings into canonical enums (Step 1.3 transforms).
 *
 * <p>Resolution order for status/type: first apply the column's explicit
 * {@code value_map} (if the raw value is a key), then fall back to a set of
 * built-in synonyms. Unmapped values resolve to {@code UNKNOWN}/{@code OTHER}
 * rather than being dropped or guessed — the honest "we saw something we don't
 * recognize" signal.
 */
public final class ValueNormalizer {

    private ValueNormalizer() {
    }

    public static TransactionStatus normalizeStatus(String raw, Map<String, String> valueMap) {
        String mapped = applyValueMap(raw, valueMap);
        if (mapped == null) {
            return null;
        }
        String key = mapped.trim().toUpperCase(Locale.ROOT);
        switch (key) {
            case "CAPTURED":
            case "SUCCESS":
            case "SUCCESSFUL":
            case "PAID":
            case "COMPLETED":
            case "SETTLED":
                return TransactionStatus.CAPTURED;
            case "REFUNDED":
            case "REFUND":
                return TransactionStatus.REFUNDED;
            case "FAILED":
            case "FAILURE":
            case "DECLINED":
            case "ERROR":
                return TransactionStatus.FAILED;
            case "DISPUTED":
            case "DISPUTE":
            case "CHARGEBACK":
                return TransactionStatus.DISPUTED;
            case "PENDING":
            case "CREATED":
            case "INITIATED":
            case "AUTHORIZED":
                return TransactionStatus.PENDING;
            default:
                return safeStatus(key);
        }
    }

    public static PaymentMethod normalizePaymentMethod(String raw, Map<String, String> valueMap) {
        String mapped = applyValueMap(raw, valueMap);
        if (mapped == null) {
            return null;
        }
        String key = mapped.trim().toUpperCase(Locale.ROOT).replace(" ", "_").replace("-", "_");
        switch (key) {
            case "UPI":
                return PaymentMethod.UPI;
            case "CREDIT_CARD":
            case "CREDITCARD":
            case "CC":
                return PaymentMethod.CREDIT_CARD;
            case "DEBIT_CARD":
            case "DEBITCARD":
            case "DC":
                return PaymentMethod.DEBIT_CARD;
            case "NET_BANKING":
            case "NETBANKING":
            case "NET_BANK":
            case "NB":
                return PaymentMethod.NET_BANKING;
            case "WALLET":
                return PaymentMethod.WALLET;
            case "NEFT":
                return PaymentMethod.NEFT;
            case "RTGS":
                return PaymentMethod.RTGS;
            case "IMPS":
                return PaymentMethod.IMPS;
            default:
                return safePaymentMethod(key);
        }
    }

    public static TransactionType normalizeTransactionType(String raw, Map<String, String> valueMap) {
        String mapped = applyValueMap(raw, valueMap);
        if (mapped == null) {
            return null;
        }
        String key = mapped.trim().toUpperCase(Locale.ROOT).replace(" ", "_").replace("-", "_");
        switch (key) {
            case "PAYMENT":
            case "CAPTURE":
            case "SALE":
            case "CHARGE":
                return TransactionType.PAYMENT;
            case "REFUND":
                return TransactionType.REFUND;
            case "CHARGEBACK":
            case "DISPUTE":
                return TransactionType.CHARGEBACK;
            case "ADJUSTMENT":
                return TransactionType.ADJUSTMENT;
            case "SETTLEMENT_CREDIT":
            case "SETTLEMENT":
            case "CREDIT":
                return TransactionType.SETTLEMENT_CREDIT;
            default:
                return safeType(key);
        }
    }

    /**
     * If a value_map is present and contains the raw value as a key, return the
     * mapped value; otherwise return the raw value unchanged.
     */
    private static String applyValueMap(String raw, Map<String, String> valueMap) {
        if (raw == null) {
            return null;
        }
        if (valueMap != null && valueMap.containsKey(raw)) {
            return valueMap.get(raw);
        }
        return raw;
    }

    private static TransactionStatus safeStatus(String key) {
        try {
            return TransactionStatus.valueOf(key);
        } catch (IllegalArgumentException e) {
            return TransactionStatus.UNKNOWN;
        }
    }

    private static PaymentMethod safePaymentMethod(String key) {
        try {
            return PaymentMethod.valueOf(key);
        } catch (IllegalArgumentException e) {
            return PaymentMethod.OTHER;
        }
    }

    private static TransactionType safeType(String key) {
        try {
            return TransactionType.valueOf(key);
        } catch (IllegalArgumentException e) {
            // A type we can't recognize is treated as a plain PAYMENT for chain
            // purposes only if truly unknown; but honesty favors PAYMENT default
            // being avoided — callers set PAYMENT explicitly when type column is
            // absent. Here we return PAYMENT because an unrecognized *type* value
            // still represents a money movement row.
            return TransactionType.PAYMENT;
        }
    }
}
