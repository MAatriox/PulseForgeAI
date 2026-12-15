package com.pulseforge.eval;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/**
 * Owns the Trace exporter for ONE Input of a persistent evaluation session.
 * <p>
 * Adapted from the KUMA course template's {@code EvalTrace}. Differences: PulseForge calls its
 * LLM through its own JDK {@code HttpClient} clients (Gemini / OpenAI-compatible), not the OpenAI
 * Java SDK, so there is no automatic instrumentation and no log-to-span message bridge. The model
 * and tool spans are recorded by {@link TracingLlmClient} and {@link TracingToolInterceptor}
 * around the actual calls. This class only builds the exporter from the per-Input settings and
 * verifies that export really happened.
 */
final class EvalTrace implements AutoCloseable {

    static final String SCOPE = "com.pulseforge.eval";

    private final CheckedExporter exporter;
    private final SdkTracerProvider provider;

    EvalTrace(SpanExporter delegate) {
        this.exporter = new CheckedExporter(delegate);
        this.provider = SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.create(Attributes.builder()
                        .put("service.name", "pulseforge-ai")
                        .put("service.version", "stage3")
                        .build())))
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
    }

    /** Builds the exporter from the {@code otlp} object of the current JSON-line request. */
    static EvalTrace fromSettings(Map<String, Object> settings) {
        if (settings == null) {
            throw new IllegalStateException("Request has no otlp settings");
        }
        String endpoint = text(settings, "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT");
        String protocol = text(settings, "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL");
        String headers = text(settings, "OTEL_EXPORTER_OTLP_TRACES_HEADERS");
        String prefix = "Authorization=";
        if (!"http/protobuf".equals(protocol) || !headers.startsWith(prefix + "Bearer ")) {
            throw new IllegalStateException("Expected the OTLP settings from the course runner");
        }
        SpanExporter delegate = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("Authorization", headers.substring(prefix.length()))   // token stays in the exporter
                .setTimeout(Duration.ofSeconds(3))
                .build();
        return new EvalTrace(delegate);
    }

    private static String text(Map<String, Object> settings, String key) {
        Object v = settings.get(key);
        if (!(v instanceof String s) || s.isBlank()) {
            throw new IllegalStateException("Missing " + key);
        }
        return s;
    }

    Tracer tracer() {
        return provider.get(SCOPE);
    }

    /** Throws unless at least one export happened and every export succeeded. */
    void requireDelivered() {
        boolean flushed = provider.forceFlush().join(4, TimeUnit.SECONDS).isSuccess();
        boolean delivered = !exporter.exports.isEmpty()
                && CompletableResultCode.ofAll(exporter.exports).join(4, TimeUnit.SECONDS).isSuccess();
        if (!flushed || !delivered) {
            throw new IllegalStateException("Trace export failed");
        }
    }

    @Override
    public void close() {
        provider.close();
    }

    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final Collection<CompletableResultCode> exports = new ConcurrentLinkedQueue<>();

        CheckedExporter(SpanExporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            CompletableResultCode result = delegate.export(spans);
            exports.add(result);
            return result;
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            return delegate.shutdown();
        }
    }
}
