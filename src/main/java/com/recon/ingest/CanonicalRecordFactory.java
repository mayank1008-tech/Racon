package com.recon.ingest;

import com.recon.model.CanonicalRecord;
import com.recon.model.enums.TransactionType;
import com.recon.util.MoneyUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * Applies a {@link SchemaMapping} to every raw row of a {@link RawTable},
 * producing canonical records (Step 1.3). Pure Java — no LLM touches data rows.
 *
 * <p>Honesty rules enforced here:
 * <ul>
 *   <li>Absent/blank cells never populate a field (stay null).</li>
 *   <li>Amounts go through {@link MoneyUtils#rupeesToPaise(String)} into integer
 *       paise; the original string is preserved in {@code originalAmountRaw}.</li>
 *   <li>If no {@code transaction_type} column is mapped, the row defaults to
 *       {@link TransactionType#PAYMENT} — the only safe default for a ledger of
 *       captures, and the spec models refunds explicitly via a type column.</li>
 * </ul>
 */
@Component
public class CanonicalRecordFactory {

    private static final Logger log = LoggerFactory.getLogger(CanonicalRecordFactory.class);

    /**
     * Convert all rows of a raw table into canonical records for the given source.
     *
     * @param sourceName the source name to stamp on each record for traceability
     */
    public List<CanonicalRecord> build(String sourceName, RawTable rawTable, SchemaMapping mapping) {
        return buildRows(sourceName, rawTable, mapping);
    }

    private List<CanonicalRecord> buildRows(String sourceName, RawTable rawTable, SchemaMapping mapping) {
        java.util.List<CanonicalRecord> out = new java.util.ArrayList<>(rawTable.rowCount());
        int rowNumber = 1; // 1-based, header excluded
        for (Map<String, String> row : rawTable.getRows()) {
            out.add(buildOne(sourceName, rowNumber, row, mapping));
            rowNumber++;
        }
        log.info("Built {} canonical records for source '{}'", out.size(), sourceName);
        return out;
    }

    private CanonicalRecord buildOne(String sourceName,
                                     int rowNumber,
                                     Map<String, String> row,
                                     SchemaMapping mapping) {
        CanonicalRecord record = new CanonicalRecord();
        record.setSourceName(sourceName);
        record.setSourceRowNumber(rowNumber);

        boolean sawTransactionType = false;

        for (Map.Entry<String, ColumnMapping> entry : mapping.getMappings().entrySet()) {
            String header = entry.getKey();
            ColumnMapping col = entry.getValue();
            String raw = row.get(header);

            CanonicalField field = col.resolveField();
            TransformType transform = col.resolveTransform();

            if (field == CanonicalField.TRANSACTION_TYPE) {
                sawTransactionType = true;
            }

            applyField(record, field, transform, col, raw, sourceName, rowNumber);
        }

        // Safe default: a row with no explicit type is a PAYMENT.
        if (!sawTransactionType && record.getTransactionType() == null) {
            record.setTransactionType(TransactionType.PAYMENT);
        }
        return record;
    }

    private void applyField(CanonicalRecord record,
                            CanonicalField field,
                            TransformType transform,
                            ColumnMapping col,
                            String raw,
                            String sourceName,
                            int rowNumber) {
        // Null means absent — do not populate the field at all.
        if (raw == null) {
            return;
        }
        switch (field) {
            case ORDER_ID -> record.setOrderId(raw);
            case PAYMENT_ID -> record.setPaymentId(raw);
            case SETTLEMENT_ID -> record.setSettlementId(raw);
            case UTR -> record.setUtr(raw);
            case CURRENCY -> record.setCurrency(raw);
            case DESCRIPTION -> record.setDescription(raw);
            case REFERENCE_PAYMENT_ID -> record.setReferencePaymentId(raw);

            case GROSS_AMOUNT -> {
                record.setOriginalAmountRaw(raw);
                record.setGrossAmount(toPaise(raw, transform));
            }
            case NET_AMOUNT -> record.setNetAmount(toPaise(raw, transform));
            case MDR_FEE -> record.setMdrFee(toPaise(raw, transform));
            case GST_ON_MDR -> record.setGstOnMdr(toPaise(raw, transform));
            case TDS_DEDUCTED -> record.setTdsDeducted(toPaise(raw, transform));
            case ADJUSTMENT_AMOUNT -> record.setAdjustmentAmount(toPaise(raw, transform));

            case TRANSACTION_DATE -> record.setTransactionDate(parseDate(raw, col, sourceName, rowNumber));
            case SETTLEMENT_DATE -> record.setSettlementDate(parseDate(raw, col, sourceName, rowNumber));

            case STATUS -> record.setStatus(ValueNormalizer.normalizeStatus(raw, col.getValueMap()));
            case PAYMENT_METHOD ->
                    record.setPaymentMethod(ValueNormalizer.normalizePaymentMethod(raw, col.getValueMap()));
            case TRANSACTION_TYPE ->
                    record.setTransactionType(ValueNormalizer.normalizeTransactionType(raw, col.getValueMap()));
        }
    }

    private Long toPaise(String raw, TransformType transform) {
        if (transform == TransformType.RUPEES_TO_PAISE) {
            return MoneyUtils.rupeesToPaise(raw);
        }
        // transform "none" on an amount column means the value is ALREADY paise.
        String cleaned = raw.trim().replace(",", "");
        if (cleaned.isEmpty()) {
            return null;
        }
        return Long.parseLong(cleaned);
    }

    private LocalDate parseDate(String raw, ColumnMapping col, String sourceName, int rowNumber) {
        String pattern = col.getFormat();
        try {
            if (pattern != null && !pattern.isBlank()) {
                return LocalDate.parse(raw, DateTimeFormatter.ofPattern(pattern));
            }
            // No explicit format — try ISO (yyyy-MM-dd) as the sole deterministic default.
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            // A date we cannot parse is left absent (null) rather than guessed.
            log.warn("Unparseable date '{}' (format='{}') at {}#{} — leaving transactionDate null",
                    raw, pattern, sourceName, rowNumber);
            return null;
        }
    }
}
