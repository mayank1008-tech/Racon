package com.recon.config;

import com.recon.ingest.CanonicalRecordFactory;
import com.recon.ingest.LlmSchemaMapper;
import com.recon.ingest.ManualSchemaMapper;
import com.recon.ingest.RawTableParser;
import com.recon.ingest.SchemaMapper;
import com.recon.ingest.SourceRegistrar;
import com.recon.matching.CandidateGenerator;
import com.recon.matching.CandidateSource;
import com.recon.matching.GlobalAssigner;
import com.recon.matching.OrphanDetector;
import com.recon.matching.candidates.ExactKeySource;
import com.recon.matching.candidates.FuzzyAmountDateSource;
import com.recon.matching.candidates.TextSimilaritySource;
import com.recon.pipeline.Hop1Pipeline;
import com.recon.preprocess.PoolBuilder;
import com.recon.preprocess.PreMatchValidator;
import com.recon.preprocess.PreprocessService;
import com.recon.preprocess.RefundLinker;
import com.recon.validation.StatusAssigner;
import com.recon.validation.ValidationCheck;
import com.recon.validation.ValidationEngine;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Central Spring wiring for collaborators that are not themselves annotated as
 * {@code @Component} (interfaces, strategy lists, orchestrators). This is the
 * single composition root — everything depends on abstractions and is assembled
 * here (Dependency Inversion in practice).
 */
@Configuration
public class ReconBeansConfig {

    /** Default Hop 1 configuration (Section 2.0 defaults). */
    @Bean
    public ReconConfig reconConfig() {
        return ReconConfig.defaults();
    }

    // --- Ingest ---

    /**
     * Schema mapper: LLM path with a manual fallback. No API key is hardcoded;
     * {@link LlmSchemaMapper} reads {@code RECON_LLM_API_KEY} and delegates to
     * the {@link ManualSchemaMapper} when it is absent. Mappings are resolved
     * from the classpath ({@code mappings/<source>.mapping.json}).
     */
    @Bean
    public SchemaMapper schemaMapper() {
        ManualSchemaMapper manual = new ManualSchemaMapper();
        return new LlmSchemaMapper(manual);
    }

    @Bean
    public SourceRegistrar sourceRegistrar(List<RawTableParser> parsers,
                                           SchemaMapper schemaMapper,
                                           CanonicalRecordFactory recordFactory) {
        return new SourceRegistrar(parsers, schemaMapper, recordFactory);
    }

    // --- Preprocess facade ---

    @Bean
    public PreprocessService preprocessService(SourceRegistrar sourceRegistrar,
                                               PreMatchValidator preMatchValidator,
                                               PoolBuilder poolBuilder,
                                               RefundLinker refundLinker) {
        return new PreprocessService(sourceRegistrar, preMatchValidator, poolBuilder, refundLinker);
    }

    // --- Matching ---

    @Bean
    public ExactKeySource exactKeySource() {
        return new ExactKeySource();
    }

    @Bean
    public FuzzyAmountDateSource fuzzyAmountDateSource() {
        return new FuzzyAmountDateSource();
    }

    @Bean
    public TextSimilaritySource textSimilaritySource() {
        return new TextSimilaritySource();
    }

    @Bean
    public CandidateGenerator candidateGenerator(List<CandidateSource> sources) {
        return new CandidateGenerator(sources);
    }

    @Bean
    public GlobalAssigner globalAssigner() {
        return new GlobalAssigner();
    }

    @Bean
    public OrphanDetector orphanDetector() {
        return new OrphanDetector();
    }

    // --- Validation ---

    @Bean
    public ValidationEngine validationEngine(List<ValidationCheck> checks) {
        return new ValidationEngine(checks);
    }

    // --- Pipeline ---

    @Bean
    public Hop1Pipeline hop1Pipeline(CandidateGenerator candidateGenerator,
                                     GlobalAssigner globalAssigner,
                                     OrphanDetector orphanDetector,
                                     ValidationEngine validationEngine,
                                     StatusAssigner statusAssigner) {
        return new Hop1Pipeline(candidateGenerator, globalAssigner, orphanDetector,
                validationEngine, statusAssigner);
    }
}
