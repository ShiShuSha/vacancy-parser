package com.example.Parser.service;

import com.example.Parser.util.TextNormalizer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Собственное файловое хранилище истории разборов.
 *
 * <p>События складываются в ограниченную блокирующую очередь, а отдельный
 * демон-поток держит {@link BufferedWriter} открытым и записывает события
 * пакетами. Буфер сбрасывается один раз на пакет, поэтому файл не открывается
 * и не закрывается на каждую запись.</p>
 */
@Service
public class ParseHistoryService {

    private static final Logger log = LoggerFactory.getLogger(ParseHistoryService.class);
    private static final long RETRY_DELAY_MILLIS = 1_000L;

    private final BlockingQueue<String> events;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Path historyFile;
    private final Thread writerThread;
    private final int batchSize;
    private final long flushIntervalMillis;

    public ParseHistoryService(
            @Value("${parser.history.file:data/parse-history.log}") String historyFile,
            @Value("${parser.history.queue-capacity:200}") int queueCapacity,
            @Value("${parser.history.batch-size:64}") int batchSize,
            @Value("${parser.history.flush-interval-ms:1000}") long flushIntervalMillis
    ) {
        this.historyFile = Path.of(historyFile).toAbsolutePath().normalize();
        this.events = new ArrayBlockingQueue<>(Math.max(queueCapacity, 1));
        this.batchSize = Math.max(batchSize, 1);
        this.flushIntervalMillis = Math.max(flushIntervalMillis, 50);

        this.writerThread = new Thread(this::writeLoop, "parse-history-writer");
        this.writerThread.setDaemon(true);
        this.writerThread.start();

        log.info("Запущен демон-поток {} (daemon=true), файл истории: {}",
                writerThread.getName(), this.historyFile);
    }

    /**
     * Добавляет событие в очередь. Метод не блокирует поток разбора:
     * если очередь переполнена, событие пропускается с предупреждением.
     */
    public void record(String url, String status, String details) {
        String safeUrl = url == null ? "" : url;
        StringBuilder event = new StringBuilder(128 + safeUrl.length());
        event.append(Instant.now()).append(" | ");
        appendStatus(event, status);
        event.append(" | ").append(safeUrl).append(" | ").append(oneLine(details));
        String line = event.toString();

        if (!events.offer(line)) {
            log.warn("Очередь истории переполнена, событие пропущено: {}", line);
        }
    }

    private void appendStatus(StringBuilder event, String status) {
        String value = status == null ? "" : status;
        event.append(value);

        for (int index = value.length(); index < 6; index++) {
            event.append(' ');
        }
    }

    public Path getHistoryFile() {
        return historyFile;
    }

    private void writeLoop() {
        while (running.get() || !events.isEmpty()) {
            try {
                writeBatchesWithOpenFile();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException exception) {
                log.error("Не удалось записать историю разбора в {}", historyFile, exception);

                if (!waitBeforeRetry()) {
                    return;
                }
            }
        }
    }

    /**
     * Открывает файл один раз и пишет все накопленные события пакетами.
     */
    private void writeBatchesWithOpenFile() throws IOException, InterruptedException {
        createParentDirectories();

        try (BufferedWriter writer = Files.newBufferedWriter(
                historyFile,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
        )) {
            while (running.get() || !events.isEmpty()) {
                List<String> batch = pollBatch();

                if (!batch.isEmpty()) {
                    writeBatch(writer, batch);
                }
            }
        }
    }

    private List<String> pollBatch() throws InterruptedException {
        String first = events.poll(flushIntervalMillis, TimeUnit.MILLISECONDS);

        if (first == null) {
            return List.of();
        }

        List<String> batch = new ArrayList<>(batchSize);
        batch.add(first);

        if (batchSize > 1) {
            events.drainTo(batch, batchSize - 1);
        }

        return batch;
    }

    /**
     * Пишет пакет только из потока-писателя: файл принадлежит одному
     * демон-потоку, поэтому дополнительная блокировка не нужна.
     */
    private void writeBatch(BufferedWriter writer, List<String> batch) throws IOException {
        for (String event : batch) {
            writer.write(event);
            writer.newLine();
        }

        writer.flush();
    }

    private void createParentDirectories() throws IOException {
        Path parent = historyFile.getParent();

        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private boolean waitBeforeRetry() {
        try {
            Thread.sleep(RETRY_DELAY_MILLIS);
            return running.get() || !events.isEmpty();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void appendRemaining(List<String> remaining) {
        if (remaining.isEmpty()) {
            return;
        }

        try {
            createParentDirectories();

            try (BufferedWriter writer = Files.newBufferedWriter(
                    historyFile,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            )) {
                for (String event : remaining) {
                    writer.write(event);
                    writer.newLine();
                }
            }
        } catch (IOException exception) {
            log.error("Не удалось записать оставшуюся историю в {}", historyFile, exception);
        }
    }

    private String oneLine(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }

        return TextNormalizer.truncate(TextNormalizer.collapseWhitespace(value), 500);
    }

    @PreDestroy
    public void shutdown() {
        running.set(false);

        try {
            writerThread.join(5_000);

            if (writerThread.isAlive()) {
                writerThread.interrupt();
                writerThread.join(1_000);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }

        List<String> remaining = new ArrayList<>();
        events.drainTo(remaining);

        if (writerThread.isAlive()) {
            log.warn("Демон-поток {} не остановился, {} событий остаются в очереди",
                    writerThread.getName(), remaining.size());
        } else {
            appendRemaining(remaining);
        }

        log.info("Демон-поток {} остановлен, записей при остановке: {}",
                writerThread.getName(), remaining.size());
    }
}
