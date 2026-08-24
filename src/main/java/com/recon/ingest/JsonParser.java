package com.recon.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.recon.model.enums.FileFormat;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Jackson-based {@link RawTableParser} for JSON files.
 *
 * <p>Accepts either a top-level array of flat objects, or an object with a
 * single array property (e.g. {@code {"records": [ ... ]}}). Each object
 * becomes an ordered {@code key -> stringified value} map. The header list is
 * the union of all keys in first-seen order, so sparse objects still yield a
 * stable column set. Scalar values are stringified; nulls stay null.
 */
@Component
public class JsonParser implements RawTableParser {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public boolean supports(SourceDescriptor descriptor) {
        return descriptor.getFileFormat() == FileFormat.JSON;
    }

    @Override
    public RawTable parse(SourceDescriptor descriptor) throws IOException {
        Path path = Path.of(descriptor.getFilePath());
        byte[] bytes = Files.readAllBytes(path);
        JsonNode root = objectMapper.readTree(bytes);

        JsonNode arrayNode = locateArray(root);
        if (arrayNode == null || !arrayNode.isArray()) {
            throw new IOException("JSON source " + descriptor.getSourceName()
                    + " must be an array of objects or an object containing one array property");
        }

        // First pass: collect the union of keys in first-seen order (deterministic).
        Set<String> headerSet = new LinkedHashSet<>();
        for (JsonNode element : arrayNode) {
            if (element.isObject()) {
                Iterator<String> names = element.fieldNames();
                while (names.hasNext()) {
                    headerSet.add(names.next());
                }
            }
        }
        List<String> headers = new ArrayList<>(headerSet);

        // Second pass: build ordered rows.
        List<Map<String, String>> rows = new ArrayList<>();
        for (JsonNode element : arrayNode) {
            if (!element.isObject()) {
                continue;
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (String header : headers) {
                JsonNode value = element.get(header);
                row.put(header, stringify(value));
            }
            rows.add(row);
        }
        return new RawTable(headers, rows);
    }

    private JsonNode locateArray(JsonNode root) {
        if (root.isArray()) {
            return root;
        }
        if (root.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (entry.getValue().isArray()) {
                    return entry.getValue();
                }
            }
        }
        return null;
    }

    /**
     * Convert a JSON scalar to its string form. Null and JSON null map to null
     * so "null means absent" holds; empty strings also become null.
     */
    private String stringify(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.isValueNode() ? value.asText() : value.toString();
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
