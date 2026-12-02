package com.example.Parser.job;

import com.example.Parser.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParseJobTest {

    @Test
    void transitionsToDoneWithConsistentSnapshot() {
        ParseJob job = new ParseJob("job-1", "https://example.com/vacancy/1");
        OptionalInt attempt = job.markRunning();

        assertTrue(attempt.isPresent());
        assertEquals(1, attempt.getAsInt());
        assertEquals(ParseJobStatus.RUNNING, job.getStatus());

        Vacancy vacancy = vacancy();

        assertTrue(job.markDone(attempt.getAsInt(), vacancy));
        assertEquals(ParseJobStatus.DONE, job.getStatus());
        assertEquals(1, job.getAttempts());
        assertSame(vacancy, job.getResult());
        assertNull(job.getError());
        assertNull(job.getNextRetryAt());
        assertTrue(job.isFinished());
    }

    @Test
    void ignoresCompletionFromStaleAttempt() {
        ParseJob job = new ParseJob("job-2", "https://example.com/vacancy/2");
        OptionalInt firstAttempt = job.markRunning();

        assertTrue(firstAttempt.isPresent());
        assertTrue(job.markFailed(
                firstAttempt.getAsInt(),
                "timeout",
                Instant.now().minusSeconds(1),
                new IllegalStateException("timeout")
        ));
        assertTrue(job.canRetry(3, Instant.now()));

        OptionalInt secondAttempt = job.markRunning();

        assertTrue(secondAttempt.isPresent());
        assertEquals(2, secondAttempt.getAsInt());
        assertFalse(job.markDone(firstAttempt.getAsInt(), vacancy()));
        assertEquals(ParseJobStatus.RUNNING, job.getStatus());
        assertEquals(2, job.getAttempts());

        assertTrue(job.markDone(secondAttempt.getAsInt(), vacancy()));
        assertEquals(ParseJobStatus.DONE, job.getStatus());
    }

    @Test
    void doesNotRetryAfterAttemptLimit() {
        ParseJob job = new ParseJob("job-3", "https://example.com/vacancy/3");
        OptionalInt attempt = job.markRunning();

        assertTrue(attempt.isPresent());
        assertTrue(job.markFailed(
                attempt.getAsInt(),
                "error",
                Instant.now().minusSeconds(1),
                new IllegalStateException("error")
        ));

        assertFalse(job.canRetry(1, Instant.now()));
        assertTrue(job.canRetry(2, Instant.now()));
    }

    @Test
    void finalFailureCanBeCleanedUpAfterRetention() {
        ParseJob job = new ParseJob("job-4", "https://example.com/vacancy/4");
        OptionalInt attempt = job.markRunning();

        assertTrue(attempt.isPresent());
        assertTrue(job.markFailed(
                attempt.getAsInt(),
                "error",
                null,
                new IllegalStateException("error")
        ));

        assertFalse(job.canRetry(3, Instant.now()));
        assertTrue(job.isFinishedBefore(Instant.now().plusSeconds(1)));
    }

    private Vacancy vacancy() {
        return new Vacancy(
                "Java Developer",
                "Acme",
                "от 100 000 ₽",
                "Java",
                "Москва",
                "2026-12-02",
                "https://example.com/vacancy/1"
        );
    }
}
