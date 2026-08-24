package com.recon.ingest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The raw, untyped result of parsing a structured file (CSV/JSON/Excel) before
 * any schema mapping is applied.
 *
 * <p>Every cell is preserved as its original {@code String} so that the schema
 * mapper (Step 1.2) can sample real values and the canonical factory
 * (Step 1.3) can apply transforms deterministically. Column order is preserved
 * via ordered structures.
 */
public class RawTable {

    private final List<String> headers;
    private final List<Map<String, String>> rows;

    public RawTable(List<String> headers, List<Map<String, String>> rows) {
        this.headers = new ArrayList<>(headers);
        this.rows = rows;
    }

    public List<String> getHeaders() {
        return Collections.unmodifiableList(headers);
    }

    public List<Map<String, String>> getRows() {
        return Collections.unmodifiableList(rows);
    }

    public int rowCount() {
        return rows.size();
    }

    /**
     * The first {@code n} rows (or fewer), used to give the schema mapper a
     * small, representative sample. Returned as independent copies.
     */
    public List<Map<String, String>> sampleRows(int n) {
        List<Map<String, String>> sample = new ArrayList<>();
        for (int i = 0; i < Math.min(n, rows.size()); i++) {
            sample.add(new LinkedHashMap<>(rows.get(i)));
        }
        return sample;
    }
}
