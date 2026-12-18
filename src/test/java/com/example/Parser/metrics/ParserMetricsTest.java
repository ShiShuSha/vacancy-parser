package com.example.Parser.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ParserMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ParserMetrics metrics = new ParserMetrics(registry);

    @Test
    void recordsParseResultStageDurationAndDatabaseWrite() {
        metrics.parseStarted();
        assertEquals(1.0, registry.get("vacancy.parse.active").gauge().value());

        metrics.stageFinished("fetch", TimeUnit.MILLISECONDS.toNanos(12));
        metrics.parseFinished("habr", "success", TimeUnit.MILLISECONDS.toNanos(42));
        metrics.vacancySaved("insert");

        assertEquals(0.0, registry.get("vacancy.parse.active").gauge().value());
        assertEquals(1.0, registry.get("vacancy.parses")
                .tags("parser", "habr", "result", "success")
                .counter()
                .count());
        assertEquals(1L, registry.get("vacancy.parse.duration")
                .tags("parser", "habr", "result", "success")
                .timer()
                .count());
        assertEquals(1L, registry.get("vacancy.parse.stage.duration")
                .tag("stage", "fetch")
                .timer()
                .count());
        assertEquals(1.0, registry.get("vacancy.db.saved")
                .tag("operation", "insert")
                .counter()
                .count());
    }

    @Test
    void reusesCachedMetersAcrossRepeatedCalls() {
        int initialMeters = registry.getMeters().size();

        for (int index = 0; index < 100; index++) {
            metrics.parseStarted();
            metrics.stageFinished("fetch", TimeUnit.MILLISECONDS.toNanos(1));
            metrics.parseFinished("habr", "success", TimeUnit.MILLISECONDS.toNanos(2));
            metrics.vacancySaved("insert");
            metrics.answerServed("database");
        }

        assertEquals(initialMeters + 5, registry.getMeters().size());
        assertEquals(100.0, registry.get("vacancy.parses")
                .tags("parser", "habr", "result", "success")
                .counter()
                .count());
        assertEquals(100L, registry.get("vacancy.parse.duration")
                .tags("parser", "habr", "result", "success")
                .timer()
                .count());
        assertEquals(100.0, registry.get("vacancy.answer.served")
                .tag("mode", "database")
                .counter()
                .count());
    }

    @Test
    void separatesSuccessAndErrorResults() {
        metrics.parseStarted();
        metrics.parseFinished("zarplata", "error", TimeUnit.MILLISECONDS.toNanos(15));

        assertEquals(1.0, registry.get("vacancy.parses")
                .tags("parser", "zarplata", "result", "error")
                .counter()
                .count());
        assertNull(registry.find("vacancy.parses")
                .tags("parser", "zarplata", "result", "success")
                .counter());
    }
}
