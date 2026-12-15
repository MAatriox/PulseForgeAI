package com.pulseforge.eval;

import com.pulseforge.json.Json;
import com.pulseforge.llm.LLMClient;
import com.pulseforge.llm.LlmRequest;
import com.pulseforge.llm.ModelInferenceException;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Decorator around the real {@link LLMClient}: records one GenAI {@code chat} span per actual
 * model call, carrying the exact messages sent ({@code gen_ai.input.messages}) and the exact text
 * received ({@code gen_ai.output.messages}).
 * <p>
 * This is the "missing-model supplement" the KUMA guide asks for when a project uses its own JDK
 * HttpClient instead of an automatically instrumented SDK. It records only what actually happened:
 * a failed call gets ERROR status and no output body (never an invented one). Image bytes are
 * replaced by a short placeholder, and no request headers (API keys) are ever recorded.
 */
final class TracingLlmClient implements LLMClient {

    private final LLMClient delegate;
    private final String provider;
    private final String model;
    private volatile EvalTrace trace;

    TracingLlmClient(LLMClient delegate, String provider, String model) {
        this.delegate = delegate;
        this.provider = provider;
        this.model = model;
    }

    /** Routes the following calls to the current Input's exporter (null = untraced). */
    void attach(EvalTrace current) {
        this.trace = current;
    }

    @Override
    public String generate(LlmRequest request) throws ModelInferenceException {
        EvalTrace current = trace;
        if (current == null) {
            return delegate.generate(request);
        }
        Span span = current.tracer().spanBuilder("chat " + model).setSpanKind(SpanKind.CLIENT).startSpan();
        span.setAttribute("gen_ai.operation.name", "chat");
        span.setAttribute("gen_ai.provider.name", provider);
        span.setAttribute("gen_ai.system", provider);
        span.setAttribute("gen_ai.request.model", model);
        span.setAttribute("gen_ai.input.messages", inputMessages(request));
        try (Scope ignored = span.makeCurrent()) {
            String output = delegate.generate(request);
            span.setAttribute("gen_ai.output.messages",
                    Json.stringify(List.of(Json.map("role", "assistant", "content", output))));
            span.setStatus(StatusCode.OK);
            return output;
        } catch (ModelInferenceException | RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    static String inputMessages(LlmRequest request) {
        List<Object> messages = new ArrayList<>();
        if (request.systemPrompt() != null && !request.systemPrompt().isBlank()) {
            messages.add(Json.map("role", "system", "content", request.systemPrompt()));
        }
        for (LlmRequest.Message m : request.messages()) {
            String role = m.role() == LlmRequest.Role.USER ? "user" : "assistant";
            String content = m.text();
            if (m.hasImage()) {
                content = content + "\n[image attachment omitted from trace: " + m.imageMimeType() + ", "
                        + m.imageBytes().length + " bytes]";
            }
            Map<String, Object> msg = Json.map("role", role, "content", content);
            messages.add(msg);
        }
        return Json.stringify(messages);
    }

    @Override
    public String describe() {
        return delegate.describe();
    }

    @Override
    public boolean isConfigured() {
        return delegate.isConfigured();
    }
}
