package com.recon.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.recon.ingest.LlmSchemaMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * -------------------THIS ENTIRE CODE IS GENERATED AND OVERENGINEERED BY CLAUDE. SO DON'T TAKE IT SERIOUSLY.-------------------
 */
@Component
public class GeminiLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiLlmClient.class);

    /** Alternate environment variable name, matching Google's own documentation. */
    public static final String ALT_API_KEY_ENV = "GEMINI_API_KEY";

    /** The committed placeholder; present but meaningless, so treated as absent. */
    private static final String KEY_PLACEHOLDER = "YOUR_API_KEY_HERE";

    /** Transient HTTP statuses worth a second attempt. Anything else is final. */
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 500, 502, 503, 504);

    private static final int HTTP_TOO_MANY_REQUESTS = 429;

    private static final long RETRY_BACKOFF_MILLIS = 1_500L;

    private static final long QUOTA_BACKOFF_MILLIS = 20_000L;

    private static final int QUOTA_RETRY_BUDGET = 1;

    /** Ceiling on any server-suggested delay, so a bad hint cannot stall the run. */
    private static final long MAX_BACKOFF_MILLIS = 60_000L;

    /**
     * Matches the {@code "Please retry in 51.48378079s."} sentence Gemini appends to a 429
     * message. See {@link #retryDelayFromBody} for why the message is read at all.
     */
    private static final Pattern RETRY_IN_SECONDS =
            Pattern.compile("retry in ([0-9]+(?:\\.[0-9]+)?)s", Pattern.CASE_INSENSITIVE);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;

    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final Duration requestTimeout;
    private final int maxRetries;

    public GeminiLlmClient(
            @Value("${recon.llm.api-key:}") String apiKeyProperty,
            @Value("${recon.llm.model:gemini-3.1-flash-lite}") String model,
            @Value("${recon.llm.base-url:https://generativelanguage.googleapis.com/v1beta/interactions}")
            String baseUrl,
            @Value("${recon.llm.timeout-seconds:60}") int timeoutSeconds,
            @Value("${recon.llm.max-retries:2}") int maxRetries) {
        this.apiKey = resolveApiKey(apiKeyProperty);
        this.model = model;
        this.baseUrl = baseUrl;
        this.requestTimeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        this.maxRetries = Math.max(0, maxRetries);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                // Cross-host redirects would send the API key header somewhere it was not
                // meant to go, so redirects are not followed.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Environment first, property last. The environment is where a secret belongs; the
     * property exists so a deployment that injects config centrally still works, and its
     * committed value is a placeholder rather than a key.
     */
    private static String resolveApiKey(String apiKeyProperty) {
        String fromEnv = System.getenv(LlmSchemaMapper.API_KEY_ENV);
        if (isUsable(fromEnv)) {
            return fromEnv;
        }
        String fromAltEnv = System.getenv(ALT_API_KEY_ENV);
        if (isUsable(fromAltEnv)) {
            return fromAltEnv;
        }
        return apiKeyProperty;
    }

    private static boolean isUsable(String key) {
        return key != null && !key.isBlank() && !KEY_PLACEHOLDER.equals(key.trim());
    }

    @Override
    public boolean isConfigured() {
        return isUsable(apiKey);
    }

    @Override
    public String getModelName() {
        return model;
    }

    @Override
    public String completeJson(String prompt, ObjectNode responseSchema) {
        if (!isConfigured()) {
            // Not a warning: running without a key is a supported mode, and the caller
            // reports the skip once rather than per call.
            log.debug("Gemini not configured ({} unset); returning no completion",
                    LlmSchemaMapper.API_KEY_ENV);
            return null;
        }
        // First attempt sends response_format as an object, matching the structured-output
        // documentation's working example. If the endpoint rejects that field we retry once
        // with it wrapped in an array, which is what the migration guide describes — the two
        // pages disagree, so the client tries both instead of assuming.
        String text = attempt(prompt, responseSchema, false);
        if (text == null && lastRejectedResponseFormat) {
            log.info("Endpoint rejected response_format as an object; retrying as an array");
            text = attempt(prompt, responseSchema, true);
        }
        return text;
    }

    /** Set by {@link #attempt} when a 400 names {@code response_format}. */
    private boolean lastRejectedResponseFormat;

    private String attempt(String prompt, ObjectNode responseSchema, boolean schemaAsArray) {
        lastRejectedResponseFormat = false;
        String body = buildRequestBody(prompt, responseSchema, schemaAsArray);
        int totalAttempts = maxRetries + 1;
        // Quota rejections get one retry, not maxRetries. See QUOTA_RETRY_BUDGET.
        int quotaRetriesLeft = QUOTA_RETRY_BUDGET;

        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            // The wait is decided where the failure is seen, so it can depend on why the
            // attempt failed — a quota rejection and a 500 need very different waits.
            long backoffMillis;
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl))
                        .header("x-goog-api-key", apiKey)
                        .header("Content-Type", "application/json")
                        .timeout(requestTimeout)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();

                long startedAt = System.nanoTime();
                HttpResponse<String> response =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                long millis = (System.nanoTime() - startedAt) / 1_000_000L;
                int status = response.statusCode();

                // Endpoint, status, latency and size only — never the key, never the body,
                // because the body carries payment data and the header carries the secret.
                log.info("Gemini {} -> HTTP {} in {} ms ({} bytes)",
                        baseUrl, status, millis,
                        response.body() == null ? 0 : response.body().length());

                if (status >= 200 && status < 300) {
                    return extractFirstText(response.body());
                }
                if (status == 400 && mentionsResponseFormat(response.body())) {
                    lastRejectedResponseFormat = true;
                    return null;
                }
                if (!RETRYABLE_STATUSES.contains(status)) {
                    log.warn("Gemini returned HTTP {} — giving up on this call", status);
                    return null;
                }
                if (status == HTTP_TOO_MANY_REQUESTS && quotaRetriesLeft <= 0) {
                    // Deliberately not retried again: on a free-tier key the quota is shared
                    // across the whole run, so a further attempt spends budget the remaining
                    // cases need. Reporting this case unexplained is the cheaper failure.
                    log.warn("Gemini quota exhausted (HTTP {}); abandoning this call so the "
                            + "remaining cases keep their share of the quota", status);
                    return null;
                }
                if (attempt == totalAttempts) {
                    log.warn("Gemini returned HTTP {} on the final attempt ({}/{})",
                            status, attempt, totalAttempts);
                    return null;
                }
                if (status == HTTP_TOO_MANY_REQUESTS) {
                    quotaRetriesLeft--;
                }
                backoffMillis = backoffFor(status, response.body(), attempt);
                log.warn("Gemini returned HTTP {} (attempt {}/{}); retrying in {} ms",
                        status, attempt, totalAttempts, backoffMillis);
            } catch (IOException e) {
                if (attempt == totalAttempts) {
                    log.warn("Gemini call failed on the final attempt ({}/{}): {}",
                            attempt, totalAttempts, describe(e));
                    return null;
                }
                backoffMillis = RETRY_BACKOFF_MILLIS * attempt;
                log.warn("Gemini call failed (attempt {}/{}): {}; retrying in {} ms",
                        attempt, totalAttempts, describe(e), backoffMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("Gemini call interrupted; abandoning AI review for this case");
                return null;
            }

            if (!sleepFor(backoffMillis)) {
                return null;
            }
        }
        return null;
    }

    /**
     * How long to wait before retrying.
     */
    private long backoffFor(int status, String responseBody, int attempt) {
        if (status != HTTP_TOO_MANY_REQUESTS) {
            return RETRY_BACKOFF_MILLIS * attempt;
        }
        Long suggested = retryDelayFromBody(responseBody);
        if (suggested != null) {
            return Math.min(suggested, MAX_BACKOFF_MILLIS);
        }
        return Math.min(QUOTA_BACKOFF_MILLIS * attempt, MAX_BACKOFF_MILLIS);
    }

    private Long retryDelayFromBody(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode error = objectMapper.readTree(responseBody).path("error");
            for (JsonNode detail : error.path("details")) {
                String type = detail.path("@type").asText("");
                if (!type.contains("RetryInfo")) {
                    continue;
                }
                Long fromDetail = parseSecondsSuffix(detail.path("retryDelay").asText(""));
                if (fromDetail != null) {
                    return fromDetail;
                }
            }
            return retryDelayFromMessage(error.path("message").asText(""));
        } catch (IOException e) {
            // A missing or malformed hint is not a problem; the constant backoff applies.
            return null;
        }
    }

    private Long retryDelayFromMessage(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        Matcher matcher = RETRY_IN_SECONDS.matcher(message);
        return matcher.find() ? parseSecondsSuffix(matcher.group(1) + "s") : null;
    }

    /** {@code "39s"} or {@code "51.48378079s"} to millis; null if it is neither. */
    private Long parseSecondsSuffix(String value) {
        if (value == null || !value.endsWith("s") || value.length() < 2) {
            return null;
        }
        try {
            return (long) (Double.parseDouble(value.substring(0, value.length() - 1)) * 1_000);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** @return false when the wait was interrupted, meaning the caller should stop */
    private boolean sleepFor(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * A failure description that is never just "null". {@code ConnectException} and several
     * other transport failures carry no message, and a WARN line reading {@code failed: null}
     * tells an operator nothing about whether the endpoint is wrong, unreachable or refusing.
     */
    private String describe(Exception e) {
        String message = e.getMessage();
        return (message == null || message.isBlank())
                ? e.getClass().getSimpleName()
                : e.getClass().getSimpleName() + ": " + message;
    }

    private boolean mentionsResponseFormat(String body) {
        return body != null && body.contains("response_format");
    }

    /**
     * The Interactions API request body. {@code store} is explicitly false: this payload
     * describes real payment records, and the Interactions API retains interactions
     * server-side by default. Opting out is the only responsible default here.
     */
    private String buildRequestBody(String prompt, ObjectNode responseSchema, boolean schemaAsArray) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);
        root.put("input", prompt);
        root.put("store", false);

        ObjectNode responseFormat = objectMapper.createObjectNode();
        responseFormat.put("type", "text");
        responseFormat.put("mime_type", "application/json");
        if (responseSchema != null) {
            responseFormat.set("schema", responseSchema);
        }
        if (schemaAsArray) {
            root.set("response_format", objectMapper.createArrayNode().add(responseFormat));
        } else {
            root.set("response_format", responseFormat);
        }
        return root.toString();
    }

    String extractFirstText(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);

            String direct = textOf(root.path("output_text"));
            if (direct != null) {
                return stripCodeFence(direct);
            }
            String fromSteps = firstTextIn(root.path("steps"), "content");
            if (fromSteps != null) {
                return stripCodeFence(fromSteps);
            }
            for (JsonNode candidate : root.path("candidates")) {
                String fromParts = firstTextIn(candidate.path("content"), "parts");
                if (fromParts != null) {
                    return stripCodeFence(fromParts);
                }
                String flat = firstTextIn(candidate, "parts");
                if (flat != null) {
                    return stripCodeFence(flat);
                }
            }
            log.warn("Gemini response carried no recognisable text block");
            return null;
        } catch (IOException e) {
            log.warn("Gemini response was not valid JSON: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Walk {@code container} (an array or a single object), descend into each element's
     * {@code arrayField}, and return the first non-blank {@code text} value found.
     */
    private String firstTextIn(JsonNode container, String arrayField) {
        if (container == null || container.isMissingNode()) {
            return null;
        }
        Iterable<JsonNode> elements = container.isArray() ? container : Set.of(container);
        for (JsonNode element : elements) {
            for (JsonNode item : element.path(arrayField)) {
                String text = textOf(item.path("text"));
                if (text != null) {
                    return text;
                }
            }
        }
        return null;
    }

    private String textOf(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    private String stripCodeFence(String text) {
        String trimmed = text.trim();
        if (!trimmed.startsWith("```")) {
            return trimmed;
        }
        int firstNewline = trimmed.indexOf('\n');
        if (firstNewline < 0) {
            return trimmed;
        }
        String withoutOpening = trimmed.substring(firstNewline + 1);
        int closing = withoutOpening.lastIndexOf("```");
        return (closing < 0 ? withoutOpening : withoutOpening.substring(0, closing)).trim();
    }
}
