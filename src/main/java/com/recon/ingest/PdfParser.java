package com.recon.ingest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.recon.ai.LlmClient;
import com.recon.model.enums.FileFormat;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI-powered {@link RawTableParser} for PDF files.
 *
 * <p>PDFs do not naturally contain tables. This parser uses Apache PDFBox to
 * extract the raw text, preserving visual positioning where possible, and sends
 * the text to the {@link LlmClient} to map it into a structured 2D string array.
 */
@Component
public class PdfParser implements RawTableParser {

    private static final Logger log = LoggerFactory.getLogger(PdfParser.class);
    
    private final LlmClient llmClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public PdfParser(LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    @Override
    public boolean supports(SourceDescriptor descriptor) {
        return descriptor.getFileFormat() == FileFormat.PDF;
    }

    @Override
    public RawTable parse(SourceDescriptor descriptor) throws IOException {
        if (!llmClient.isConfigured()) {
            throw new IOException("Cannot parse PDF '" + descriptor.getSourceName() 
                    + "' because LLM client is not configured. PDF parsing requires the AI layer API key.");
        }

        String rawText = extractTextFromPdf(descriptor.getFilePath());
        if (rawText == null || rawText.isBlank()) {
            log.warn("Extracted empty text from PDF '{}'", descriptor.getSourceName());
            return new RawTable(List.of(), List.of());
        }

        log.info("Requesting LLM to extract table from PDF '{}' ({} chars)", descriptor.getSourceName(), rawText.length());

        String prompt = "You are a data extraction assistant. I will provide raw text extracted from a PDF document representing a financial table (e.g. bank statement, ledger). "
                + "Convert the text into a clean 2D array of strings. The first row must be the column headers. "
                + "The remaining rows must be the data rows aligned with those headers. "
                + "Output ONLY the raw JSON array. Here is the PDF text:\n\n" + rawText;

        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "array");
        ObjectNode outerItems = schema.putObject("items");
        outerItems.put("type", "array");
        outerItems.putObject("items").put("type", "string");

        String jsonResponse = llmClient.completeJson(prompt, schema);
        
        if (jsonResponse == null || jsonResponse.isBlank()) {
            throw new IOException("LLM failed to extract table from PDF '" + descriptor.getSourceName() + "' (no completion returned).");
        }

        List<List<String>> tableData;
        try {
            tableData = mapper.readValue(jsonResponse, new TypeReference<List<List<String>>>() {});
        } catch (Exception e) {
            throw new IOException("Failed to parse LLM response into 2D array for PDF '" + descriptor.getSourceName() + "'", e);
        }
        
        if (tableData.isEmpty()) {
            return new RawTable(List.of(), List.of());
        }

        List<String> headers = tableData.get(0);
        List<Map<String, String>> rows = new ArrayList<>();

        for (int i = 1; i < tableData.size(); i++) {
            List<String> rowData = tableData.get(i);
            Map<String, String> rowMap = new LinkedHashMap<>();
            for (int j = 0; j < headers.size(); j++) {
                String val = null;
                if (j < rowData.size()) {
                    val = rowData.get(j);
                    if (val != null && val.trim().isEmpty()) {
                        val = null;
                    }
                }
                rowMap.put(headers.get(j), val);
            }
            rows.add(rowMap);
        }

        log.info("Successfully extracted {} headers and {} rows from PDF '{}'", headers.size(), rows.size(), descriptor.getSourceName());
        return new RawTable(headers, rows);
    }

    private String extractTextFromPdf(String filePath) throws IOException {
        try (PDDocument document = Loader.loadPDF(new File(filePath))) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true); 
            return stripper.getText(document);
        }
    }
}
