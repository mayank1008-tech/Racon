package com.recon.config;

import com.recon.ingest.CanonicalRecordFactory;
import com.recon.ingest.LlmSchemaMapper;
import com.recon.ingest.ManualSchemaMapper;
import com.recon.ingest.RawTableParser;
import com.recon.ingest.SchemaMapper;
import com.recon.ingest.SourceRegistrar;
import com.recon.matching.GlobalAssigner;
import com.recon.matching.hop1.CandidateGenerator;
import com.recon.matching.hop1.CandidateSource;
import com.recon.matching.hop1.OrphanDetector;
import com.recon.matching.hop1.candidates.ExactKeySource;
import com.recon.matching.hop1.candidates.FuzzyAmountDateSource;
import com.recon.matching.hop1.candidates.TextSimilaritySource;
import com.recon.matching.hop2.Hop2CandidateGenerator;
import com.recon.matching.hop2.Hop2CandidateSource;
import com.recon.matching.hop2.Hop2GlobalAssigner;
import com.recon.matching.hop2.Hop2OrphanDetector;
import com.recon.matching.hop2.SettlementGrouper;
import com.recon.matching.hop2.candidates.FuzzySettlementSource;
import com.recon.matching.hop2.candidates.SettlementIdNarrationSource;
import com.recon.matching.hop2.candidates.SettlementUtrSource;
import com.recon.pipeline.hop1.Hop1Pipeline;
import com.recon.pipeline.hop2.Hop2Pipeline;
import com.recon.preprocess.PoolBuilder;
import com.recon.preprocess.PreMatchValidator;
import com.recon.preprocess.PreprocessService;
import com.recon.preprocess.RefundLinker;
import com.recon.validation.hop1.StatusAssigner;
import com.recon.validation.hop1.ValidationCheck;
import com.recon.validation.hop1.ValidationEngine;
import com.recon.validation.hop2.CombinedStatusAssigner;
import com.recon.validation.hop2.Hop2StatusAssigner;
import com.recon.validation.hop2.Hop2ValidationCheck;
import com.recon.validation.hop2.Hop2ValidationEngine;
import com.recon.validation.hop2.checks.SettlementCompletenessCheck;
import com.recon.validation.hop2.checks.SettlementDateCheck;
import com.recon.validation.hop2.checks.SettlementSumCheck;
import com.recon.validation.hop2.checks.SettlementUtrCheck;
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

    // --- Hop 2 Matching (Steps 2.5, 2.6, 2.9) ---

    @Bean
    public SettlementGrouper settlementGrouper() {
        return new SettlementGrouper();
    }

    @Bean
    public SettlementIdNarrationSource settlementIdNarrationSource() {
        return new SettlementIdNarrationSource();
    }

    @Bean
    public SettlementUtrSource settlementUtrSource() {
        return new SettlementUtrSource();
    }

    @Bean
    public FuzzySettlementSource fuzzySettlementSource() {
        return new FuzzySettlementSource();
    }

    /**
     * Injects only Hop 2 sources: {@link Hop2CandidateSource} is a distinct
     * interface from Hop 1's {@code CandidateSource}, so the two strategy lists
     * cannot cross-contaminate.
     */
    @Bean
    public Hop2CandidateGenerator hop2CandidateGenerator(List<Hop2CandidateSource> sources) {
        return new Hop2CandidateGenerator(sources);
    }

    /**
     * Hop 2's own Stage B. Not Hop 1's {@link GlobalAssigner}: settlement is Many:1
     * and the architecture specifies different tiebreaks (later date, then higher
     * UTR, then lower row number).
     */
    @Bean
    public Hop2GlobalAssigner hop2GlobalAssigner() {
        return new Hop2GlobalAssigner();
    }

    @Bean
    public Hop2OrphanDetector hop2OrphanDetector() {
        return new Hop2OrphanDetector();
    }

    // --- Hop 2 Validation (Steps 2.7, 2.8, 2.10) ---

    @Bean
    public SettlementSumCheck settlementSumCheck() {
        return new SettlementSumCheck();
    }

    @Bean
    public SettlementDateCheck settlementDateCheck() {
        return new SettlementDateCheck();
    }

    @Bean
    public SettlementUtrCheck settlementUtrCheck() {
        return new SettlementUtrCheck();
    }

    @Bean
    public SettlementCompletenessCheck settlementCompletenessCheck() {
        return new SettlementCompletenessCheck();
    }

    @Bean
    public Hop2ValidationEngine hop2ValidationEngine(List<Hop2ValidationCheck> checks) {
        return new Hop2ValidationEngine(checks);
    }

    @Bean
    public Hop2StatusAssigner hop2StatusAssigner() {
        return new Hop2StatusAssigner();
    }

    @Bean
    public CombinedStatusAssigner combinedStatusAssigner() {
        return new CombinedStatusAssigner();
    }

    // --- Hop 2 Pipeline ---

    @Bean
    public Hop2Pipeline hop2Pipeline(SettlementGrouper settlementGrouper,
                                     Hop2CandidateGenerator hop2CandidateGenerator,
                                     Hop2GlobalAssigner hop2GlobalAssigner,
                                     Hop2OrphanDetector hop2OrphanDetector,
                                     Hop2ValidationEngine hop2ValidationEngine,
                                     Hop2StatusAssigner hop2StatusAssigner,
                                     CombinedStatusAssigner combinedStatusAssigner) {
        return new Hop2Pipeline(settlementGrouper, hop2CandidateGenerator, hop2GlobalAssigner,
                hop2OrphanDetector, hop2ValidationEngine, hop2StatusAssigner,
                combinedStatusAssigner);
    }
}
