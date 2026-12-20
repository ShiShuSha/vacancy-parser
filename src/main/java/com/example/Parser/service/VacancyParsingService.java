package com.example.Parser.service;

import com.example.Parser.exception.VacancyParseException;
import com.example.Parser.metrics.ParserMetrics;
import com.example.Parser.model.Vacancy;
import com.example.Parser.parser.VacancyParser;
import com.example.Parser.tracing.ParserTracing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.List;
import java.util.Locale;

@Service
public class VacancyParsingService {

    private static final Logger log = LoggerFactory.getLogger(VacancyParsingService.class);
    private static final String FETCH_STAGE = "fetch";
    private static final String HTML_STAGE = "html";
    private static final String PERSIST_STAGE = "persist";

    private final List<ParserBinding> parserBindings;
    private final HtmlFetchService htmlFetchService;
    private final VacancyService vacancyService;
    private final ParserMetrics parserMetrics;
    private final ParserTracing parsingTracer;

    public VacancyParsingService(
            List<VacancyParser> parsers,
            HtmlFetchService htmlFetchService,
            VacancyService vacancyService,
            ParserMetrics parserMetrics,
            ParserTracing parsingTracer
    ) {
        this.parserBindings = parsers.stream()
                .map(parser -> new ParserBinding(parser, parserName(parser)))
                .toList();
        this.htmlFetchService = htmlFetchService;
        this.vacancyService = vacancyService;
        this.parserMetrics = parserMetrics;
        this.parsingTracer = parsingTracer;
    }

    /**
     * Полный цикл: проверить URL, получить HTML в память, выбрать парсер,
     * извлечь данные и сохранить/обновить вакансию в H2.
     * Метод выполняется в потоке кастомного ExecutorService.
     *
     * <p>Каждый этап создаёт дочерний спан OpenTelemetry и пишет в лог
     * длительность этапа вместе с traceId/spanId. Родительский спан
     * {@code vacancy.parse} связывает этапы в один трейс запроса.</p>
     */
    public Vacancy parseAndSave(String url) {
        long startedAt = System.nanoTime();
        String parserTag = "unknown";
        String result = "error";
        long fetchNanos = 0L;
        long htmlNanos = 0L;
        long persistNanos = 0L;
        parserMetrics.parseStarted();

        ParserTracing.SpanScope parseSpan = parsingTracer.startSpan("vacancy.parse");
        parseSpan.tag("vacancy.url", url == null ? "" : url);

        try {
            String normalizedUrl = validateUrl(url);
            parseSpan.tag("vacancy.url", normalizedUrl);
            ParserBinding binding = findParser(normalizedUrl);
            VacancyParser parser = binding.parser();
            parserTag = binding.tag();
            parseSpan.tag("vacancy.parser", parserTag);
            parseSpan.event("url-validated");

            log.debug("Начинаю разбор {} парсером {}", normalizedUrl, parser.getClass().getSimpleName());

            long stageStarted = System.nanoTime();
            String html;

            try (ParserTracing.SpanScope stageSpan = parsingTracer.startSpan("vacancy.fetch")) {
                stageSpan.tag("vacancy.stage", FETCH_STAGE);
                stageSpan.tag("vacancy.parser", parserTag);
                stageSpan.tag("vacancy.url", normalizedUrl);

                try {
                    html = fetchHtml(normalizedUrl);
                    stageSpan.tag("vacancy.html.size", html == null ? 0L : html.length());
                } catch (RuntimeException exception) {
                    stageSpan.error(exception);
                    throw exception;
                } finally {
                    fetchNanos = System.nanoTime() - stageStarted;
                    parserMetrics.stageFinished(FETCH_STAGE, fetchNanos);
                    logStage(stageSpan, FETCH_STAGE, fetchNanos, parserTag, normalizedUrl);
                }
            }
            parseSpan.event("fetched");
            parseSpan.tag("vacancy.html.size", html == null ? 0L : html.length());

            stageStarted = System.nanoTime();
            Vacancy vacancy;

            try (ParserTracing.SpanScope stageSpan = parsingTracer.startSpan("vacancy.html")) {
                stageSpan.tag("vacancy.stage", HTML_STAGE);
                stageSpan.tag("vacancy.parser", parserTag);
                stageSpan.tag("vacancy.html.size", html == null ? 0L : html.length());

                try {
                    vacancy = parseHtml(parser, html, normalizedUrl);
                    stageSpan.tag("vacancy.title", vacancy.getTitle() == null ? "" : vacancy.getTitle());
                } catch (RuntimeException exception) {
                    stageSpan.error(exception);
                    throw exception;
                } finally {
                    htmlNanos = System.nanoTime() - stageStarted;
                    parserMetrics.stageFinished(HTML_STAGE, htmlNanos);
                    logStage(stageSpan, HTML_STAGE, htmlNanos, parserTag, normalizedUrl);
                }
            }
            parseSpan.event("parsed");

            validateVacancy(vacancy, normalizedUrl);
            parseSpan.event("vacancy-validated");

            stageStarted = System.nanoTime();
            Vacancy saved;

            try (ParserTracing.SpanScope stageSpan = parsingTracer.startSpan("vacancy.persist")) {
                stageSpan.tag("vacancy.stage", PERSIST_STAGE);
                stageSpan.tag("vacancy.parser", parserTag);

                try {
                    saved = vacancyService.upsert(vacancy);
                    if (saved.getId() != null) {
                        stageSpan.tag("vacancy.id", saved.getId());
                    }
                } catch (RuntimeException exception) {
                    stageSpan.error(exception);
                    throw exception;
                } finally {
                    persistNanos = System.nanoTime() - stageStarted;
                    parserMetrics.stageFinished(PERSIST_STAGE, persistNanos);
                    logStage(stageSpan, PERSIST_STAGE, persistNanos, parserTag, normalizedUrl);
                }
            }
            parseSpan.event("persisted");

            result = "success";
            if (saved.getId() != null) {
                parseSpan.tag("vacancy.id", saved.getId());
            }

            log.debug("Вакансия сохранена: id={}, title={}", saved.getId(), saved.getTitle());
            return saved;
        } catch (RuntimeException exception) {
            parseSpan.error(exception);
            throw exception;
        } finally {
            long totalNanos = System.nanoTime() - startedAt;
            parseSpan.tag("vacancy.result", result);
            parseSpan.tag("vacancy.parser", parserTag);
            logParseFinished(
                    parseSpan,
                    parserTag,
                    result,
                    totalNanos,
                    fetchNanos,
                    htmlNanos,
                    persistNanos,
                    url
            );
            parseSpan.close();
            parserMetrics.parseFinished(parserTag, result, totalNanos);
        }
    }

    private void logStage(
            ParserTracing.SpanScope span,
            String stage,
            long durationNanos,
            String parser,
            String url
    ) {
        log.info("Этап {} завершён за {} мс (parser={}, url={}, traceId={}, spanId={})",
                stage,
                formatMillis(durationNanos),
                parser,
                url,
                span.traceId(),
                span.spanId());
    }

    private void logParseFinished(
            ParserTracing.SpanScope span,
            String parser,
            String result,
            long totalNanos,
            long fetchNanos,
            long htmlNanos,
            long persistNanos,
            String url
    ) {
        log.info("Разбор завершён: parser={}, result={}, total={} мс "
                        + "(fetch={} мс, html={} мс, persist={} мс), url={}, traceId={}, spanId={}",
                parser,
                result,
                formatMillis(totalNanos),
                formatMillis(fetchNanos),
                formatMillis(htmlNanos),
                formatMillis(persistNanos),
                url,
                span.traceId(),
                span.spanId());
    }

    private String formatMillis(long durationNanos) {
        return String.format(Locale.ROOT, "%.3f", Math.max(durationNanos, 0L) / 1_000_000.0);
    }

    private String parserName(VacancyParser parser) {
        String simpleName = parser.getClass().getSimpleName();
        String suffix = "VacancyParser";

        return simpleName.endsWith(suffix)
                ? simpleName.substring(0, simpleName.length() - suffix.length()).toLowerCase(Locale.ROOT)
                : simpleName.toLowerCase(Locale.ROOT);
    }

    private String fetchHtml(String url) {
        try {
            return htmlFetchService.fetchHtmlBlocking(url);
        } catch (Exception exception) {
            throw new VacancyParseException(
                    "Не удалось загрузить страницу " + url + ": "
                            + rootMessage(exception),
                    exception
            );
        }
    }

    private Vacancy parseHtml(VacancyParser parser, String html, String url) {
        if (html == null || html.isBlank()) {
            throw new VacancyParseException("Сайт вернул пустую страницу: " + url);
        }

        try {
            return parser.parse(html, url);
        } catch (Exception exception) {
            throw new VacancyParseException(
                    "Не удалось разобрать HTML вакансии: " + rootMessage(exception),
                    exception
            );
        }
    }

    private void validateVacancy(Vacancy vacancy, String url) {
        if (vacancy.getTitle() == null || vacancy.getTitle().isBlank()) {
            throw new VacancyParseException(
                    "На странице не найдено название вакансии. "
                            + "Возможно, сайт вернул капчу или изменил разметку: " + url
            );
        }
    }

    /**
     * Парсеров всего два, поэтому последовательный проход по заранее
     * подготовленному списку дешевле parallelStream на общем ForkJoinPool:
     * нет создания задач и синхронизации на каждый разбор.
     */
    private ParserBinding findParser(String url) {
        for (ParserBinding binding : parserBindings) {
            if (binding.parser().supports(url)) {
                return binding;
            }
        }

        throw new IllegalArgumentException(
                "Неподдерживаемый сайт: " + url
                        + ". Поддерживаются career.habr.com и zarplata.ru"
        );
    }

    private String validateUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("URL не должен быть пустым");
        }

        String normalized = url.trim();

        try {
            URI uri = URI.create(normalized);
            String scheme = uri.getScheme();

            if (scheme == null
                    || (!scheme.toLowerCase(Locale.ROOT).equals("http")
                    && !scheme.toLowerCase(Locale.ROOT).equals("https"))) {
                throw new IllegalArgumentException("URL должен начинаться с http:// или https://");
            }

            if (uri.getHost() == null) {
                throw new IllegalArgumentException("В URL не найден домен: " + url);
            }

            return normalized;
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Некорректный URL: " + url);
        }
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;

        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }

        return current.getMessage() == null
                ? current.getClass().getSimpleName()
                : current.getMessage();
    }

    private record ParserBinding(VacancyParser parser, String tag) {
    }
}
