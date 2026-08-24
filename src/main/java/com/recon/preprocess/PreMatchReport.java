package com.recon.preprocess;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Summary produced by {@link PreMatchValidator} for one source (Step 1.4).
 * Captures the key-coverage counts (Check 4) and the amount-frequency
 * distribution size (Check 5) so the developer can see which matching
 * strategies are viable, plus counts of each flag raised.
 */
public class PreMatchReport {

    private final String sourceName;
    private final int totalRecords;

    private int orderIdCount;
    private int paymentIdCount;
    private int settlementIdCount;
    private int utrCount;

    private int duplicateFlagged;
    private int signAnomalies;
    private int dateAnomalies;

    private final Map<Long, Integer> amountFrequencyMap = new LinkedHashMap<>();

    public PreMatchReport(String sourceName, int totalRecords) {
        this.sourceName = sourceName;
        this.totalRecords = totalRecords;
    }

    public String getSourceName() {
        return sourceName;
    }

    public int getTotalRecords() {
        return totalRecords;
    }

    public int getOrderIdCount() {
        return orderIdCount;
    }

    public void setOrderIdCount(int orderIdCount) {
        this.orderIdCount = orderIdCount;
    }

    public int getPaymentIdCount() {
        return paymentIdCount;
    }

    public void setPaymentIdCount(int paymentIdCount) {
        this.paymentIdCount = paymentIdCount;
    }

    public int getSettlementIdCount() {
        return settlementIdCount;
    }

    public void setSettlementIdCount(int settlementIdCount) {
        this.settlementIdCount = settlementIdCount;
    }

    public int getUtrCount() {
        return utrCount;
    }

    public void setUtrCount(int utrCount) {
        this.utrCount = utrCount;
    }

    public int getDuplicateFlagged() {
        return duplicateFlagged;
    }

    public void setDuplicateFlagged(int duplicateFlagged) {
        this.duplicateFlagged = duplicateFlagged;
    }

    public int getSignAnomalies() {
        return signAnomalies;
    }

    public void setSignAnomalies(int signAnomalies) {
        this.signAnomalies = signAnomalies;
    }

    public int getDateAnomalies() {
        return dateAnomalies;
    }

    public void setDateAnomalies(int dateAnomalies) {
        this.dateAnomalies = dateAnomalies;
    }

    public Map<Long, Integer> getAmountFrequencyMap() {
        return amountFrequencyMap;
    }
}
