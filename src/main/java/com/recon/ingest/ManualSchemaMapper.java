package com.recon.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Config-file-based {@link SchemaMapper} (Step 1.2 fallback / testing path).
 *
 * <p>Mappings are resolved by convention: for a source named {@code X} the
 * mapper looks for {@code <mappingDir>/X.mapping.json} on the filesystem first,
 * then on the classpath under {@code mappings/X.mapping.json}. This makes the
 * pipeline fully runnable and 100% deterministic with zero LLM/API keys.
 *
 * <p>Mappings may also be registered programmatically via
 * {@link #register(String, SchemaMapping)} — used heavily by unit tests.
 */
public class ManualSchemaMapper implements SchemaMapper {

    private static final Logger log = LoggerFactory.getLogger(ManualSchemaMapper.class);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Path mappingDir;
    private final Map<String, SchemaMapping> registered = new LinkedHashMap<>();

    public ManualSchemaMapper() {
        this(null);
    }

    /**
     * @param mappingDir optional directory to look for {@code <name>.mapping.json};
     *                   may be null to use classpath-only resolution
     */
    public ManualSchemaMapper(Path mappingDir) {
        this.mappingDir = mappingDir;
    }

    /**
     * Register an in-memory mapping for a source name (highest precedence).
     */
    public ManualSchemaMapper register(String sourceName, SchemaMapping mapping) {
        registered.put(sourceName, mapping);
        return this;
    }

    /**
     * Drop any in-memory mapping registered for a source name, falling back to
     * filesystem/classpath resolution.
     *
     * <p>This mapper is a singleton in the web application, so a registration made by one
     * upload would otherwise still be in force on the next run — including a run of the
     * bundled labelled batch, whose accuracy figure would then be measured against a feed
     * read through someone else's column names. Both run endpoints clear all three source
     * names before they start.
     */
    public ManualSchemaMapper unregister(String sourceName) {
        registered.remove(sourceName);
        return this;
    }

    @Override
    public SchemaMapping mapSchema(SourceDescriptor descriptor, RawTable rawTable) {
        String name = descriptor.getSourceName();

        // 1. Programmatically registered mapping wins.
        if (registered.containsKey(name)) {
            log.info("Using registered in-memory mapping for source '{}'", name);
            return registered.get(name);
        }

        String fileName = name + ".mapping.json";

        // 2. Filesystem mappingDir.
        if (mappingDir != null) {
            Path candidate = mappingDir.resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                log.info("Loading mapping for source '{}' from {}", name, candidate);
                try {
                    return objectMapper.readValue(Files.readAllBytes(candidate), SchemaMapping.class);
                } catch (IOException e) {
                    throw new UncheckedIOException("Failed to read mapping file " + candidate, e);
                }
            }
        }

        // 3. Classpath: mappings/<name>.mapping.json
        String classpathLocation = "mappings/" + fileName;
        try (InputStream in = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(classpathLocation)) {
            if (in != null) {
                log.info("Loading mapping for source '{}' from classpath:{}", name, classpathLocation);
                return objectMapper.readValue(in, SchemaMapping.class);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read classpath mapping " + classpathLocation, e);
        }

        throw new IllegalStateException("No manual mapping found for source '" + name
                + "'. Register one, or provide " + fileName
                + " in the mapping directory or on the classpath under mappings/.");
    }
}
