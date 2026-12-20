package com.example.Parser.config;

import io.micrometer.context.ContextExecutorService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Пул потоков для параллельной загрузки страниц и разбора вакансий.
 * Очередь ограничена, чтобы при большом количестве запросов не закончилась память.
 * Рабочие потоки — демоны с логированием необработанных ошибок.
 *
 * <p>Пул обёрнут в {@link ContextExecutorService}: при передаче задачи из
 * HTTP-потока в рабочий поток пробрасывается контекст Micrometer Observation
 * и OpenTelemetry, поэтому спаны разбора становятся дочерними к спану
 * входящего HTTP-запроса, а traceId/spanId попадают в MDC логов.</p>
 */
@Configuration
public class ExecutorConfig {

    private static final Logger log = LoggerFactory.getLogger(ExecutorConfig.class);

    @Bean(name = "vacancyExecutor", destroyMethod = "shutdown")
    public ExecutorService vacancyExecutor(
            @Value("${parser.executor.core-size:4}") int coreSize,
            @Value("${parser.executor.max-size:8}") int maxSize,
            @Value("${parser.executor.queue-capacity:100}") int queueCapacity,
            MeterRegistry meterRegistry
    ) {
        int safeCoreSize = Math.max(coreSize, 1);
        int safeMaxSize = Math.max(maxSize, safeCoreSize);
        int safeQueueCapacity = Math.max(queueCapacity, 1);

        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                safeCoreSize,
                safeMaxSize,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(safeQueueCapacity),
                new ParserThreadFactory(),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        executor.allowCoreThreadTimeOut(true);
        registerExecutorMetrics(executor, meterRegistry);

        ExecutorService contextPropagatingExecutor = ContextExecutorService.wrap(executor);

        log.info("Создан пул потоков: core={}, max={}, queue={}, context-propagation=on",
                safeCoreSize, safeMaxSize, safeQueueCapacity);

        return contextPropagatingExecutor;
    }

    private void registerExecutorMetrics(ThreadPoolExecutor executor, MeterRegistry meterRegistry) {
        Gauge.builder("vacancy.executor.pool.size", executor, ThreadPoolExecutor::getPoolSize)
                .description("Текущее количество потоков пула")
                .register(meterRegistry);

        Gauge.builder("vacancy.executor.active", executor, ThreadPoolExecutor::getActiveCount)
                .description("Потоки пула, которые выполняют задачи")
                .register(meterRegistry);

        Gauge.builder("vacancy.executor.queued", executor, pool -> pool.getQueue().size())
                .description("Задачи, ожидающие в очереди пула")
                .register(meterRegistry);

        Gauge.builder("vacancy.executor.max", executor, ThreadPoolExecutor::getMaximumPoolSize)
                .description("Максимальный размер пула потоков")
                .register(meterRegistry);
    }

    private static final class ParserThreadFactory implements ThreadFactory {

        private final AtomicInteger counter = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "vacancy-parser-" + counter.getAndIncrement());
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler((failedThread, error) ->
                    log.error("Необработанная ошибка в потоке {}",
                            failedThread.getName(), error));
            log.debug("Создан демон-поток пула: {}", thread.getName());
            return thread;
        }
    }
}
