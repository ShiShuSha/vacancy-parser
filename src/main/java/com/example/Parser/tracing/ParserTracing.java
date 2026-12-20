package com.example.Parser.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Создаёт спаны OpenTelemetry для этапов парсинга и чтения вакансий.
 *
 * <p>Micrometer Tracing выступает фасадом, а мост
 * {@code micrometer-tracing-bridge-otel} превращает спаны в OpenTelemetry
 * и отправляет их через OTLP HTTP в Jaeger. Каждый спан становится дочерним
 * к текущему спану (HTTP-запросу или родительскому этапу), а
 * {@link Tracer.SpanInScope} на время работы этапа помещает traceId/spanId
 * в MDC для корреляции логов.</p>
 */
@Component
public class ParserTracing {

    private final Tracer tracer;

    public ParserTracing(Tracer tracer) {
        this.tracer = tracer;
    }

    /**
     * Открывает спан и делает его текущим до вызова {@link SpanScope#close()}.
     */
    public SpanScope startSpan(String name) {
        Span span = tracer.nextSpan().name(name).start();
        Tracer.SpanInScope scope = tracer.withSpan(span);
        return new SpanScope(span, scope);
    }

    public String currentTraceId() {
        return traceIdOf(tracer.currentSpan());
    }

    public String currentSpanId() {
        return spanIdOf(tracer.currentSpan());
    }

    private static String traceIdOf(Span span) {
        if (span == null || span.isNoop()) {
            return "";
        }

        TraceContext context = span.context();
        return context == null || context.traceId() == null ? "" : context.traceId();
    }

    private static String spanIdOf(Span span) {
        if (span == null || span.isNoop()) {
            return "";
        }

        TraceContext context = span.context();
        return context == null || context.spanId() == null ? "" : context.spanId();
    }

    /**
     * Спан этапа: автоматически закрывает scope и завершает спан.
     * Теги и ошибки добавляются до вызова {@code close()}.
     */
    public static final class SpanScope implements AutoCloseable {

        private final Span span;
        private final Tracer.SpanInScope scope;
        private final long startedAtNanos;
        private boolean closed;

        private SpanScope(Span span, Tracer.SpanInScope scope) {
            this.span = span;
            this.scope = scope;
            this.startedAtNanos = System.nanoTime();
        }

        public SpanScope tag(String key, String value) {
            if (value != null) {
                span.tag(key, value);
            }
            return this;
        }

        public SpanScope tag(String key, long value) {
            span.tag(key, value);
            return this;
        }

        public SpanScope event(String name) {
            span.event(name);
            return this;
        }

        public SpanScope error(Throwable throwable) {
            if (throwable != null) {
                span.error(throwable);
            }
            return this;
        }

        public String traceId() {
            return traceIdOf(span);
        }

        public String spanId() {
            return spanIdOf(span);
        }

        public long elapsedNanos() {
            return Math.max(System.nanoTime() - startedAtNanos, 0L);
        }

        public long elapsedMillis() {
            return TimeUnit.NANOSECONDS.toMillis(elapsedNanos());
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }

            closed = true;
            scope.close();
            span.end();
        }
    }
}
