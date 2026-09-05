package com.recon.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;

public interface LlmClient {

    boolean isConfigured();

    String getModelName();

    /**
     * Ask the model for a JSON object conforming to {@code responseSchema}.
     */
    String completeJson(String prompt, ObjectNode responseSchema);
}
