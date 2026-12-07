package com.example.Parser.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Кастомные метрики парсера для Prometheus.
 *
 * <p>Все метрики имеют ограниченный набор тегов, чтобы количество временных
 * рядов не росло вместе с количеством URL. Названия с точками Micrometer
 * экспортирует в Prometheus в snake_case, например
 * {@code vacancy.parse.duration} превращается в
 * {@code vacancy_parse_duration_seconds}.</p>
 */
@Component
public class ParserMetrics {

    private static final String PARSE_DURATION = "vacancy.parse.duration";
    private static final String STAGE_DURATION = "vacancy.parse.stage.duration";
    private static final String PARSE_COUNTER = "vacancy.parses";
    private static final String DB_SAVED_COUNTER = "vacancy.db.saved";
    private static final String ACTIVE_PARSES_GAUGE = "vacancy.parse.active";

    private static final Duration MIN_TIMER_VALUE = Duration.ofMillis(1);
    private static final Duration MAX_TIMER_VALUE = Duration.ofSeconds(60);

    private final MeterRegistry meterRegistry;
    private final AtomicInteger activeParses = new AtomicInteger();
    private final Map<String, Timer> parseTimers = new ConcurrentHashMap<>();
    private final Map<String, Timer> stageTimers = new ConcurrentHashMap<>();

    public ParserMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;

        Gauge.builder(ACTIVE_PARSES_GAUGE, activeParses, AtomicInteger::get)
                .description("Сколько разборов выполняется прямо сейчас")
                .register(meterRegistry);
    }

    /**
     * Вызывается перед началом полного цикла разбора.
     */
    public void parseStarted() {
        activeParses.incrementAndGet();
    }

    /**
     * Фиксирует длительность полного цикла и результат попытки разбора.
     *
     * @param parser короткое имя парсера: habr или zarplata
     * @param result success или error
     * @param durationNanos время от начала разбора до завершения
     */
    public void parseFinished(String parser, String result, long durationNanos) {
        activeParses.decrementAndGet();

        String timerKey = parser + '|' + result;
        Timer timer = parseTimers.computeIfAbsent(timerKey, key ->
                Timer.builder(PARSE_DURATION)
                        .description("Время полного цикла разбора вакансии")
                        .tag("parser", parser)
                        .tag("result", result)
                        .minimumExpectedValue(MIN_TIMER_VALUE)
                        .maximumExpectedValue(MAX_TIMER_VALUE)
                        .publishPercentileHistogram()
                        .register(meterRegistry)
        );
        timer.record(Duration.ofNanos(Math.max(durationNanos, 0)));

        Counter.builder(PARSE_COUNTER)
                .description("Количество завершённых попыток разбора")
                .tag("parser", parser)
                .tag("result", result)
                .register(meterRegistry)
                .increment();
    }

    /**
     * Фиксирует длительность отдельного этапа: fetch, html или persist.
     */
    public void stageFinished(String stage, long durationNanos) {
        Timer timer = stageTimers.computeIfAbsent(stage, key ->
                Timer.builder(STAGE_DURATION)
                        .description("Время этапа разбора вакансии")
                        .tag("stage", stage)
                        .minimumExpectedValue(MIN_TIMER_VALUE)
                        .maximumExpectedValue(MAX_TIMER_VALUE)
                        .publishPercentileHistogram()
                        .register(meterRegistry)
        );
        timer.record(Duration.ofNanos(Math.max(durationNanos, 0)));
    }

    /**
     * Считает записи, которые успешно сохранились в H2.
     *
     * @param operation insert для новой вакансии, update для повторного разбора
     */
    public void vacancySaved(String operation) {
        Counter.builder(DB_SAVED_COUNTER)
                .description("Количество записей, сохранённых в базе данных")
                .tag("operation", operation)
                .register(meterRegistry)
                .increment();
    }
}
