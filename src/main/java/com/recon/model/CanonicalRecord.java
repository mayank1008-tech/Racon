package com.recon.model;

import com.recon.model.enums.PaymentMethod;
import com.recon.model.enums.PreMatchFlag;
import com.recon.model.enums.TransactionStatus;
import com.recon.model.enums.TransactionType;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The single canonical row model that every source row is normalized into
 * (Step 1.3).
 *
 * <p>Design rules honored here:
 * <ul>
 *   <li><b>Null means absent</b> — every nullable field starts null and is only
 *       set when the source genuinely provides it. Nothing is fabricated.</li>
 *   <li><b>Amounts in integer paise</b> — all monetary fields are {@code Long}
 *       paise (₹1 = 100 paise). No double/BigDecimal.</li>
 *   <li><b>Identity equality</b> — {@code equals}/{@code hashCode} are the JVM
 *       identity defaults on purpose. Each parsed row is a distinct object and
 *       the matching sets ({@code assignedLedgerRecords},
 *       {@code claimedGatewayRecords}) rely on identity, not value equality
 *       (two different rows may share the same amount/date).</li>
 * </ul>
 */
public class CanonicalRecord {

    // --- Traceability ---
    private String sourceName;
    private int sourceRowNumber;

    // --- Identifiers (all nullable) ---
    private String orderId;
    private String paymentId;
    private String settlementId;
    private String utr;

    // --- Amounts (all nullable, integer paise) ---
    private Long grossAmount;
    private Long netAmount;
    private Long mdrFee;
    private Long gstOnMdr;
    private Long tdsDeducted;
    private Long adjustmentAmount;

    // --- Metadata ---
    private String currency = "INR";
    private LocalDate transactionDate;
    private LocalDate settlementDate; // nullable
    private TransactionStatus status;
    private PaymentMethod paymentMethod; // nullable
    private String description; // raw text preserved
    private String originalAmountRaw; // raw string before conversion

    // --- Refund linking ---
    private String referencePaymentId; // nullable — for refunds, points to parent
    private TransactionType transactionType;

    // --- Pre-match flags (populated by Step 1.4) ---
    private final List<PreMatchFlag> preMatchFlags = new ArrayList<>();

    public CanonicalRecord() {
    }

    // --- Traceability ---
    public String getSourceName() {
        return sourceName;
    }

    public void setSourceName(String sourceName) {
        this.sourceName = sourceName;
    }

    public int getSourceRowNumber() {
        return sourceRowNumber;
    }

    public void setSourceRowNumber(int sourceRowNumber) {
        this.sourceRowNumber = sourceRowNumber;
    }

    // --- Identifiers ---
    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getPaymentId() {
        return paymentId;
    }

    public void setPaymentId(String paymentId) {
        this.paymentId = paymentId;
    }

    public String getSettlementId() {
        return settlementId;
    }

    public void setSettlementId(String settlementId) {
        this.settlementId = settlementId;
    }

    public String getUtr() {
        return utr;
    }

    public void setUtr(String utr) {
        this.utr = utr;
    }

    // --- Amounts ---
    public Long getGrossAmount() {
        return grossAmount;
    }

    public void setGrossAmount(Long grossAmount) {
        this.grossAmount = grossAmount;
    }

    public Long getNetAmount() {
        return netAmount;
    }

    public void setNetAmount(Long netAmount) {
        this.netAmount = netAmount;
    }

    public Long getMdrFee() {
        return mdrFee;
    }

    public void setMdrFee(Long mdrFee) {
        this.mdrFee = mdrFee;
    }

    public Long getGstOnMdr() {
        return gstOnMdr;
    }

    public void setGstOnMdr(Long gstOnMdr) {
        this.gstOnMdr = gstOnMdr;
    }

    public Long getTdsDeducted() {
        return tdsDeducted;
    }

    public void setTdsDeducted(Long tdsDeducted) {
        this.tdsDeducted = tdsDeducted;
    }

    public Long getAdjustmentAmount() {
        return adjustmentAmount;
    }

    public void setAdjustmentAmount(Long adjustmentAmount) {
        this.adjustmentAmount = adjustmentAmount;
    }

    // --- Metadata ---
    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public LocalDate getTransactionDate() {
        return transactionDate;
    }

    public void setTransactionDate(LocalDate transactionDate) {
        this.transactionDate = transactionDate;
    }

    public LocalDate getSettlementDate() {
        return settlementDate;
    }

    public void setSettlementDate(LocalDate settlementDate) {
        this.settlementDate = settlementDate;
    }

    public TransactionStatus getStatus() {
        return status;
    }

    public void setStatus(TransactionStatus status) {
        this.status = status;
    }

    public PaymentMethod getPaymentMethod() {
        return paymentMethod;
    }

    public void setPaymentMethod(PaymentMethod paymentMethod) {
        this.paymentMethod = paymentMethod;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getOriginalAmountRaw() {
        return originalAmountRaw;
    }

    public void setOriginalAmountRaw(String originalAmountRaw) {
        this.originalAmountRaw = originalAmountRaw;
    }

    // --- Refund linking ---
    public String getReferencePaymentId() {
        return referencePaymentId;
    }

    public void setReferencePaymentId(String referencePaymentId) {
        this.referencePaymentId = referencePaymentId;
    }

    public TransactionType getTransactionType() {
        return transactionType;
    }

    public void setTransactionType(TransactionType transactionType) {
        this.transactionType = transactionType;
    }

    // --- Pre-match flags ---
    public List<PreMatchFlag> getPreMatchFlags() {
        return preMatchFlags;
    }

    public void addPreMatchFlag(PreMatchFlag flag) {
        if (!preMatchFlags.contains(flag)) {
            preMatchFlags.add(flag);
        }
    }

    /**
     * Compact, human-readable identity for logging. Never used for equality.
     */
    @Override
    public String toString() {
        return "CanonicalRecord{" +
                "src=" + sourceName +
                "#" + sourceRowNumber +
                ", orderId=" + orderId +
                ", paymentId=" + paymentId +
                ", type=" + transactionType +
                ", status=" + status +
                ", gross=" + grossAmount +
                ", date=" + transactionDate +
                '}';
    }
}
