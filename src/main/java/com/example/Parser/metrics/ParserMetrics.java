package com.example.Parser.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Кастомные метрики парсера для Prometheus.
 *
 * <p>Все метрики имеют ограниченный набор тегов, чтобы количество временных
 * рядов не росло вместе с количеством URL. Названия с точками Micrometer
 * экспортирует в Prometheus в snake_case, например
 * {@code vacancy.parse.duration} превращается в
 * {@code vacancy_parse_duration_seconds}.</p>
 *
 * <p>Таймеры и счётчики кэшируются по фиксированному набору тегов: в горячем
 * пути не создаются новые Builder/Meter и не выполняется повторный поиск
 * метра в реестре на каждый разбор.</p>
 */
@Component
public class ParserMetrics {

    private static final String PARSE_DURATION = "vacancy.parse.duration";
    private static final String STAGE_DURATION = "vacancy.parse.stage.duration";
    private static final String PARSE_COUNTER = "vacancy.parses";
    private static final String DB_SAVED_COUNTER = "vacancy.db.saved";
    private static final String ANSWER_COUNTER = "vacancy.answer.served";
    private static final String ACTIVE_PARSES_GAUGE = "vacancy.parse.active";

    private static final Duration MIN_TIMER_VALUE = Duration.ofMillis(1);
    private static final Duration MAX_TIMER_VALUE = Duration.ofSeconds(60);

    private final MeterRegistry meterRegistry;
    private final AtomicInteger activeParses = new AtomicInteger();
    private final Map<String, Map<String, Timer>> parseTimers = new ConcurrentHashMap<>();
    private final Map<String, Timer> stageTimers = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Counter>> parseCounters = new ConcurrentHashMap<>();
    private final Map<String, Counter> savedCounters = new ConcurrentHashMap<>();
    private final Map<String, Counter> answerCounters = new ConcurrentHashMap<>();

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
        parseTimer(parser, result).record(nonNegativeNanos(durationNanos), TimeUnit.NANOSECONDS);
        parseCounter(parser, result).increment();
    }

    /**
     * Фиксирует длительность отдельного этапа: fetch, html или persist.
     */
    public void stageFinished(String stage, long durationNanos) {
        stageTimer(stage).record(nonNegativeNanos(durationNanos), TimeUnit.NANOSECONDS);
    }

    /**
     * Считает записи, которые успешно сохранились в H2.
     *
     * @param operation insert для новой вакансии, update для повторного разбора
     */
    public void vacancySaved(String operation) {
        savedCounter(operation).increment();
    }

    /**
     * Показывает, какой путь чтения обслужил /answer: memory или database.
     */
    public void answerServed(String mode) {
        Counter counter = answerCounters.get(mode);

        if (counter == null) {
            Counter created = Counter.builder(ANSWER_COUNTER)
                    .description("Количество запросов /answer по пути чтения")
                    .tag("mode", mode)
                    .register(meterRegistry);
            Counter existing = answerCounters.putIfAbsent(mode, created);
            counter = existing != null ? existing : created;
        }

        counter.increment();
    }

    private Timer parseTimer(String parser, String result) {
        Map<String, Timer> byResult = parseTimers.computeIfAbsent(
                parser,
                key -> new ConcurrentHashMap<>()
        );
        Timer timer = byResult.get(result);

        if (timer == null) {
            Timer created = Timer.builder(PARSE_DURATION)
                    .description("Время полного цикла разбора вакансии")
                    .tag("parser", parser)
                    .tag("result", result)
                    .minimumExpectedValue(MIN_TIMER_VALUE)
                    .maximumExpectedValue(MAX_TIMER_VALUE)
                    .publishPercentileHistogram()
                    .register(meterRegistry);
            Timer existing = byResult.putIfAbsent(result, created);
            timer = existing != null ? existing : created;
        }

        return timer;
    }

    private Timer stageTimer(String stage) {
        Timer timer = stageTimers.get(stage);

        if (timer == null) {
            Timer created = Timer.builder(STAGE_DURATION)
                    .description("Время этапа разбора вакансии")
                    .tag("stage", stage)
                    .minimumExpectedValue(MIN_TIMER_VALUE)
                    .maximumExpectedValue(MAX_TIMER_VALUE)
                    .publishPercentileHistogram()
                    .register(meterRegistry);
            Timer existing = stageTimers.putIfAbsent(stage, created);
            timer = existing != null ? existing : created;
        }

        return timer;
    }

    private Counter parseCounter(String parser, String result) {
        Map<String, Counter> byResult = parseCounters.computeIfAbsent(
                parser,
                key -> new ConcurrentHashMap<>()
        );
        Counter counter = byResult.get(result);

        if (counter == null) {
            Counter created = Counter.builder(PARSE_COUNTER)
                    .description("Количество завершённых попыток разбора")
                    .tag("parser", parser)
                    .tag("result", result)
                    .register(meterRegistry);
            Counter existing = byResult.putIfAbsent(result, created);
            counter = existing != null ? existing : created;
        }

        return counter;
    }

    private Counter savedCounter(String operation) {
        Counter counter = savedCounters.get(operation);

        if (counter == null) {
            Counter created = Counter.builder(DB_SAVED_COUNTER)
                    .description("Количество записей, сохранённых в базе данных")
                    .tag("operation", operation)
                    .register(meterRegistry);
            Counter existing = savedCounters.putIfAbsent(operation, created);
            counter = existing != null ? existing : created;
        }

        return counter;
    }

    private long nonNegativeNanos(long durationNanos) {
        return Math.max(durationNanos, 0);
    }
}
