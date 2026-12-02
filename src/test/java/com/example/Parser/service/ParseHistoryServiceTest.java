package com.example.Parser.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParseHistoryServiceTest {

    @TempDir
    Path tempDirectory;

    @Test
    void writesQueuedEventsToSingleOpenFileAndFlushesOnShutdown() throws Exception {
        Path historyFile = tempDirectory.resolve("parse-history.log");
        ParseHistoryService service = new ParseHistoryService(
                historyFile.toString(),
                100,
                16,
                50
        );

        service.record("https://example.com/1", "START", "first");
        service.record("https://example.com/2", "DONE", "second");
        service.shutdown();

        List<String> lines = Files.readAllLines(historyFile);

        assertEquals(2, lines.size());
        assertTrue(lines.get(0).contains("START"));
        assertTrue(lines.get(0).contains("https://example.com/1"));
        assertTrue(lines.get(1).contains("DONE"));
        assertTrue(lines.get(1).contains("https://example.com/2"));
    }
}
