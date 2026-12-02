package com.example.Parser.job;

import com.example.Parser.model.Vacancy;

import java.time.Instant;

/**
 * Неизменяемый снимок состояния задачи разбора.
 *
 * <p>Все изменяемые поля задачи хранятся в одном объекте, поэтому читатель
 * никогда не увидит, например, статус DONE со старым результатом или ошибкой.</p>
 */
public record ParseJobState(
        ParseJobStatus status,
        int attempts,
        Vacancy result,
        String error,
        Instant createdAt,
        Instant updatedAt,
        Instant nextRetryAt
) {

    public static ParseJobState pending(Instant now) {
        return new ParseJobState(
                ParseJobStatus.PENDING,
                0,
                null,
                null,
                now,
                now,
                null
        );
    }

    public ParseJobState running(Instant now) {
        return new ParseJobState(
                ParseJobStatus.RUNNING,
                attempts + 1,
                null,
                null,
                createdAt,
                now,
                null
        );
    }

    public ParseJobState done(Vacancy vacancy, Instant now) {
        return new ParseJobState(
                ParseJobStatus.DONE,
                attempts,
                vacancy,
                null,
                createdAt,
                now,
                null
        );
    }

    public ParseJobState failed(String failureMessage, Instant retryAt, Instant now) {
        return new ParseJobState(
                ParseJobStatus.FAILED,
                attempts,
                null,
                failureMessage,
                createdAt,
                now,
                retryAt
        );
    }

    public boolean isFinished() {
        return status == ParseJobStatus.DONE || status == ParseJobStatus.FAILED;
    }

    /**
     * Завершённую задачу можно удалить, если истёк срок хранения.
     * Неудачную задачу с запланированным повтором удалять нельзя.
     */
    public boolean isFinishedBefore(Instant cutoff) {
        if (status == ParseJobStatus.DONE) {
            return !updatedAt.isAfter(cutoff);
        }

        return status == ParseJobStatus.FAILED
                && nextRetryAt == null
                && !updatedAt.isAfter(cutoff);
    }
}
