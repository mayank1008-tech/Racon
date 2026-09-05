package com.recon.ai.model;

/**
 * Why a case does or does not carry an AI explanation.
 */
public enum AiReviewStatus {

    /**
     * Outside the top-N financial-impact window, so no call was made. The case still
     * carries its full deterministic verdict, exceptions, evidence and impact.
     */
    NOT_REQUESTED,

    /** The model answered and the answer parsed. */
    GENERATED,

    /** The AI layer never ran — disabled by config, or no API key configured. */
    UNAVAILABLE,

    /** A call was made and did not yield a usable answer (network, HTTP, or bad JSON). */
    FAILED
}
