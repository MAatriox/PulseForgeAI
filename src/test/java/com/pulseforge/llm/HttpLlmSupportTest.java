package com.pulseforge.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration test of {@link HttpLlmSupport} against a real local HTTP server.
 * Covers defect D-01 (found in the KUMA preflight): transient 5xx/429 errors are retried with backoff.
 */
class HttpLlmSupportTest {

    private HttpServer server;
    private final Deque<int[]> script = new ConcurrentLinkedDeque<>();   // {status}
    private final AtomicInteger hits = new AtomicInteger();
    private final List<Long> sleeps = new ArrayList<>();
    private String url;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            hits.incrementAndGet();
            int[] next = script.isEmpty() ? new int[]{200} : script.poll();
            byte[] body = (next[0] == 200
                    ? "{\"choices\":[{\"message\":{\"content\":\"hello\"}}]}"
                    : "{\"error\":{\"code\":" + next[0] + ",\"message\":\"high demand\"}}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(next[0], body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpLlmSupport support() {
        return new HttpLlmSupport(10, sleeps::add);
    }

    @Test
    void retriesTransient503ThenSucceeds() throws Exception {
        script.add(new int[]{503});
        script.add(new int[]{429});
        String body = support().postJson(url, "{}", Map.of());
        assertTrue(body.contains("hello"));
        assertEquals(3, hits.get());
        assertEquals(List.of(1_000L, 3_000L), sleeps, "backoff between attempts");
    }

    @Test
    void givesUpAfterMaxRetries() {
        for (int i = 0; i < 5; i++) {
            script.add(new int[]{503});
        }
        ModelInferenceException e = assertThrows(ModelInferenceException.class, () -> support().postJson(url, "{}", Map.of()));
        assertTrue(e.getMessage().startsWith("LLM HTTP 503"));
        assertEquals(HttpLlmSupport.MAX_RETRIES + 1, hits.get());
    }

    @Test
    void doesNotRetryPermanentErrors() {
        script.add(new int[]{400});
        ModelInferenceException e = assertThrows(ModelInferenceException.class, () -> support().postJson(url, "{}", Map.of()));
        assertTrue(e.getMessage().startsWith("LLM HTTP 400"));
        assertEquals(1, hits.get());
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void connectionRefusedIsRetriedThenReportedAsNetworkError() throws IOException {
        int deadPort;
        try (ServerSocket s = new ServerSocket(0)) {
            deadPort = s.getLocalPort();
        }
        ModelInferenceException e = assertThrows(ModelInferenceException.class,
                () -> support().postJson("http://127.0.0.1:" + deadPort + "/x", "{}", Map.of()));
        assertTrue(e.getMessage().startsWith("Network unavailable"));
        assertEquals(HttpLlmSupport.MAX_RETRIES, sleeps.size());
    }

    @Test
    void openAiClientEndToEndThroughTheRetry() throws Exception {
        script.add(new int[]{502});
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient("", "m",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", 10);
        // Real backoff (1 s) is used here; this proves the production constructor retries too.
        assertEquals("hello", client.generate(LlmRequest.builder().user("hi").build()));
        assertEquals(2, hits.get());
    }

    @Test
    void abbreviateCollapsesWhitespaceAndTruncates() {
        assertEquals("a b", HttpLlmSupport.abbreviate("a \n\t b"));
        assertEquals(303, HttpLlmSupport.abbreviate("x".repeat(400)).length());
        assertEquals("", HttpLlmSupport.abbreviate(null));
    }
}
