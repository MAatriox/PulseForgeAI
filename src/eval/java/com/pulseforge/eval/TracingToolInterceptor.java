package com.pulseforge.eval;

import com.pulseforge.agent.AgentTool;
import com.pulseforge.agent.ToolInterceptor;
import com.pulseforge.json.Json;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Records one GenAI {@code execute_tool} span around each coach tool that ACTUALLY runs, with the
 * executed arguments and the observation returned to the model. Unknown tool names requested by the
 * model never reach this interceptor, so no execution is ever claimed for them.
 */
final class TracingToolInterceptor implements ToolInterceptor {

    static final String ERROR_PREFIX = "ERROR running ";

    private final EvalTrace trace;

    TracingToolInterceptor(EvalTrace trace) {
        this.trace = trace;
    }

    @Override
    public String intercept(AgentTool tool, Map<String, Object> args, Supplier<String> execution) {
        Span span = trace.tracer().spanBuilder("execute_tool " + tool.name()).setSpanKind(SpanKind.INTERNAL).startSpan();
        span.setAttribute("gen_ai.operation.name", "execute_tool");
        span.setAttribute("gen_ai.tool.name", tool.name());
        span.setAttribute("gen_ai.tool.type", "function");
        span.setAttribute("gen_ai.tool.call.arguments", Json.stringify(args));
        try (Scope ignored = span.makeCurrent()) {
            String result = execution.get();
            span.setAttribute("gen_ai.tool.call.result", result);
            // AgentBridge converts tool exceptions into an "ERROR running ..." observation.
            if (result != null && result.startsWith(ERROR_PREFIX)) {
                span.setStatus(StatusCode.ERROR, "tool_error");
            } else {
                span.setStatus(StatusCode.OK);
            }
            return result;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }
}
