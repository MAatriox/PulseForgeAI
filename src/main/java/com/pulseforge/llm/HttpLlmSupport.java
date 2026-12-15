package com.pulseforge.llm;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * Shared HTTP plumbing for REST-based LLM clients.
 * <p>
 * Stage 3 fix (defect D-01, found in the KUMA preflight): a single transient provider error
 * (Gemini "HTTP 503 - model is experiencing high demand") used to drop the coach straight into its
 * offline fallback. Transient failures (429, 500, 502, 503, 504 and connection errors) are now
 * retried up to {@link #MAX_RETRIES} times with a short backoff. Timeouts are NOT retried, because
 * the request already used its whole time budget and the evaluation runner allows 120 s per input.
 */
final class HttpLlmSupport {

    static final int MAX_RETRIES = 2;
    static final Set<Integer> TRANSIENT_STATUS = Set.of(429, 500, 502, 503, 504);
    private static final long[] BACKOFF_MS = {1_000, 3_000};

    /** Sleeps between attempts; replaced in tests. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final HttpClient http;
    private final Duration timeout;
    private final Sleeper sleeper;

    HttpLlmSupport(int timeoutSeconds) {
        this(timeoutSeconds, Thread::sleep);
    }

    HttpLlmSupport(int timeoutSeconds, Sleeper sleeper) {
        this.timeout = Duration.ofSeconds(Math.max(5, timeoutSeconds));
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.sleeper = sleeper;
    }

    String postJson(String url, String body, Map<String, String> headers) throws ModelInferenceException {
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        headers.forEach(rb::header);
        HttpRequest request = rb.build();
        for (int attempt = 0; ; attempt++) {
            boolean lastAttempt = attempt >= MAX_RETRIES;
            try {
                HttpResponse<String> resp = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = resp.statusCode();
                if (status / 100 == 2) {
                    return resp.body();
                }
                if (lastAttempt || !TRANSIENT_STATUS.contains(status)) {
                    throw new ModelInferenceException("LLM HTTP " + status + ": " + abbreviate(resp.body()));
                }
            } catch (HttpTimeoutException e) {
                throw new ModelInferenceException("LLM request timed out after " + timeout.toSeconds() + "s", e);
            } catch (IOException e) {
                if (lastAttempt) {
                    throw new ModelInferenceException("Network unavailable: " + e.getMessage(), e);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ModelInferenceException("LLM request interrupted", e);
            }
            backoff(attempt);
        }
    }

    private void backoff(int attempt) throws ModelInferenceException {
        try {
            sleeper.sleep(BACKOFF_MS[Math.min(attempt, BACKOFF_MS.length - 1)]);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelInferenceException("LLM request interrupted", e);
        }
    }

    static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        s = s.replaceAll("\\s+", " ");
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
