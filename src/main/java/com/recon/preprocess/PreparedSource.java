package com.recon.preprocess;

import com.recon.model.RefundLinkage;
import com.recon.model.SourcePool;

/**
 * The fully-prepared, ready-to-match form of one source: its indexed
 * {@link SourcePool}, the {@link RefundLinkage} (Step 1.6), and the
 * {@link PreMatchReport} (Step 1.4). Produced by {@link PreprocessService}.
 */
public class PreparedSource {

    private final SourcePool pool;
    private final RefundLinkage refundLinkage;
    private final PreMatchReport preMatchReport;

    public PreparedSource(SourcePool pool, RefundLinkage refundLinkage, PreMatchReport preMatchReport) {
        this.pool = pool;
        this.refundLinkage = refundLinkage;
        this.preMatchReport = preMatchReport;
    }

    public SourcePool getPool() {
        return pool;
    }

    public RefundLinkage getRefundLinkage() {
        return refundLinkage;
    }

    public PreMatchReport getPreMatchReport() {
        return preMatchReport;
    }
}
