package com.recon.preprocess;

import com.recon.config.ReconConfig;
import com.recon.ingest.SourceDescriptor;
import com.recon.ingest.SourceRegistrar;
import com.recon.model.CanonicalRecord;
import com.recon.model.RefundLinkage;
import com.recon.model.SourcePool;

import java.time.LocalDate;
import java.util.List;

/**
 * Phase 1 facade (Steps 1.1 → 1.6) for a single source: ingest → pre-match
 * validate → pool build → refund link. Produces a {@link PreparedSource} ready
 * for cross-source matching.
 *
 * <p>Not a Spring {@code @Component} itself — it is wired in configuration so
 * the {@link SourceRegistrar} (which needs the ordered parser list + schema
 * mapper) can be injected explicitly.
 */
public class PreprocessService {

    private final SourceRegistrar sourceRegistrar;
    private final PreMatchValidator preMatchValidator;
    private final PoolBuilder poolBuilder;
    private final RefundLinker refundLinker;

    public PreprocessService(SourceRegistrar sourceRegistrar,
                             PreMatchValidator preMatchValidator,
                             PoolBuilder poolBuilder,
                             RefundLinker refundLinker) {
        this.sourceRegistrar = sourceRegistrar;
        this.preMatchValidator = preMatchValidator;
        this.poolBuilder = poolBuilder;
        this.refundLinker = refundLinker;
    }

    /**
     * Run all of Phase 1 for one source.
     *
     * @param descriptor the registered source
     * @param today      reference date for the pre-match date sanity check
     * @param config     recon config (fuzzy refund window, etc.)
     */
    public PreparedSource prepare(SourceDescriptor descriptor, LocalDate today, ReconConfig config) {
        List<CanonicalRecord> records = sourceRegistrar.ingest(descriptor);

        PreMatchReport report = preMatchValidator.validate(descriptor.getSourceName(), records, today);

        SourcePool pool = poolBuilder.build(
                descriptor.getSourceName(), descriptor.getSourceType(), records, report);

        RefundLinkage linkage = refundLinker.link(pool, config);

        return new PreparedSource(pool, linkage, report);
    }
}
