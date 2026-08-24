package com.recon.ingest;

import com.recon.model.CanonicalRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * Step 1.1 orchestrator: given a {@link SourceDescriptor}, select the right
 * {@link RawTableParser}, obtain a {@link SchemaMapping} from the injected
 * {@link SchemaMapper}, and materialize canonical records via the
 * {@link CanonicalRecordFactory}.
 *
 * <p>Dependency Inversion: the registrar depends on the {@link RawTableParser}
 * and {@link SchemaMapper} abstractions, so parsers and mapping strategies are
 * swappable without touching this class.
 */
public class SourceRegistrar {

    private static final Logger log = LoggerFactory.getLogger(SourceRegistrar.class);

    private final List<RawTableParser> parsers;
    private final SchemaMapper schemaMapper;
    private final CanonicalRecordFactory recordFactory;

    public SourceRegistrar(List<RawTableParser> parsers,
                           SchemaMapper schemaMapper,
                           CanonicalRecordFactory recordFactory) {
        this.parsers = parsers;
        this.schemaMapper = schemaMapper;
        this.recordFactory = recordFactory;
    }

    /**
     * Parse + map + normalize one source into canonical records.
     */
    public List<CanonicalRecord> ingest(SourceDescriptor descriptor) {
        log.info("Ingesting source {}", descriptor);
        RawTableParser parser = selectParser(descriptor);
        RawTable rawTable;
        try {
            rawTable = parser.parse(descriptor);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to parse source " + descriptor.getSourceName(), e);
        }
        log.info("Parsed {} raw rows ({} columns) for source '{}'",
                rawTable.rowCount(), rawTable.getHeaders().size(), descriptor.getSourceName());

        SchemaMapping mapping = schemaMapper.mapSchema(descriptor, rawTable);
        if (mapping == null || mapping.isEmpty()) {
            throw new IllegalStateException("Empty schema mapping for source '"
                    + descriptor.getSourceName() + "' — cannot build canonical records");
        }

        return recordFactory.build(descriptor.getSourceName(), rawTable, mapping);
    }

    private RawTableParser selectParser(SourceDescriptor descriptor) {
        for (RawTableParser parser : parsers) {
            if (parser.supports(descriptor)) {
                return parser;
            }
        }
        throw new IllegalArgumentException("No parser supports format "
                + descriptor.getFileFormat() + " for source '" + descriptor.getSourceName() + "'");
    }
}
