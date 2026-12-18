package com.example.Parser.service;

import com.example.Parser.exception.ParseTimeoutException;
import com.example.Parser.job.ParseJob;
import com.example.Parser.model.Vacancy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ParseJobServiceTest {

    @Mock
    private VacancyParsingService parsingService;

    @Mock
    private ParseHistoryService parseHistoryService;

    private ExecutorService executor;
    private ParseJobService parseJobService;

    @BeforeEach
    void setUp() {
        executor = Executors.newSingleThreadExecutor();
        parseJobService = new ParseJobService(
                parsingService,
                parseHistoryService,
                executor,
                3,
                5,
                1,
                0,
                10
        );
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    @Test
    void removesFinishedJobsAfterRetentionPeriod() {
        when(parsingService.parseAndSave(anyString())).thenReturn(vacancy());

        ParseJob job = parseJobService.submit("https://example.com/vacancy/1");
        job.getCompletion().join();

        assertEquals(1, parseJobService.list().size());

        parseJobService.cleanupFinishedJobs();

        assertTrue(parseJobService.list().isEmpty());
    }

    @Test
    void marksHungJobAsFailedAfterTimeout() {
        when(parsingService.parseAndSave(anyString())).thenAnswer(invocation -> {
            Thread.sleep(30_000);
            return vacancy();
        });

        ParseJob job = parseJobService.submit("https://example.com/vacancy/hang");

        ExecutionException exception = assertThrows(
                ExecutionException.class,
                () -> job.getCompletion().get(8, TimeUnit.SECONDS)
        );

        assertInstanceOf(ParseTimeoutException.class, exception.getCause());
        assertEquals("FAILED", job.toView().status());
        assertTrue(job.getError().contains("не завершился"));
    }

    @Test
    void capsJobsMapWithoutWaitingForScheduledCleanup() throws InterruptedException {
        when(parsingService.parseAndSave(anyString())).thenReturn(vacancy());

        for (int index = 0; index < 40; index++) {
            ParseJob job = parseJobService.submit(
                    "https://example.com/vacancy/" + index
            );
            job.getCompletion().join();
        }

        long deadline = System.currentTimeMillis() + 2_000;

        while (parseJobService.list().size() > 10 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }

        assertTrue(parseJobService.list().size() <= 10);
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
