package com.recon.ingest;

import com.recon.model.enums.FileFormat;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Apache POI-based {@link RawTableParser} for XLSX files.
 *
 * <p>Reads the first sheet of the workbook. The first physical row is assumed
 * to be the header row. Blank cells are converted to null.
 */
@Component
public class XlsxParser implements RawTableParser {

    @Override
    public boolean supports(SourceDescriptor descriptor) {
        return descriptor.getFileFormat() == FileFormat.EXCEL;
    }

    @Override
    public RawTable parse(SourceDescriptor descriptor) throws IOException {
        List<String> headers = new ArrayList<>();
        List<Map<String, String>> rows = new ArrayList<>();

        try (InputStream is = new FileInputStream(descriptor.getFilePath());
             Workbook workbook = new XSSFWorkbook(is)) {

            Sheet sheet = workbook.getSheetAt(0);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                return new RawTable(headers, rows);
            }

            // Assume the very first physical row is the header
            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            if (headerRow == null) {
                return new RawTable(headers, rows);
            }

            int minColIx = headerRow.getFirstCellNum();
            int maxColIx = headerRow.getLastCellNum();

            for (int colIx = minColIx; colIx < maxColIx; colIx++) {
                Cell cell = headerRow.getCell(colIx);
                String headerVal = getCellValueAsString(cell);
                // If header is null, use a placeholder or empty string to preserve index alignment
                headers.add(headerVal == null ? "COLUMN_" + colIx : headerVal);
            }

            for (int i = sheet.getFirstRowNum() + 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }

                Map<String, String> rowMap = new LinkedHashMap<>();
                for (int colIx = 0; colIx < headers.size(); colIx++) {
                    // Cell indexes correspond to minColIx offset
                    Cell cell = row.getCell(minColIx + colIx);
                    String val = getCellValueAsString(cell);
                    rowMap.put(headers.get(colIx), val);
                }
                
                // Only add if row is not completely empty
                boolean hasData = rowMap.values().stream().anyMatch(v -> v != null);
                if (hasData) {
                    rows.add(rowMap);
                }
            }
        }
        return new RawTable(headers, rows);
    }

    private String getCellValueAsString(Cell cell) {
        if (cell == null) {
            return null;
        }
        DataFormatter formatter = new DataFormatter();
        String text = formatter.formatCellValue(cell);
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        return text.trim();
    }
}
