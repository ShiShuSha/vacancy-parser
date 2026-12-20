package com.example.Parser.controller;

import com.example.Parser.dto.PageResponse;
import com.example.Parser.model.Vacancy;
import com.example.Parser.service.VacancyService;
import com.example.Parser.tracing.ParserTracing;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AnswerController {

    private final VacancyService vacancyService;
    private final ParserTracing parsingTracer;

    public AnswerController(VacancyService vacancyService, ParserTracing parsingTracer) {
        this.vacancyService = vacancyService;
        this.parsingTracer = parsingTracer;
    }

    /**
     * Получение результатов из H2 с фильтрацией, пагинацией и сортировкой.
     * Вокруг вызова сервиса создаётся спан {@code vacancy.answer} с параметрами
     * запроса и размером выдачи — он виден в Jaeger как дочерний к HTTP-спану.
     */
    @GetMapping("/answer")
    public PageResponse<Vacancy> answer(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "publicationDate") String sortBy,
            @RequestParam(defaultValue = "desc") String direction,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String company,
            @RequestParam(required = false) String title
    ) {
        try (ParserTracing.SpanScope span = parsingTracer.startSpan("vacancy.answer")) {
            span.tag("vacancy.answer.page", Math.max(page, 0));
            span.tag("vacancy.answer.size", Math.max(size, 1));
            span.tag("vacancy.answer.sort_by", blankToNull(sortBy));
            span.tag("vacancy.answer.direction", blankToNull(direction));
            span.tag("vacancy.answer.filter.city", blankToNull(city));
            span.tag("vacancy.answer.filter.company", blankToNull(company));
            span.tag("vacancy.answer.filter.title", blankToNull(title));

            try {
                PageResponse<Vacancy> response = vacancyService.getAnswer(
                        page,
                        size,
                        sortBy,
                        direction,
                        city,
                        company,
                        title
                );
                span.tag("vacancy.answer.total", response.totalElements());
                span.tag("vacancy.answer.returned", response.content().size());
                return response;
            } catch (RuntimeException exception) {
                span.error(exception);
                throw exception;
            }
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
