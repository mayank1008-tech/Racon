package com.recon.model.enums;

/**
 * Supported input file formats. CSV and JSON are fully supported for this task;
 * EXCEL is a stretch goal; TSV is handled as CSV with a tab separator; PDF is
 * out of scope for Hop 1.
 */
public enum FileFormat {
    CSV,
    TSV,
    EXCEL,
    JSON,
    PDF
}
