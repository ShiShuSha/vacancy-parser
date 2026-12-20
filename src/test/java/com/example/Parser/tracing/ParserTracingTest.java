package com.example.Parser.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ParserTracingTest {

    @Mock
    private Tracer tracer;

    @Mock
    private Span span;

    @Mock
    private Tracer.SpanInScope scope;

    @Mock
    private TraceContext context;

    private ParserTracing parsingTracing;

    @BeforeEach
    void setUp() {
        parsingTracing = new ParserTracing(tracer);
    }

    @Test
    void createsChildSpanTagsItAndClosesScopeBeforeEndingSpan() {
        when(tracer.nextSpan()).thenReturn(span);
        when(span.name("vacancy.fetch")).thenReturn(span);
        when(span.start()).thenReturn(span);
        when(tracer.withSpan(span)).thenReturn(scope);
        when(span.isNoop()).thenReturn(false);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");
        when(context.spanId()).thenReturn("00f067aa0ba902b7");

        try (ParserTracing.SpanScope spanScope = parsingTracing.startSpan("vacancy.fetch")) {
            spanScope
                    .tag("vacancy.stage", "fetch")
                    .tag("vacancy.html.size", 1024L)
                    .event("fetched");

            assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", spanScope.traceId());
            assertEquals("00f067aa0ba902b7", spanScope.spanId());
            assertTrue(spanScope.elapsedNanos() >= 0L);
        }

        spanScopeCloseIsOrderedAfterSpanWork();
    }

    @Test
    void recordsErrorAndIgnoresNullTags() {
        when(tracer.nextSpan()).thenReturn(span);
        when(span.name("vacancy.persist")).thenReturn(span);
        when(span.start()).thenReturn(span);
        when(tracer.withSpan(span)).thenReturn(scope);

        IllegalStateException failure = new IllegalStateException("db error");

        try (ParserTracing.SpanScope spanScope = parsingTracing.startSpan("vacancy.persist")) {
            spanScope.tag("vacancy.stage", null);
            spanScope.tag("vacancy.id", 42L);
            spanScope.error(failure);
        }

        verify(span, never()).tag("vacancy.stage", (String) null);
        verify(span).tag("vacancy.id", 42L);
        verify(span).error(failure);
        verify(span).end();
    }

    @Test
    void returnsEmptyTraceIdsWhenThereIsNoCurrentSpan() {
        when(tracer.currentSpan()).thenReturn(null);

        assertEquals("", parsingTracing.currentTraceId());
        assertEquals("", parsingTracing.currentSpanId());
    }

    @Test
    void returnsEmptyTraceIdsForNoopSpan() {
        when(tracer.currentSpan()).thenReturn(span);
        when(span.isNoop()).thenReturn(true);

        assertEquals("", parsingTracing.currentTraceId());
        assertEquals("", parsingTracing.currentSpanId());
    }

    private void spanScopeCloseIsOrderedAfterSpanWork() {
        InOrder order = inOrder(span, scope);
        order.verify(span).tag("vacancy.stage", "fetch");
        order.verify(span).tag("vacancy.html.size", 1024L);
        order.verify(span).event("fetched");
        order.verify(scope).close();
        order.verify(span).end();
    }
}
