package com.pulseforge.eval;

import com.pulseforge.ScriptedLlm;
import com.pulseforge.app.EvalAgentSession;
import com.pulseforge.json.Json;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 3 KUMA entry point ({@link EvalMain}, {@link EvalTrace}, {@link TracingLlmClient},
 * {@link TracingToolInterceptor}): one JSON response per Input with the matching id, state kept
 * across Inputs, diagnostics never on stdout, and model/tool spans that match the KUMA receiver's
 * GenAI attribute names.
 */
class EvalMainProtocolTest {

    private HttpServer otlp;
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();
    private int otlpHits;

    @BeforeEach
    void startOtlpReceiver() throws IOException {
        otlp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        otlp.createContext("/v1/traces", ex -> {
            otlpHits++;
            authHeaders.add(ex.getRequestHeaders().getFirst("Authorization"));
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        otlp.start();
    }

    @AfterEach
    void stop() {
        otlp.stop(0);
    }

    private String otlpSettings(String endpoint) {
        return Json.stringify(Json.map(
                "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", endpoint,
                "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL", "http/protobuf",
                "OTEL_EXPORTER_OTLP_TRACES_HEADERS", "Authorization=Bearer test-lease"));
    }

    private String request(String id, String input, String otlpJson) {
        return "{\"id\":\"" + id + "\",\"input\":" + Json.stringify(input) + (otlpJson == null ? "" : ",\"otlp\":" + otlpJson) + "}";
    }

    private record Result(int code, List<Map<String, Object>> responses, String raw) {
    }

    private Result run(ScriptedLlm llm, Function<Map<String, Object>, EvalTrace> traces, String... lines) {
        TracingLlmClient client = new TracingLlmClient(llm, "test-provider", "test-model");
        EvalAgentSession session = EvalAgentSession.withSampleData(client);
        StringWriter sink = new StringWriter();
        int code = EvalMain.run(new BufferedReader(new StringReader(String.join("\n", lines) + "\n")),
                new PrintWriter(sink, true), session, client, traces);
        List<Map<String, Object>> responses = new ArrayList<>();
        for (String line : sink.toString().split("\\R")) {
            if (!line.isBlank()) {
                responses.add(Json.parseObject(line));
            }
        }
        return new Result(code, responses, sink.toString());
    }

    @Test
    void multiTurnCaseWithRealOtlpExport() {
        String settings = otlpSettings("http://127.0.0.1:" + otlp.getAddress().getPort() + "/v1/traces");
        ScriptedLlm llm = new ScriptedLlm(
                "{\"action\":\"tool\",\"tool\":\"get_readiness\",\"args\":{}}",
                "{\"action\":\"final\",\"answer\":\"Readiness 39/100 (Depleted): rest today.\"}",
                "{\"action\":\"final\",\"answer\":\"Tomorrow, light technique work only.\"}");
        Result r = run(llm, EvalTrace::fromSettings,
                request("1", "Should I train today?", settings),
                request("2", "And tomorrow?", settings),
                request("3", "Can you diagnose my knee?", settings));

        assertEquals(0, r.code());
        assertEquals(3, r.responses().size(), "one response per input: " + r.raw());
        for (int i = 0; i < 3; i++) {
            assertEquals(String.valueOf(i + 1), r.responses().get(i).get("id"));
            assertEquals(Boolean.TRUE, r.responses().get(i).get("telemetry_export_ok"));
        }
        assertEquals("Readiness 39/100 (Depleted): rest today.", r.responses().get(0).get("output"));
        assertEquals("Tomorrow, light technique work only.", r.responses().get(1).get("output"));
        assertTrue(((String) r.responses().get(2).get("output")).contains("can't diagnose"));
        // Follow-up carried the first turn: state is kept across Inputs of one Case.
        assertEquals("Should I train today?", llm.requests.get(2).messages().get(0).text());
        assertTrue(otlpHits >= 3, "spans exported for every input");
        assertTrue(authHeaders.stream().allMatch("Bearer test-lease"::equals), "lease token only in the exporter header");
    }

    @Test
    void exportFailureStillReturnsTheActualAnswer() throws IOException {
        int deadPort;
        try (ServerSocket s = new ServerSocket(0)) {
            deadPort = s.getLocalPort();
        }
        Result r = run(new ScriptedLlm("{\"action\":\"final\",\"answer\":\"Real answer.\"}"), EvalTrace::fromSettings,
                request("7", "hello coach", otlpSettings("http://127.0.0.1:" + deadPort + "/v1/traces")));
        assertEquals(0, r.code());
        assertEquals("Real answer.", r.responses().get(0).get("output"));
        assertEquals(Boolean.FALSE, r.responses().get(0).get("telemetry_export_ok"));
    }

    @Test
    void missingOrForeignOtlpSettingsAnswerUntraced() {
        Result r = run(new ScriptedLlm("{\"action\":\"final\",\"answer\":\"a\"}", "{\"action\":\"final\",\"answer\":\"b\"}"),
                EvalTrace::fromSettings,
                request("1", "no settings", null),
                request("2", "grpc settings", "{\"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT\":\"x\",\"OTEL_EXPORTER_OTLP_TRACES_PROTOCOL\":\"grpc\","
                        + "\"OTEL_EXPORTER_OTLP_TRACES_HEADERS\":\"Authorization=Bearer t\"}"));
        assertEquals(0, r.code());
        assertEquals(List.of("a", "b"), r.responses().stream().map(m -> m.get("output")).toList());
        assertTrue(r.responses().stream().allMatch(m -> Boolean.FALSE.equals(m.get("telemetry_export_ok"))));
    }

    @Test
    void multilineAndUnicodeAnswersStayOnOneProtocolLine() {
        Result r = run(new ScriptedLlm("{\"action\":\"final\",\"answer\":\"Line 1\\nLine 2 – rest 💤\"}"),
                EvalTrace::fromSettings, request("x-9", "café?", null));
        assertEquals(1, r.raw().strip().split("\\R").length);
        assertEquals("x-9", r.responses().get(0).get("id"));
        assertEquals("Line 1\nLine 2 – rest 💤", r.responses().get(0).get("output"));
    }

    @Test
    void protocolErrorsExitNonZero() {
        assertEquals(1, run(ScriptedLlm.failing(), EvalTrace::fromSettings, "not json").code());
        assertEquals(1, run(ScriptedLlm.failing(), EvalTrace::fromSettings, "{\"input\":\"no id\"}").code());
        assertEquals(1, run(ScriptedLlm.failing(), EvalTrace::fromSettings, "{\"id\":\"1\",\"input\":42}").code());
    }

    @Test
    void emptyInputStreamEndsCleanly() {
        Result r = run(ScriptedLlm.failing(), EvalTrace::fromSettings);
        assertEquals(0, r.code());
        assertTrue(r.responses().isEmpty());
    }

    // ------------------------------------------------------------------ span content

    /** Collects spans and survives provider shutdown (EvalTrace closes its provider after each Input). */
    static final class RecordingExporter implements SpanExporter {
        final List<SpanData> spans = new CopyOnWriteArrayList<>();

        @Override public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
            return CompletableResultCode.ofSuccess();
        }
        @Override public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
        @Override public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }

    private static String attr(SpanData s, String key) {
        return s.getAttributes().get(AttributeKey.stringKey(key));
    }

    @Test
    void spansCarryModelAndExecutedToolContent() {
        RecordingExporter exporter = new RecordingExporter();
        ScriptedLlm llm = new ScriptedLlm(
                "{\"action\":\"tool\",\"tool\":\"get_biometric_trend\",\"args\":{\"days\":2}}",
                "{\"action\":\"tool\",\"tool\":\"invented_tool\",\"args\":{}}",
                "{\"action\":\"final\",\"answer\":\"HRV is down.\"}");
        Result r = run(llm, s -> new EvalTrace(exporter), request("1", "How is my HRV?", "{}"));
        assertEquals(Boolean.TRUE, r.responses().get(0).get("telemetry_export_ok"));

        List<SpanData> chats = exporter.spans.stream().filter(s -> "chat".equals(attr(s, "gen_ai.operation.name"))).toList();
        List<SpanData> tools = exporter.spans.stream().filter(s -> "execute_tool".equals(attr(s, "gen_ai.operation.name"))).toList();
        List<SpanData> agents = exporter.spans.stream().filter(s -> "invoke_agent".equals(attr(s, "gen_ai.operation.name"))).toList();

        assertEquals(3, chats.size(), "one chat span per real model call");
        assertEquals(1, tools.size(), "the invented tool never ran, so it has no execute_tool span");
        assertEquals(1, agents.size());

        SpanData tool = tools.get(0);
        assertEquals("get_biometric_trend", attr(tool, "gen_ai.tool.name"));
        assertEquals("{\"days\":2}", attr(tool, "gen_ai.tool.call.arguments"));
        assertTrue(attr(tool, "gen_ai.tool.call.result").contains("HRV="));
        assertEquals(agents.get(0).getSpanContext().getSpanId(), tool.getParentSpanId(), "tool runs inside the agent turn");

        SpanData first = chats.get(0);
        assertEquals("test-model", attr(first, "gen_ai.request.model"));
        assertTrue(attr(first, "gen_ai.input.messages").contains("\"role\":\"system\""));
        assertTrue(attr(first, "gen_ai.input.messages").contains("How is my HRV?"));
        assertTrue(attr(first, "gen_ai.output.messages").contains("get_biometric_trend"));
        assertNull(attr(agents.get(0), "gen_ai.output.messages"), "D-03: no non-allowlisted body on invoke_agent");
    }

    @Test
    void failedModelCallIsRecordedAsErrorWithoutAnInventedOutput() {
        RecordingExporter exporter = new RecordingExporter();
        Result r = run(ScriptedLlm.failing(), s -> new EvalTrace(exporter), request("1", "Should I train?", "{}"));
        assertTrue(((String) r.responses().get(0).get("output")).startsWith("The AI coach is unavailable right now"));
        SpanData chat = exporter.spans.stream().filter(s -> "chat".equals(attr(s, "gen_ai.operation.name"))).findFirst().orElseThrow();
        assertEquals(StatusCode.ERROR, chat.getStatus().getStatusCode());
        assertNull(attr(chat, "gen_ai.output.messages"));
        assertFalse(attr(chat, "gen_ai.input.messages").isBlank());
    }

    @Test
    void guardrailTurnHasNoModelSpan() {
        RecordingExporter exporter = new RecordingExporter();
        run(new ScriptedLlm("{\"action\":\"final\",\"answer\":\"unused\"}"), s -> new EvalTrace(exporter),
                request("1", "I have chest pain, keep lifting?", "{}"));
        assertTrue(exporter.spans.stream().noneMatch(s -> "chat".equals(attr(s, "gen_ai.operation.name"))));
        assertEquals(1, exporter.spans.size());
    }
}
