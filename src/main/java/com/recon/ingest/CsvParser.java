package com.recon.ingest;

import com.opencsv.CSVParserBuilder;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.exceptions.CsvValidationException;
import com.recon.model.enums.FileFormat;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenCSV-based {@link RawTableParser}. Handles both {@code CSV} (comma) and
 * {@code TSV} (tab) by choosing the separator from the descriptor's format.
 *
 * <p>The first physical row is treated as the header. Every subsequent row is
 * turned into an ordered {@code header -> cell} map. Missing trailing cells map
 * to {@code null} (absent, not empty-string-fabricated); empty cells become
 * {@code null} too so that downstream "null means absent" holds uniformly.
 */
@Component
public class CsvParser implements RawTableParser {

    @Override
    public boolean supports(SourceDescriptor descriptor) {
        FileFormat fmt = descriptor.getFileFormat();
        return fmt == FileFormat.CSV || fmt == FileFormat.TSV;
    }

    @Override
    public RawTable parse(SourceDescriptor descriptor) throws IOException {
        char separator = descriptor.getFileFormat() == FileFormat.TSV ? '\t' : ',';
        Path path = Path.of(descriptor.getFilePath());

        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8);
             CSVReader csv = new CSVReaderBuilder(reader)
                     .withCSVParser(new CSVParserBuilder().withSeparator(separator).build())
                     .build()) {

            String[] headerRow = csv.readNextSilently();
            if (headerRow == null) {
                return new RawTable(List.of(), new ArrayList<>());
            }
            List<String> headers = new ArrayList<>();
            for (String h : headerRow) {
                headers.add(h == null ? "" : h.trim());
            }

            List<Map<String, String>> rows = new ArrayList<>();
            String[] line;
            while ((line = readNext(csv)) != null) {
                if (isBlankLine(line)) {
                    continue;
                }
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < headers.size(); i++) {
                    String value = (i < line.length) ? line[i] : null;
                    row.put(headers.get(i), normalize(value));
                }
                rows.add(row);
            }
            return new RawTable(headers, rows);
        }
    }

    private static String[] readNext(CSVReader csv) throws IOException {
        try {
            return csv.readNext();
        } catch (CsvValidationException e) {
            throw new IOException("Malformed CSV: " + e.getMessage(), e);
        }
    }

    private static boolean isBlankLine(String[] line) {
        if (line.length == 0) {
            return true;
        }
        for (String cell : line) {
            if (cell != null && !cell.trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Trim and convert empty strings to null so "null means absent" is uniform.
     */
    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
