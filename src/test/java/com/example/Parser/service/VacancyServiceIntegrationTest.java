package com.example.Parser.service;

import com.example.Parser.dto.PageResponse;
import com.example.Parser.model.Vacancy;
import com.example.Parser.repository.VacancyRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {
        "parser.answer.in-memory-threshold=0",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Transactional
class VacancyServiceIntegrationTest {

    @Autowired
    private VacancyService vacancyService;

    @Autowired
    private VacancyRepository vacancyRepository;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void createsIndexesForFilterAndSortColumns() throws SQLException {
        Map<String, Set<String>> indexes = readIndexes();

        assertTrue(indexes.getOrDefault("idx_vacancy_city", Set.of()).contains("city"));
        assertTrue(indexes.getOrDefault("idx_vacancy_company", Set.of()).contains("company"));
        assertTrue(indexes.getOrDefault("idx_vacancy_title", Set.of()).contains("title"));
        assertTrue(indexes.getOrDefault("idx_vacancy_publication_date", Set.of())
                .contains("publication_date"));
        assertTrue(indexes.getOrDefault("idx_vacancy_salary_value", Set.of())
                .contains("salary_value"));
    }

    @Test
    void filtersSortsAndPaginatesInDatabaseCaseInsensitively() {
        seedVacancies();
        entityManager.clear();

        PageResponse<Vacancy> firstPage = vacancyService.getAnswer(
                0, 2, "title", "asc", "москва", null, null
        );

        assertEquals(3, firstPage.totalElements());
        assertEquals(2, firstPage.totalPages());
        assertEquals(2, firstPage.content().size());
        assertEquals("100% Remote", firstPage.content().get(0).getTitle());
        assertEquals("Java Developer", firstPage.content().get(1).getTitle());
        assertEquals(Map.of("city", "москва"), firstPage.filters());

        PageResponse<Vacancy> companyFiltered = vacancyService.getAnswer(
                0, 10, "salary", "desc", null, "ACME", null
        );

        assertEquals(3, companyFiltered.totalElements());
        assertEquals(
                List.of("100% Remote", "Java Developer", "Java Team Lead"),
                companyFiltered.content().stream().map(Vacancy::getTitle).toList()
        );

        PageResponse<Vacancy> salaryDesc = vacancyService.getAnswer(
                0, 10, "salary", "desc", "Москва", null, null
        );

        assertEquals(3, salaryDesc.totalElements());
        assertNull(salaryDesc.content().get(0).getSalary());
        assertEquals("100% Remote", salaryDesc.content().get(0).getTitle());
        assertEquals("Java Developer", salaryDesc.content().get(1).getTitle());
        assertEquals("Java Team Lead", salaryDesc.content().get(2).getTitle());

        PageResponse<Vacancy> salaryAsc = vacancyService.getAnswer(
                0, 10, "salary", "asc", "Москва", null, null
        );

        assertEquals(3, salaryAsc.totalElements());
        assertEquals("Java Team Lead", salaryAsc.content().get(0).getTitle());
        assertEquals("Java Developer", salaryAsc.content().get(1).getTitle());
        assertEquals("100% Remote", salaryAsc.content().get(2).getTitle());
        assertNull(salaryAsc.content().get(2).getSalary());
    }

    @Test
    void treatsSqlWildcardsInFiltersLiterally() {
        vacancyRepository.saveAllAndFlush(List.of(
                vacancy("100% Remote", "Acme", "от 100 000 ₽", "Москва", "2026-01-10", "wild-1"),
                vacancy("Java_Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-11", "wild-2"),
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-12", "wild-3")
        ));
        entityManager.clear();

        PageResponse<Vacancy> percent = vacancyService.getAnswer(
                0, 10, "id", "asc", null, null, "%"
        );
        PageResponse<Vacancy> underscore = vacancyService.getAnswer(
                0, 10, "id", "asc", null, null, "_"
        );

        assertEquals(1, percent.totalElements());
        assertEquals("100% Remote", percent.content().getFirst().getTitle());
        assertEquals(1, underscore.totalElements());
        assertEquals("Java_Developer", underscore.content().getFirst().getTitle());
    }

    @Test
    void upsertUpdatesExistingRowUsingSelectAndUpdate() {
        Vacancy existing = vacancyRepository.saveAndFlush(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10", "upsert-update")
        );
        entityManager.clear();
        Statistics statistics = statistics();
        statistics.clear();

        Vacancy parsed = new Vacancy(
                "Java Team Lead",
                "Acme 2",
                "от 250 000 ₽",
                "Новые требования",
                "Санкт-Петербург",
                "2026-03-01",
                existing.getUrl()
        );

        Vacancy updated = vacancyService.upsert(parsed);
        entityManager.flush();

        assertEquals(existing.getId(), updated.getId());
        assertEquals(2L, statistics.getPrepareStatementCount());

        entityManager.clear();
        Vacancy reloaded = vacancyRepository.findById(existing.getId()).orElseThrow();

        assertEquals("Java Team Lead", reloaded.getTitle());
        assertEquals("Acme 2", reloaded.getCompany());
        assertEquals("от 250 000 ₽", reloaded.getSalary());
        assertEquals(250000L, reloaded.getSalaryValue());
        assertEquals("Санкт-Петербург", reloaded.getCity());
        assertEquals("2026-03-01", reloaded.getPublicationDate());
    }

    @Test
    void upsertInsertsNewRowUsingSelectAndInsert() {
        Statistics statistics = statistics();
        statistics.clear();

        Vacancy created = vacancyService.upsert(
                vacancy("System Analyst", "Neolant", "от 150 000 ₽", "Москва", "2026-02-10", "upsert-insert")
        );
        entityManager.flush();

        assertNotNull(created.getId());
        assertEquals(2L, statistics.getPrepareStatementCount());

        entityManager.clear();
        Vacancy reloaded = vacancyRepository.findById(created.getId()).orElseThrow();

        assertEquals(150000L, reloaded.getSalaryValue());
    }

    private void seedVacancies() {
        vacancyRepository.saveAllAndFlush(List.of(
                vacancy("Java Developer", "Acme", "от 100 000 ₽", "Москва", "2026-01-10", "seed-1"),
                vacancy("System Analyst", "Neolant", "от 150 000 до 250 000 ₽", "Калининград", "2026-02-10", "seed-2"),
                vacancy("Java Team Lead", "Acme", "до 90 000 ₽", "Москва", "2025-12-01", "seed-3"),
                vacancy("100% Remote", "Acme", null, "Москва", "2026-03-01", "seed-4"),
                vacancy("Python Developer", "Other", "от 120 000 ₽", "Казань", "2026-03-05", "seed-5")
        ));
    }

    private Map<String, Set<String>> readIndexes() throws SQLException {
        Map<String, Set<String>> indexes = new HashMap<>();

        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();

            for (String schema : new String[]{"PUBLIC", null}) {
                try (ResultSet resultSet = metaData.getIndexInfo(
                        null,
                        schema,
                        "VACANCIES",
                        false,
                        false
                )) {
                    while (resultSet.next()) {
                        String indexName = resultSet.getString("INDEX_NAME");
                        String columnName = resultSet.getString("COLUMN_NAME");

                        if (indexName != null && columnName != null) {
                            indexes.computeIfAbsent(
                                    indexName.toLowerCase(),
                                    key -> new HashSet<>()
                            ).add(columnName.toLowerCase());
                        }
                    }
                }

                if (!indexes.isEmpty()) {
                    break;
                }
            }
        }

        return indexes;
    }

    private Statistics statistics() {
        SessionFactory sessionFactory = entityManagerFactory.unwrap(SessionFactory.class);
        return sessionFactory.getStatistics();
    }

    private Vacancy vacancy(
            String title,
            String company,
            String salary,
            String city,
            String publicationDate,
            String slug
    ) {
        return new Vacancy(
                title,
                company,
                salary,
                "Требования",
                city,
                publicationDate,
                "https://example.com/vacancies/" + slug
        );
    }
}
