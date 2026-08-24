package com.recon.ingest;

/**
 * Produces a {@link SchemaMapping} for a source (Step 1.2). Implementations may
 * derive the mapping from an LLM call or from a hand-written config file.
 *
 * <p>Dependency Inversion: the ingest pipeline depends on this interface, not on
 * a concrete mapper, so the LLM path and the manual path are interchangeable.
 */
public interface SchemaMapper {

    /**
     * Determine the column → canonical-field mapping for the given source.
     *
     * @param descriptor the registered source
     * @param rawTable   the parsed raw table (headers + rows) used for header
     *                   inspection / sampling
     * @return a non-null schema mapping (may be empty if nothing could be mapped)
     */
    SchemaMapping mapSchema(SourceDescriptor descriptor, RawTable rawTable);
}
