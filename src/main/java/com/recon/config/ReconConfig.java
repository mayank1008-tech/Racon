package com.recon.config;

import com.recon.model.enums.PaymentMethod;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Chain configuration for Hop 1 (Step 2.0): contracted fee rates, tolerances,
 * date windows, and matching behavior knobs — plus the Hop 2 settlement keys and
 * the Phase 3 AI-review knobs.
 *
 * <p>Fee <b>rates</b> are doubles (contractual percentages), but every computed
 * fee <b>amount</b> is integer paise. Rate math is done once per record and
 * truncated to paise via {@code (long)} casts exactly as the spec prescribes.
 */
public class ReconConfig {

    private final Map<PaymentMethod, Double> mdrRates;
    private final double gstRate;
    private final double tdsRate;
    private final String tdsSection;

    private final long feeTolerancePaise;
    private final long amountTolerancePaise;
    private final int dateToleranceDays;
    //We dont handle the weekends because ledger aur gateway mai kya baat ki chutti bc
    private final int settlementWindowDays;

    private final double ambiguousPairConfidenceCap;

    // --- Hop 2 (Gateway Settlement Group → Bank), Steps 2.5 – 2.8 ---
    //In this our code handles weekends and promise T + 2 days window
    private final int settlementWindowBusinessDays;
    private final long settlementTolerancePaise;
    private final int fuzzySettlementDateToleranceBusinessDays;
    private final int settlementSlightDelayBusinessDays;
    private final double hop2AmbiguousConfidenceCap;
    private final Set<String> settlementIdSentinels;

    // --- Phase 3 (AI Review Layer), Steps 3.1 + 3.3 ---
    private final boolean aiReviewEnabled;
    private final int aiMaxExplainedCases;
    private final boolean aiBatchSummaryEnabled;

    private ReconConfig(Builder b) {
        this.mdrRates = b.mdrRates;
        this.gstRate = b.gstRate;
        this.tdsRate = b.tdsRate;
        this.tdsSection = b.tdsSection;
        this.feeTolerancePaise = b.feeTolerancePaise;
        this.amountTolerancePaise = b.amountTolerancePaise;
        this.dateToleranceDays = b.dateToleranceDays;
        this.settlementWindowDays = b.settlementWindowDays;
        this.ambiguousPairConfidenceCap = b.ambiguousPairConfidenceCap;
        this.settlementWindowBusinessDays = b.settlementWindowBusinessDays;
        this.settlementTolerancePaise = b.settlementTolerancePaise;
        this.fuzzySettlementDateToleranceBusinessDays = b.fuzzySettlementDateToleranceBusinessDays;
        this.settlementSlightDelayBusinessDays = b.settlementSlightDelayBusinessDays;
        this.hop2AmbiguousConfidenceCap = b.hop2AmbiguousConfidenceCap;
        this.settlementIdSentinels = b.settlementIdSentinels;
        this.aiReviewEnabled = b.aiReviewEnabled;
        this.aiMaxExplainedCases = b.aiMaxExplainedCases;
        this.aiBatchSummaryEnabled = b.aiBatchSummaryEnabled;
    }

    /**
     * Sensible hackathon defaults matching the worked example in Section 3
     * (UPI 0%, cards 2%, GST 18%, TDS 1% under 194-O; exact-only fuzzy amount,
     * ±2 day date tolerance, T+2 settlement).
     */
    public static ReconConfig defaults() {
        Map<PaymentMethod, Double> rates = new EnumMap<>(PaymentMethod.class);
        rates.put(PaymentMethod.UPI, 0.0);
        rates.put(PaymentMethod.CREDIT_CARD, 0.018); 
        rates.put(PaymentMethod.DEBIT_CARD, 0.009);  
        rates.put(PaymentMethod.NET_BANKING, 0.012); 
        rates.put(PaymentMethod.WALLET, 0.015);      
        rates.put(PaymentMethod.IMPS, 0.005);        
        rates.put(PaymentMethod.NEFT, 0.0);
        rates.put(PaymentMethod.RTGS, 0.0);
        rates.put(PaymentMethod.OTHER, 0.02);

        return new Builder()
                .mdrRates(rates)
                .gstRate(0.18)
                .tdsRate(0.01)
                .tdsSection("194-O")
                
                // HOP 1 TUNING
                .feeTolerancePaise(10) // 10 paise float truncation buffer
                .amountTolerancePaise(200) // Allows fuzzy matching up to a 2 INR discrepancy
                .dateToleranceDays(3) 
                .settlementWindowDays(3)
                .ambiguousPairConfidenceCap(0.5)
                
                // HOP 2 TUNING
                .settlementWindowBusinessDays(2) 
                .settlementTolerancePaise(10000) // 100 INR buffer to absorb injected bank processing fees
                .fuzzySettlementDateToleranceBusinessDays(3)
                .settlementSlightDelayBusinessDays(5)
                .hop2AmbiguousConfidenceCap(0.5)
                .settlementIdSentinels(Set.of(
                        "PENDING_SETTLEMENT", "PENDING", "UNSETTLED", "NOT_SETTLED",
                        "NONE", "NA", "N/A", "-"))

                // PHASE 3 TUNING (AI review layer)
                .aiReviewEnabled(true)
                .aiMaxExplainedCases(10)
                .aiBatchSummaryEnabled(true)
                .build();
    }

    /**
     * The contracted MDR rate for a payment method. Returns the OTHER rate when
     * the method is null/unknown so callers always get a defined contract.
     */
    public double mdrRateFor(PaymentMethod method) {
        if (method == null) {
            return mdrRates.getOrDefault(PaymentMethod.OTHER, 0.0);
        }
        return mdrRates.getOrDefault(method, mdrRates.getOrDefault(PaymentMethod.OTHER, 0.0));
    }

    public Map<PaymentMethod, Double> getMdrRates() {
        return mdrRates;
    }

    public double getGstRate() {
        return gstRate;
    }

    public double getTdsRate() {
        return tdsRate;
    }

    public String getTdsSection() {
        return tdsSection;
    }

    public long getFeeTolerancePaise() {
        return feeTolerancePaise;
    }

    public long getAmountTolerancePaise() {
        return amountTolerancePaise;
    }

    public int getDateToleranceDays() {
        return dateToleranceDays;
    }

    public int getSettlementWindowDays() {
        return settlementWindowDays;
    }

    public double getAmbiguousPairConfidenceCap() {
        return ambiguousPairConfidenceCap;
    }

    // --- Hop 2 getters ---

    /**
     * The contracted settlement window in <b>business</b> days (T+N). Used twice,
     * from a single key so the two can never disagree: Step 2.5 derives a group's
     * expected settlement date as {@code MAX(transaction_date) + N business days}
     * when the gateway supplied no settlement date, and Step 2.8 uses N / 2N as
     * the PENDING → OVERDUE → MISSING age boundaries for an unpaired group.
     */
    public int getSettlementWindowBusinessDays() {
        return settlementWindowBusinessDays;
    }

    /**
     * Allowed absolute difference (paise) between a settlement group's expected
     * payout ({@code SUM(net_amount)}) and the bank credit. Default 0 — exact
     * only; raise it when the bank is known to deduct a wire fee, and Check 1 will
     * still report the shortfall as {@code SETTLEMENT_SUM_CLOSE}.
     */
    public long getSettlementTolerancePaise() {
        return settlementTolerancePaise;
    }

    /**
     * How far either side of a group's expected settlement date the fuzzy fallback
     * (Attempt 3) may look for a bank credit, in business days.
     */
    public int getFuzzySettlementDateToleranceBusinessDays() {
        return fuzzySettlementDateToleranceBusinessDays;
    }

    /**
     * The business-day boundary between "slightly delayed" (still a PASS — money
     * arrived, just late) and "significantly delayed" (a FAIL) in Check 2.
     */
    public int getSettlementSlightDelayBusinessDays() {
        return settlementSlightDelayBusinessDays;
    }

    /**
     * Confidence cap applied to an ambiguous Hop 2 pairing (the Hop 2 analogue of
     * {@link #getAmbiguousPairConfidenceCap()}).
     */
    public double getHop2AmbiguousConfidenceCap() {
        return hop2AmbiguousConfidenceCap;
    }

    /**
     * Tokens a gateway may put in {@code settlement_id} that are <b>not</b> an
     * identifier — they are the feed's way of saying "no payout batch assigned yet"
     * ({@code PENDING_SETTLEMENT}, {@code UNSETTLED}, {@code N/A}, …).
     *
     * <p>Configurable because the placeholder is a per-gateway convention, not a
     * standard. A token treated as a real id would collect every record sharing it
     * into one fictitious batch whose "expected payout" is the sum of unrelated
     * captures — then report that fiction as a single missing settlement worth the lot.
     * Stored uppercase; compare via {@link #isSettlementIdSentinel(String)}.
     */
    public Set<String> getSettlementIdSentinels() {
        return settlementIdSentinels;
    }

    /**
     * Whether {@code settlementId} is a placeholder rather than a batch identifier.
     * The trim-and-uppercase rule lives here so Step 2.5 and any future caller cannot
     * normalise differently and disagree about the same value.
     *
     * @return false for null or blank — that is "absent", a distinct case the caller
     *         must handle separately ({@code NO_SETTLEMENT_ID}).
     */
    public boolean isSettlementIdSentinel(String settlementId) {
        if (settlementId == null || settlementId.isBlank()) {
            return false;
        }
        return settlementIdSentinels.contains(settlementId.trim().toUpperCase(Locale.ROOT));
    }

    // --- Phase 3 getters (AI Review Layer) ---

    /**
     * Master switch for the AI review layer. When false the pipeline still assembles
     * and ranks every exception case — only the LLM calls are skipped, so the report
     * degrades to its deterministic content instead of disappearing.
     */
    public boolean isAiReviewEnabled() {
        return aiReviewEnabled;
    }

    /**
     * How many exception cases receive an individual Step 3.1 LLM explanation, taken
     * from the top of the financial-impact ranking.
     *
     * <p>Step 3.1 as written explains <i>every</i> non-reconciled record; on a real
     * batch that is one call per record, which is slow and rate-limit bound for no
     * extra insight on the long tail of identical small breaks. Capping at the N
     * largest exposures spends the call budget where the money is, and every other
     * case still carries its deterministic exceptions, evidence and impact. This is
     * the single knob to turn as datasets grow — nothing else needs to change.
     */
    public int getAiMaxExplainedCases() {
        return aiMaxExplainedCases;
    }

    /** Whether to spend one further LLM call on the Step 3.3 batch-level narrative. */
    public boolean isAiBatchSummaryEnabled() {
        return aiBatchSummaryEnabled;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Map<PaymentMethod, Double> mdrRates = new EnumMap<>(PaymentMethod.class);
        private double gstRate = 0.18;
        private double tdsRate = 0.01;
        private String tdsSection = "194-O";
        private long feeTolerancePaise = 5;
        private long amountTolerancePaise = 0;
        private int dateToleranceDays = 2;
        private int settlementWindowDays = 2;
        private double ambiguousPairConfidenceCap = 0.5;

        // --- Hop 2 additions (defaults: the settlement batch should reach the bank
        // within T+2 business days for the exact summed amount; the fuzzy fallback
        // looks ±3 business days; a credit up to 5 business days late is still a
        // PASS with a note. Hop 1 defaults are untouched) ---
        private int settlementWindowBusinessDays = 2;
        private long settlementTolerancePaise = 0;
        private int fuzzySettlementDateToleranceBusinessDays = 3;
        private int settlementSlightDelayBusinessDays = 5;
        private double hop2AmbiguousConfidenceCap = 0.5;
        private Set<String> settlementIdSentinels = Set.of(
                "PENDING_SETTLEMENT", "PENDING", "UNSETTLED", "NOT_SETTLED",
                "NONE", "NA", "N/A", "-");

        // --- Phase 3 additions (AI review on by default; it self-disables when no
        // API key is configured, so this default is safe in an offline demo) ---
        private boolean aiReviewEnabled = true;
        private int aiMaxExplainedCases = 10;
        private boolean aiBatchSummaryEnabled = true;

        public Builder mdrRates(Map<PaymentMethod, Double> mdrRates) {
            this.mdrRates = new EnumMap<>(mdrRates);
            return this;
        }

        public Builder gstRate(double gstRate) {
            this.gstRate = gstRate;
            return this;
        }

        public Builder tdsRate(double tdsRate) {
            this.tdsRate = tdsRate;
            return this;
        }

        public Builder tdsSection(String tdsSection) {
            this.tdsSection = tdsSection;
            return this;
        }

        public Builder feeTolerancePaise(long feeTolerancePaise) {
            this.feeTolerancePaise = feeTolerancePaise;
            return this;
        }

        public Builder amountTolerancePaise(long amountTolerancePaise) {
            this.amountTolerancePaise = amountTolerancePaise;
            return this;
        }

        public Builder dateToleranceDays(int dateToleranceDays) {
            this.dateToleranceDays = dateToleranceDays;
            return this;
        }

        public Builder settlementWindowDays(int settlementWindowDays) {
            this.settlementWindowDays = settlementWindowDays;
            return this;
        }

        public Builder ambiguousPairConfidenceCap(double cap) {
            this.ambiguousPairConfidenceCap = cap;
            return this;
        }

        public Builder settlementWindowBusinessDays(int settlementWindowBusinessDays) {
            this.settlementWindowBusinessDays = settlementWindowBusinessDays;
            return this;
        }

        public Builder settlementTolerancePaise(long settlementTolerancePaise) {
            this.settlementTolerancePaise = settlementTolerancePaise;
            return this;
        }

        public Builder fuzzySettlementDateToleranceBusinessDays(int days) {
            this.fuzzySettlementDateToleranceBusinessDays = days;
            return this;
        }

        public Builder settlementSlightDelayBusinessDays(int days) {
            this.settlementSlightDelayBusinessDays = days;
            return this;
        }

        public Builder hop2AmbiguousConfidenceCap(double cap) {
            this.hop2AmbiguousConfidenceCap = cap;
            return this;
        }

        /**
         * Normalises to trimmed uppercase on the way in, so the stored set and
         * {@link ReconConfig#isSettlementIdSentinel(String)} always agree regardless
         * of how a caller cased its tokens. A {@link LinkedHashSet} keeps the caller's
         * order for anything that prints the configuration.
         */
        public Builder settlementIdSentinels(Set<String> tokens) {
            Set<String> normalised = new LinkedHashSet<>();
            if (tokens != null) {
                for (String token : tokens) {
                    if (token != null && !token.isBlank()) {
                        normalised.add(token.trim().toUpperCase(Locale.ROOT));
                    }
                }
            }
            this.settlementIdSentinels = Collections.unmodifiableSet(normalised);
            return this;
        }

        public Builder aiReviewEnabled(boolean aiReviewEnabled) {
            this.aiReviewEnabled = aiReviewEnabled;
            return this;
        }

        /** Clamped at 0 — a negative cap would silently mean "explain everything". */
        public Builder aiMaxExplainedCases(int aiMaxExplainedCases) {
            this.aiMaxExplainedCases = Math.max(0, aiMaxExplainedCases);
            return this;
        }

        public Builder aiBatchSummaryEnabled(boolean aiBatchSummaryEnabled) {
            this.aiBatchSummaryEnabled = aiBatchSummaryEnabled;
            return this;
        }

        public ReconConfig build() {
            return new ReconConfig(this);
        }
    }
}
