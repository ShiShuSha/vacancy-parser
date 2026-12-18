package com.example.Parser.service;

import com.example.Parser.exception.VacancyParseException;
import com.example.Parser.metrics.ParserMetrics;
import com.example.Parser.model.Vacancy;
import com.example.Parser.parser.VacancyParser;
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

    public VacancyParsingService(
            List<VacancyParser> parsers,
            HtmlFetchService htmlFetchService,
            VacancyService vacancyService,
            ParserMetrics parserMetrics
    ) {
        this.parserBindings = parsers.stream()
                .map(parser -> new ParserBinding(parser, parserName(parser)))
                .toList();
        this.htmlFetchService = htmlFetchService;
        this.vacancyService = vacancyService;
        this.parserMetrics = parserMetrics;
    }

    /**
     * Полный цикл: проверить URL, получить HTML в память, выбрать парсер,
     * извлечь данные и сохранить/обновить вакансию в H2.
     * Метод выполняется в потоке кастомного ExecutorService.
     */
    public Vacancy parseAndSave(String url) {
        long startedAt = System.nanoTime();
        String parserTag = "unknown";
        String result = "error";
        parserMetrics.parseStarted();

        try {
            String normalizedUrl = validateUrl(url);
            ParserBinding binding = findParser(normalizedUrl);
            VacancyParser parser = binding.parser();
            parserTag = binding.tag();

            log.debug("Начинаю разбор {} парсером {}", normalizedUrl, parser.getClass().getSimpleName());

            long stageStarted = System.nanoTime();
            String html;

            try {
                html = fetchHtml(normalizedUrl);
            } finally {
                parserMetrics.stageFinished(FETCH_STAGE, System.nanoTime() - stageStarted);
            }

            stageStarted = System.nanoTime();
            Vacancy vacancy;

            try {
                vacancy = parseHtml(parser, html, normalizedUrl);
            } finally {
                parserMetrics.stageFinished(HTML_STAGE, System.nanoTime() - stageStarted);
            }

            validateVacancy(vacancy, normalizedUrl);

            stageStarted = System.nanoTime();
            Vacancy saved;

            try {
                saved = vacancyService.upsert(vacancy);
            } finally {
                parserMetrics.stageFinished(PERSIST_STAGE, System.nanoTime() - stageStarted);
            }

            result = "success";
            log.debug("Вакансия сохранена: id={}, title={}", saved.getId(), saved.getTitle());
            return saved;
        } finally {
            parserMetrics.parseFinished(parserTag, result, System.nanoTime() - startedAt);
        }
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
