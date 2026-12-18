package com.example.Parser.service;

import com.example.Parser.dto.PageResponse;
import com.example.Parser.metrics.ParserMetrics;
import com.example.Parser.model.Vacancy;
import com.example.Parser.repository.VacancyRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VacancyServiceTest {

    @Mock
    private VacancyRepository vacancyRepository;

    private SimpleMeterRegistry meterRegistry;
    private VacancyService vacancyService;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        vacancyService = new VacancyService(
                vacancyRepository,
                new ParserMetrics(meterRegistry),
                2000
        );
    }

    @Test
    void filtersByCityAndPaginatesAfterParallelStream() {
        when(vacancyRepository.count()).thenReturn(3L);
        when(vacancyRepository.findAll()).thenReturn(List.of(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10"),
                vacancy("System Analyst", "Neolant", "от 150 000 ₽", "Калининград", "2026-02-10"),
                vacancy("Java Team Lead", "Acme", "от 200 000 ₽", "Москва", "2025-12-01")
        ));

        PageResponse<Vacancy> response = vacancyService.getAnswer(
                0, 1, "title", "asc", "Москва", null, null
        );

        assertEquals(2, response.totalElements());
        assertEquals(2, response.totalPages());
        assertEquals(1, response.content().size());
        assertEquals("Java Developer", response.content().getFirst().getTitle());
        assertEquals(Map.of("city", "Москва"), response.filters());
        assertEquals(1.0, counter("memory"));
        verify(vacancyRepository, never()).findAll(any(Specification.class), any(Pageable.class));
    }

    @Test
    void filtersByCompanyIgnoreCaseAndSortsBySalaryDescending() {
        when(vacancyRepository.count()).thenReturn(3L);
        when(vacancyRepository.findAll()).thenReturn(List.of(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10"),
                vacancy("System Analyst", "Neolant", "от 150 000 ₽", "Калининград", "2026-02-10"),
                vacancy("Java Team Lead", "Acme", "от 200 000 ₽", "Москва", "2025-12-01")
        ));

        PageResponse<Vacancy> response = vacancyService.getAnswer(
                0, 10, "salary", "desc", null, "acme", null
        );

        assertEquals(2, response.totalElements());
        assertEquals("Java Team Lead", response.content().get(0).getTitle());
        assertEquals("Java Developer", response.content().get(1).getTitle());
        assertEquals(Map.of("company", "acme"), response.filters());
    }

    @Test
    void returnsEmptyPageWhenNothingMatches() {
        when(vacancyRepository.count()).thenReturn(1L);
        when(vacancyRepository.findAll()).thenReturn(List.of(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10")
        ));

        PageResponse<Vacancy> response = vacancyService.getAnswer(
                0, 10, "publicationDate", "desc", null, null, "Python"
        );

        assertEquals(0, response.totalElements());
        assertEquals(0, response.totalPages());
        assertTrue(response.content().isEmpty());
    }

    @Test
    void normalizesNegativePageAndTooSmallSize() {
        when(vacancyRepository.count()).thenReturn(1L);
        when(vacancyRepository.findAll()).thenReturn(List.of(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10")
        ));

        PageResponse<Vacancy> response = vacancyService.getAnswer(
                -5, 0, "unknown", "asc", null, null, null
        );

        assertEquals(0, response.page());
        assertEquals(1, response.size());
        assertEquals(1, response.totalElements());
        assertEquals("publicationDate", response.sortBy());
    }

    @Test
    void usesDatabasePagingWhenTableIsLargerThanThreshold() {
        when(vacancyRepository.count()).thenReturn(5000L);
        Pageable pageable = PageRequest.of(0, 2);
        List<Vacancy> content = List.of(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10"),
                vacancy("System Analyst", "Neolant", "от 150 000 ₽", "Москва", "2026-02-10")
        );
        when(vacancyRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(content, pageable, 5000));

        PageResponse<Vacancy> response = vacancyService.getAnswer(
                0, 2, "salary", "desc", "Москва", "Acme", null
        );

        assertEquals(5000, response.totalElements());
        assertEquals(2500, response.totalPages());
        assertEquals(2, response.content().size());
        assertEquals(Map.of("city", "Москва", "company", "Acme"), response.filters());
        assertEquals(1.0, counter("database"));
        verify(vacancyRepository, never()).findAll();

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(vacancyRepository).findAll(any(Specification.class), captor.capture());
        Sort.Order primary = captor.getValue().getSort().getOrderFor("salaryValue");
        assertEquals(Sort.Direction.DESC, primary.getDirection());
        assertEquals(Sort.NullHandling.NULLS_FIRST, primary.getNullHandling());
        List<Sort.Order> orders = captor.getValue().getSort().stream().toList();
        assertEquals(2, orders.size());
        assertEquals("salaryValue", orders.get(0).getProperty());
        assertEquals("id", orders.get(1).getProperty());
        assertEquals(Sort.Direction.ASC, orders.get(1).getDirection());
    }

    @Test
    void zeroThresholdAlwaysUsesDatabasePathWithoutCountQuery() {
        vacancyService = new VacancyService(
                vacancyRepository,
                new ParserMetrics(meterRegistry),
                0
        );
        when(vacancyRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));

        PageResponse<Vacancy> response = vacancyService.getAnswer(
                0, 10, "publicationDate", "desc", null, null, null
        );

        assertEquals(0, response.totalElements());
        verify(vacancyRepository, never()).count();
        verify(vacancyRepository, never()).findAll();
    }

    @Test
    void upsertCopiesFieldsIntoManagedEntityWithoutMergeAndSave() {
        Vacancy existing = vacancy(
                "Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10"
        );
        existing.setId(42L);
        String url = existing.getUrl();
        when(vacancyRepository.findByUrl(url)).thenReturn(Optional.of(existing));

        Vacancy parsed = new Vacancy(
                "Java Team Lead",
                "Acme 2",
                "от 250 000 ₽",
                "Новые требования",
                "Санкт-Петербург",
                "2026-03-01",
                url
        );

        Vacancy result = vacancyService.upsert(parsed);

        assertSame(existing, result);
        assertEquals("Java Team Lead", existing.getTitle());
        assertEquals("Acme 2", existing.getCompany());
        assertEquals("от 250 000 ₽", existing.getSalary());
        assertEquals(250000L, existing.getSalaryValue());
        assertEquals("Новые требования", existing.getRequirements());
        assertEquals("Санкт-Петербург", existing.getCity());
        assertEquals("2026-03-01", existing.getPublicationDate());
        verify(vacancyRepository, never()).save(any(Vacancy.class));
        assertEquals(1.0, meterRegistry.get("vacancy.db.saved")
                .tag("operation", "update")
                .counter()
                .count());
    }

    @Test
    void cachesTableSizeBetweenAnswerRequests() {
        when(vacancyRepository.count()).thenReturn(5000L);
        when(vacancyRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(invocation -> new PageImpl<>(
                        List.of(),
                        invocation.getArgument(1),
                        5000
                ));

        vacancyService.getAnswer(0, 10, "publicationDate", "desc", null, null, null);
        vacancyService.getAnswer(0, 10, "publicationDate", "desc", null, null, null);

        verify(vacancyRepository, times(1)).count();
        assertEquals(2.0, counter("database"));
    }

    @Test
    void incrementsCachedTableSizeAfterInsert() {
        when(vacancyRepository.count()).thenReturn(2000L);
        when(vacancyRepository.findAll()).thenReturn(List.of());
        when(vacancyRepository.findByUrl("https://example.com/vacancies/new"))
                .thenReturn(Optional.empty());
        when(vacancyRepository.save(any(Vacancy.class))).thenAnswer(invocation -> {
            Vacancy saved = invocation.getArgument(0);
            saved.setId(1L);
            return saved;
        });
        when(vacancyRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(invocation -> new PageImpl<>(
                        List.of(),
                        invocation.getArgument(1),
                        2001
                ));

        vacancyService.getAnswer(0, 10, "publicationDate", "desc", null, null, null);
        Vacancy parsed = vacancy("New Vacancy", "Acme", null, "Москва", "2026-03-01");
        parsed.setUrl("https://example.com/vacancies/new");
        vacancyService.upsert(parsed);
        vacancyService.getAnswer(0, 10, "publicationDate", "desc", null, null, null);

        assertEquals(1.0, counter("memory"));
        assertEquals(1.0, counter("database"));
        verify(vacancyRepository, times(1)).count();
    }

    private double counter(String mode) {
        return meterRegistry.get("vacancy.answer.served")
                .tag("mode", mode)
                .counter()
                .count();
    }

    private Vacancy vacancy(
            String title,
            String company,
            String salary,
            String city,
            String publicationDate
    ) {
        return new Vacancy(
                title,
                company,
                salary,
                "Требования",
                city,
                publicationDate,
                "https://example.com/" + title.replace(' ', '-').toLowerCase()
        );
    }
}
