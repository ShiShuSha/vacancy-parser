package com.example.Parser.job;

import com.example.Parser.dto.ParseJobView;
import com.example.Parser.model.Vacancy;

import java.time.Instant;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * Задача разбора одной вакансии. Все изменяемые поля состояния хранятся
 * в одном {@link AtomicReference} с неизменяемым снимком {@link ParseJobState},
 * поэтому переходы состояния атомарны и согласованы.
 */
public class ParseJob {

    private final String id;
    private final String url;
    private final AtomicReference<ParseJobState> state;
    private final CompletableFuture<Vacancy> completion = new CompletableFuture<>();

    public ParseJob(String id, String url) {
        this.id = id;
        this.url = url;
        this.state = new AtomicReference<>(ParseJobState.pending(Instant.now()));
    }

    public String getId() {
        return id;
    }

    public String getUrl() {
        return url;
    }

    public ParseJobState snapshot() {
        return state.get();
    }

    public ParseJobStatus getStatus() {
        return snapshot().status();
    }

    public int getAttempts() {
        return snapshot().attempts();
    }

    public Vacancy getResult() {
        return snapshot().result();
    }

    public String getError() {
        return snapshot().error();
    }

    public Instant getCreatedAt() {
        return snapshot().createdAt();
    }

    public Instant getUpdatedAt() {
        return snapshot().updatedAt();
    }

    public Instant getNextRetryAt() {
        return snapshot().nextRetryAt();
    }

    public CompletableFuture<Vacancy> getCompletion() {
        return completion;
    }

    public boolean isFinished() {
        return snapshot().isFinished();
    }

    public boolean isFinishedBefore(Instant cutoff) {
        return snapshot().isFinishedBefore(cutoff);
    }

    public boolean canRetry(int maxAttempts, Instant now) {
        ParseJobState current = snapshot();

        return current.status() == ParseJobStatus.FAILED
                && current.attempts() < maxAttempts
                && current.nextRetryAt() != null
                && !current.nextRetryAt().isAfter(now);
    }

    /**
     * Переводит задачу в RUNNING и возвращает номер попытки.
     * Пустой результат означает, что задачу уже нельзя запустить.
     */
    public OptionalInt markRunning() {
        while (true) {
            ParseJobState current = snapshot();

            if (current.status() != ParseJobStatus.PENDING
                    && current.status() != ParseJobStatus.FAILED) {
                return OptionalInt.empty();
            }

            ParseJobState next = current.running(Instant.now());

            if (state.compareAndSet(current, next)) {
                return OptionalInt.of(next.attempts());
            }
        }
    }

    /**
     * Завершает только ту попытку, которая всё ещё выполняется.
     * Результат устаревшей попытки не сможет перезаписать более новое состояние.
     */
    public boolean markDone(int attempt, Vacancy vacancy) {
        if (!transitionFromRunning(attempt, current -> current.done(vacancy, Instant.now()))) {
            return false;
        }

        completion.complete(vacancy);
        return true;
    }

    public boolean markFailed(
            int attempt,
            String failureMessage,
            Instant retryAt,
            Throwable completionCause
    ) {
        if (!transitionFromRunning(
                attempt,
                current -> current.failed(failureMessage, retryAt, Instant.now())
        )) {
            return false;
        }

        completion.completeExceptionally(
                completionCause != null
                        ? completionCause
                        : new IllegalStateException(failureMessage)
        );
        return true;
    }

    private boolean transitionFromRunning(
            int attempt,
            UnaryOperator<ParseJobState> transition
    ) {
        while (true) {
            ParseJobState current = snapshot();

            if (current.status() != ParseJobStatus.RUNNING
                    || current.attempts() != attempt) {
                return false;
            }

            ParseJobState next = transition.apply(current);

            if (state.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    public ParseJobView toView() {
        ParseJobState current = snapshot();

        return new ParseJobView(
                id,
                url,
                current.status().name(),
                current.attempts(),
                current.error(),
                current.result(),
                current.createdAt(),
                current.updatedAt(),
                current.nextRetryAt()
        );
    }
}
