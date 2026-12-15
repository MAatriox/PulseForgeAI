package com.pulseforge.eval;

import com.pulseforge.app.EvalAgentSession;
import com.pulseforge.config.AppConfig;
import com.pulseforge.json.Json;
import com.pulseforge.json.JsonException;
import com.pulseforge.llm.LlmClientFactory;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Function;

/**
 * KUMA evaluation entry point: {@code java -jar my-agent.jar --eval-session}.
 * <p>
 * One process = one KUMA Case = one {@link EvalAgentSession} (same profile, biometrics and coach
 * memory for every Input). Protocol, one UTF-8 JSON object per line:
 * <pre>
 *   stdin : {"id":"1","input":"...","otlp":{OTEL_EXPORTER_OTLP_TRACES_ENDPOINT,...}}
 *   stdout: {"id":"1","output":"...","telemetry_export_ok":true|false}
 * </pre>
 * stdout carries only protocol lines; all diagnostics go to stderr. EOF ends the Case (exit 0).
 * A malformed request or an agent execution failure exits 1.
 */
public final class EvalMain {

    private EvalMain() {
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].equals("--eval-session")) {
            System.err.println("Usage: java -jar my-agent.jar --eval-session");
            System.exit(2);
        }
        AppConfig cfg = AppConfig.load();
        TracingLlmClient llm = new TracingLlmClient(LlmClientFactory.fromConfig(cfg), cfg.llmProvider(), cfg.llmModel());
        System.err.println("PulseForge eval session: model " + llm.describe()
                + (llm.isConfigured() ? "" : " - NOT CONFIGURED, coach will use its offline fallback"));
        int code;
        try (EvalAgentSession session = EvalAgentSession.withSampleData(llm)) {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
            code = run(in, out, session, llm, EvalTrace::fromSettings);
        } catch (RuntimeException e) {
            System.err.println("Evaluation session could not start: " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }

    /**
     * Processes requests until EOF.
     *
     * @return the process exit code: 0 after EOF, 1 on a protocol or agent failure
     */
    static int run(BufferedReader in, PrintWriter out, EvalAgentSession session, TracingLlmClient llm,
                   Function<Map<String, Object>, EvalTrace> traces) {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> request = Json.parseObject(line);
                String id = Json.str(request, "id", null);
                Object input = request.get("input");
                if (id == null || !(input instanceof String question)) {
                    System.err.println("Request needs a string id and a string input.");
                    return 1;
                }
                Response response = answer(question, Json.obj(request, "otlp"), session, llm, traces);
                out.println(Json.stringify(Json.map(
                        "id", id, "output", response.output(), "telemetry_export_ok", response.exported())));
                if (out.checkError()) {
                    System.err.println("Response pipe closed.");
                    return 1;
                }
            }
            return 0;
        } catch (JsonException e) {
            System.err.println("Request line is not valid JSON: " + e.getMessage());
            return 1;
        } catch (IOException e) {
            System.err.println("Could not read the next request: " + e.getMessage());
            return 1;
        } catch (RuntimeException e) {
            System.err.println("Agent execution failed: " + e);
            return 1;
        }
    }

    record Response(String output, boolean exported) {
    }

    /** Answers one Input inside its own trace; the real answer is returned even if export fails. */
    static Response answer(String question, Map<String, Object> otlp, EvalAgentSession session,
                           TracingLlmClient llm, Function<Map<String, Object>, EvalTrace> traces) {
        EvalTrace trace;
        try {
            trace = traces.apply(otlp);
        } catch (RuntimeException e) {
            System.err.println("Trace export unavailable for this Input (" + e.getMessage() + "); answering untraced.");
            return new Response(session.answer(question), false);
        }
        try (trace) {
            String output;
            Span agentSpan = trace.tracer().spanBuilder("invoke_agent pulseforge-coach").startSpan();
            agentSpan.setAttribute("gen_ai.operation.name", "invoke_agent");
            try (Scope ignored = agentSpan.makeCurrent()) {
                llm.attach(trace);
                session.setToolInterceptor(new TracingToolInterceptor(trace));
                output = session.answer(question);
                // The answer itself is the submitted output; KUMA does not retain message bodies on
                // invoke_agent spans (it reported them as trace_attribute_not_allowlisted), so none is set.
                agentSpan.setStatus(StatusCode.OK);
            } catch (RuntimeException e) {
                agentSpan.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
                throw e;
            } finally {
                agentSpan.end();
                llm.attach(null);
                session.setToolInterceptor(null);
            }
            boolean exported = false;
            try {
                trace.requireDelivered();
                exported = true;
            } catch (RuntimeException exportError) {
                System.err.println("Trace export incomplete; returning the actual answer.");
            }
            return new Response(output, exported);
        }
    }
}
