package com.example.Parser.service;

import com.example.Parser.dto.ParseJobView;
import com.example.Parser.exception.ParseTimeoutException;
import com.example.Parser.exception.VacancyParseException;
import com.example.Parser.job.ParseJob;
import com.example.Parser.job.ParseJobState;
import com.example.Parser.job.ParseJobStatus;
import com.example.Parser.model.Vacancy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class ParseJobService {

    private static final Logger log = LoggerFactory.getLogger(ParseJobService.class);
    private static final int MAX_RETRIES_PER_RUN = 10;

    private final Map<String, ParseJob> jobs = new ConcurrentHashMap<>();
    private final AtomicBoolean trimming = new AtomicBoolean(false);
    private final VacancyParsingService parsingService;
    private final ParseHistoryService parseHistoryService;
    private final ExecutorService executorService;
    private final int maxAttempts;
    private final long timeoutSeconds;
    private final long retryDelaySeconds;
    private final long jobRetentionSeconds;
    private final int maxJobCount;

    public ParseJobService(
            VacancyParsingService parsingService,
            ParseHistoryService parseHistoryService,
            @Qualifier("vacancyExecutor") ExecutorService executorService,
            @Value("${parser.retry.max-attempts:3}") int maxAttempts,
            @Value("${parser.job.timeout-seconds:40}") long timeoutSeconds,
            @Value("${parser.retry.delay-seconds:30}") long retryDelaySeconds,
            @Value("${parser.job.retention-minutes:60}") long retentionMinutes,
            @Value("${parser.job.max-count:1000}") int maxJobCount
    ) {
        this.parsingService = parsingService;
        this.parseHistoryService = parseHistoryService;
        this.executorService = executorService;
        this.maxAttempts = Math.max(maxAttempts, 1);
        this.timeoutSeconds = Math.max(timeoutSeconds, 5);
        this.retryDelaySeconds = Math.max(retryDelaySeconds, 1);
        this.jobRetentionSeconds = TimeUnit.MINUTES.toSeconds(Math.max(retentionMinutes, 0));
        this.maxJobCount = Math.max(maxJobCount, 1);
    }

    /**
     * Запускает задачу в пуле потоков и ждёт результат.
     * Используется синхронным POST /api/vacancies/parse.
     */
    public Vacancy submitAndWait(String url) {
        ParseJob job = createAndSubmit(url);

        try {
            return job.getCompletion().get(waitTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException exception) {
            throw timeoutException(job);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ParseTimeoutException(
                    "Ожидание результата прервано, jobId=" + job.getId(),
                    job.getId()
            );
        } catch (ExecutionException exception) {
            throw translateExecutionException(exception);
        }
    }

    /**
     * Асинхронный запуск: сразу возвращает jobId клиенту.
     */
    public ParseJob submit(String url) {
        return createAndSubmit(url);
    }

    public ParseJobView get(String jobId) {
        ParseJob job = jobs.get(jobId);

        if (job == null) {
            throw new NoSuchElementException("Задача не найдена: " + jobId);
        }

        return job.toView();
    }

    public List<ParseJobView> list() {
        return jobs.values()
                .stream()
                .sorted(Comparator.comparing(ParseJob::getCreatedAt).reversed())
                .map(ParseJob::toView)
                .toList();
    }

    /**
     * Планировщик периодически повторяет неудачные задачи.
     * Это демонстрирует @Scheduled вместе с кастомным пулом потоков.
     */
    @Scheduled(
            fixedDelayString = "${parser.retry.delay-ms:60000}",
            initialDelayString = "${parser.retry.initial-delay-ms:30000}"
    )
    public void retryFailedJobs() {
        Instant now = Instant.now();

        List<ParseJob> failedJobs = jobs.values()
                .stream()
                .filter(job -> job.canRetry(maxAttempts, now))
                .limit(MAX_RETRIES_PER_RUN)
                .toList();

        if (!failedJobs.isEmpty()) {
            log.info("Планировщик повторяет {} неудачных задач", failedJobs.size());
            failedJobs.forEach(this::execute);
        }
    }

    /**
     * Удаляет завершённые задачи, чтобы карта не росла бесконечно
     * при длительной работе приложения.
     */
    @Scheduled(
            fixedDelayString = "${parser.job.cleanup-delay-ms:300000}",
            initialDelayString = "${parser.job.cleanup-initial-delay-ms:60000}"
    )
    public void cleanupFinishedJobs() {
        Instant cutoff = Instant.now().minusSeconds(jobRetentionSeconds);
        int sizeBefore = jobs.size();

        jobs.values().removeIf(job -> job.isFinishedBefore(cutoff));

        int removed = sizeBefore - jobs.size();
        int overflow = jobs.size() - maxJobCount;

        if (overflow > 0) {
            removed += evictOldestFinishedJobs(overflow);
        }

        if (removed > 0) {
            log.info("Очистка задач: удалено {}, осталось {}", removed, jobs.size());
        }
    }

    private int evictOldestFinishedJobs(int limit) {
        List<ParseJob> candidates = jobs.values()
                .stream()
                .filter(ParseJob::isFinished)
                .sorted(Comparator
                        .comparingInt(this::evictionPriority)
                        .thenComparing(ParseJob::getUpdatedAt))
                .limit(limit)
                .toList();

        int removed = 0;

        for (ParseJob job : candidates) {
            if (jobs.remove(job.getId(), job)) {
                removed++;
            }
        }

        return removed;
    }

    private int evictionPriority(ParseJob job) {
        ParseJobState state = job.snapshot();

        if (state.status() == ParseJobStatus.DONE) {
            return 0;
        }

        if (state.status() == ParseJobStatus.FAILED
                && state.nextRetryAt() == null) {
            return 1;
        }

        return 2;
    }

    private ParseJob createAndSubmit(String url) {
        ParseJob job = new ParseJob(UUID.randomUUID().toString(), url);
        jobs.put(job.getId(), job);
        enforceJobLimit();
        execute(job);
        return job;
    }

    /**
     * Не даёт карте задач расти до следующей @Scheduled-очистки: при
     * превышении max-count удаляет пачку самых старых завершённых задач.
     * ConcurrentHashMap.size() дешёвый, а тяжёлая сортировка выполняется
     * только при превышении лимита и под CAS-флагом.
     */
    private void enforceJobLimit() {
        if (jobs.size() <= maxJobCount || !trimming.compareAndSet(false, true)) {
            return;
        }

        try {
            int overflow = jobs.size() - maxJobCount;

            if (overflow > 0) {
                int batchSize = Math.max(overflow, Math.max(1, maxJobCount / 4));
                evictOldestFinishedJobs(batchSize);
            }
        } finally {
            trimming.set(false);
        }
    }

    private void execute(ParseJob job) {
        OptionalInt attempt = job.markRunning();

        if (attempt.isEmpty()) {
            return;
        }

        int attemptNumber = attempt.getAsInt();
        log.debug("Задача {} запущена в потоке пула (попытка {})",
                job.getId(), attemptNumber);
        recordStart(job, attemptNumber);

        try {
            CompletableFuture.supplyAsync(
                            () -> parsingService.parseAndSave(job.getUrl()),
                            executorService
                    )
                    .orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                    .whenComplete((vacancy, error) ->
                            handleCompletion(job, attemptNumber, vacancy, error));
        } catch (RejectedExecutionException exception) {
            handleCompletion(job, attemptNumber, null, exception);
        }
    }

    private void recordStart(ParseJob job, int attemptNumber) {
        parseHistoryService.record(
                job.getUrl(),
                "START",
                "jobId=" + job.getId() + ", attempt=" + attemptNumber
        );
    }

    private void handleCompletion(
            ParseJob job,
            int attemptNumber,
            Vacancy vacancy,
            Throwable error
    ) {
        if (error == null && vacancy != null) {
            completeSuccessfully(job, attemptNumber, vacancy);
            return;
        }

        Throwable failure = error == null
                ? new VacancyParseException("Парсер вернул пустой результат")
                : error;

        completeWithFailure(job, attemptNumber, failure);
    }

    private void completeSuccessfully(ParseJob job, int attemptNumber, Vacancy vacancy) {
        if (!job.markDone(attemptNumber, vacancy)) {
            log.debug("Результат устаревшей попытки {} задачи {} проигнорирован",
                    attemptNumber, job.getId());
            return;
        }

        parseHistoryService.record(
                job.getUrl(),
                "DONE",
                "jobId=" + job.getId()
                        + ", id=" + vacancy.getId()
                        + ", title=" + vacancy.getTitle()
        );
        log.debug("Задача {} успешно завершена", job.getId());
        enforceJobLimit();
    }

    private void completeWithFailure(ParseJob job, int attemptNumber, Throwable error) {
        Throwable rootCause = rootCause(error);
        boolean timedOut = rootCause instanceof TimeoutException;
        String message = timedOut ? timeoutFailureMessage() : messageOf(rootCause);
        Instant retryAt = attemptNumber < maxAttempts
                ? Instant.now().plusSeconds(retryDelaySeconds)
                : null;
        Throwable completionCause = completionCause(job, rootCause, message, timedOut);

        if (!job.markFailed(attemptNumber, message, retryAt, completionCause)) {
            log.debug("Ошибка устаревшей попытки {} задачи {} проигнорирована",
                    attemptNumber, job.getId());
            return;
        }

        parseHistoryService.record(
                job.getUrl(),
                "FAILED",
                "jobId=" + job.getId() + ", " + message + (retryAt == null
                        ? ", повтор не требуется"
                        : ", повтор после " + retryAt)
        );
        log.warn("Задача {} завершилась ошибкой: {}", job.getId(), message);
        enforceJobLimit();
    }

    private Throwable completionCause(
            ParseJob job,
            Throwable rootCause,
            String message,
            boolean timedOut
    ) {
        if (timedOut) {
            return new ParseTimeoutException(
                    message + ", jobId=" + job.getId(),
                    job.getId()
            );
        }

        if (rootCause instanceof IllegalArgumentException
                || rootCause instanceof VacancyParseException) {
            return rootCause;
        }

        return new VacancyParseException(message, rootCause);
    }

    private RuntimeException translateExecutionException(ExecutionException exception) {
        Throwable cause = exception.getCause() == null
                ? exception
                : exception.getCause();

        if (cause instanceof ParseTimeoutException parseTimeoutException) {
            return parseTimeoutException;
        }

        if (cause instanceof IllegalArgumentException illegalArgumentException) {
            return illegalArgumentException;
        }

        if (cause instanceof VacancyParseException vacancyParseException) {
            return vacancyParseException;
        }

        Throwable rootCause = rootCause(cause);

        if (rootCause instanceof ParseTimeoutException parseTimeoutException) {
            return parseTimeoutException;
        }

        if (rootCause instanceof IllegalArgumentException illegalArgumentException) {
            return illegalArgumentException;
        }

        if (rootCause instanceof VacancyParseException vacancyParseException) {
            return vacancyParseException;
        }

        return new VacancyParseException(messageOf(rootCause), rootCause);
    }

    private long waitTimeoutSeconds() {
        return timeoutSeconds + 1;
    }

    private ParseTimeoutException timeoutException(ParseJob job) {
        return new ParseTimeoutException(
                "Разбор не завершился за " + timeoutSeconds
                        + " секунд, jobId=" + job.getId(),
                job.getId()
        );
    }

    private String timeoutFailureMessage() {
        return "Разбор не завершился за " + timeoutSeconds + " секунд";
    }

    private String messageOf(Throwable throwable) {
        return throwable.getMessage() == null
                ? throwable.getClass().getSimpleName()
                : throwable.getMessage();
    }

    private Throwable rootCause(Throwable throwable) {
        Throwable current = throwable;

        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }

        return current;
    }
}
