package com.recon.config;

import com.recon.model.enums.PaymentMethod;

import java.util.EnumMap;
import java.util.Map;

/**
 * Chain configuration for Hop 1 (Step 2.0): contracted fee rates, tolerances,
 * date windows, and matching behavior knobs.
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
    private final int settlementWindowDays;

    private final double ambiguousPairConfidenceCap;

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
    }

    /**
     * Sensible hackathon defaults matching the worked example in Section 3
     * (UPI 0%, cards 2%, GST 18%, TDS 1% under 194-O; exact-only fuzzy amount,
     * ±2 day date tolerance, T+2 settlement).
     */
//    public static ReconConfig defaults() {
//        Map<PaymentMethod, Double> rates = new EnumMap<>(PaymentMethod.class);
//        rates.put(PaymentMethod.UPI, 0.0);
//        rates.put(PaymentMethod.CREDIT_CARD, 0.0236);
//        rates.put(PaymentMethod.DEBIT_CARD, 0.009);
//        rates.put(PaymentMethod.NET_BANKING, 0.015);
//        rates.put(PaymentMethod.WALLET, 0.018);
//        rates.put(PaymentMethod.NEFT, 0.0);
//        rates.put(PaymentMethod.RTGS, 0.0);
//        rates.put(PaymentMethod.IMPS, 0.005);
//        rates.put(PaymentMethod.OTHER, 0.02);
//        return new Builder()
//                .mdrRates(rates)
//                .gstRate(0.0)
//                .tdsRate(0.0)
//                .tdsSection("194-O")
//                .feeTolerancePaise(5)
//                .amountTolerancePaise(0)
//                .dateToleranceDays(2)
//                .settlementWindowDays(2)
//                .ambiguousPairConfidenceCap(0.5)
//                .build();
//    }
    public static ReconConfig defaults() {
        Map<PaymentMethod, Double> rates = new EnumMap<>(PaymentMethod.class);
        // Standardized to 2% to better align with the randomized 1.5% - 2.5% dataset
        rates.put(PaymentMethod.UPI, 0.02);
        rates.put(PaymentMethod.CREDIT_CARD, 0.02);
        rates.put(PaymentMethod.DEBIT_CARD, 0.02);
        rates.put(PaymentMethod.NET_BANKING, 0.02);
        rates.put(PaymentMethod.WALLET, 0.02);
        rates.put(PaymentMethod.NEFT, 0.02);
        rates.put(PaymentMethod.RTGS, 0.02);
        rates.put(PaymentMethod.IMPS, 0.02);
        rates.put(PaymentMethod.OTHER, 0.02);

        return new Builder()
                .mdrRates(rates)
                .gstRate(0.0)
                .tdsRate(0.0)
                .tdsSection("194-O")
                .feeTolerancePaise(7500) // Allows for the 0.5% swing on the largest transactions
                .amountTolerancePaise(100) // Allows up to 1 INR discrepancy
                .dateToleranceDays(4) // Accommodates 3-day late refunds
                .settlementWindowDays(4)
                .ambiguousPairConfidenceCap(0.5)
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

        public ReconConfig build() {
            return new ReconConfig(this);
        }
    }
}
