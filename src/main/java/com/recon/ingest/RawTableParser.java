package com.recon.ingest;

import java.io.IOException;

/**
 * Strategy for turning a source file into a {@link RawTable} of untyped string
 * cells (Step 1.1 → 1.2 boundary). One implementation per file format.
 *
 * <p>Open/Closed: new formats are added by implementing this interface, without
 * touching existing parsers or the registrar.
 */
public interface RawTableParser {

    /**
     * @return true if this parser handles the given descriptor's file format.
     */
    boolean supports(SourceDescriptor descriptor);

    /**
     * Parse the file referenced by the descriptor into a {@link RawTable}.
     *
     * @throws IOException if the file cannot be read or parsed
     */
    RawTable parse(SourceDescriptor descriptor) throws IOException;
}
