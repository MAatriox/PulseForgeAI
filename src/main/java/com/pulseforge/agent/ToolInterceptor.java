package com.pulseforge.agent;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Optional hook around every coach tool execution (Stage 3). The default implementation just
 * runs the tool. The evaluation entry point installs an interceptor that records each executed
 * tool's name, arguments and result as trace evidence, without the agent core depending on any
 * telemetry library.
 */
@FunctionalInterface
public interface ToolInterceptor {

    ToolInterceptor DIRECT = (tool, args, execution) -> execution.get();

    /**
     * @param tool      the tool about to run
     * @param args      the arguments the model supplied (already defaulted to an empty map)
     * @param execution runs the tool and returns its observation; must be called at most once
     * @return the observation passed back to the model
     */
    String intercept(AgentTool tool, Map<String, Object> args, Supplier<String> execution);
}
