package com.example.Parser.service;

import com.example.Parser.dto.PageResponse;
import com.example.Parser.metrics.ParserMetrics;
import com.example.Parser.model.Vacancy;
import com.example.Parser.repository.VacancyRepository;
import com.example.Parser.util.TextNormalizer;
import jakarta.persistence.criteria.Predicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class VacancyService {

    private static final int MAX_PAGE_SIZE = 100;

    private final VacancyRepository vacancyRepository;
    private final ParserMetrics parserMetrics;
    private final int inMemoryThreshold;
    private final AtomicLong cachedRowCount = new AtomicLong(-1);

    public VacancyService(
            VacancyRepository vacancyRepository,
            ParserMetrics parserMetrics,
            @Value("${parser.answer.in-memory-threshold:2000}") int inMemoryThreshold
    ) {
        this.vacancyRepository = vacancyRepository;
        this.parserMetrics = parserMetrics;
        this.inMemoryThreshold = Math.max(inMemoryThreshold, 0);
    }

    @Transactional
    public Vacancy save(Vacancy vacancy) {
        String operation = vacancy.getId() == null ? "insert" : "update";
        return persist(vacancy, operation);
    }

    /**
     * Сохраняет новую вакансию или обновляет уже существующую по URL.
     * При обновлении поля копируются в управляемую сущность, найденную
     * в этой же транзакции: Hibernate делает UPDATE по dirty checking
     * без дополнительного SELECT от merge().
     */
    @Transactional
    public Vacancy upsert(Vacancy parsedVacancy) {
        return vacancyRepository.findByUrl(parsedVacancy.getUrl())
                .map(existing -> {
                    copyVacancyFields(parsedVacancy, existing);
                    parserMetrics.vacancySaved("update");
                    return existing;
                })
                .orElseGet(() -> persist(parsedVacancy, "insert"));
    }

    private void copyVacancyFields(Vacancy source, Vacancy target) {
        target.setTitle(source.getTitle());
        target.setCompany(source.getCompany());
        target.setSalary(source.getSalary());
        target.setRequirements(source.getRequirements());
        target.setCity(source.getCity());
        target.setPublicationDate(source.getPublicationDate());
        target.setUrl(source.getUrl());
    }

    private Vacancy persist(Vacancy vacancy, String operation) {
        Vacancy saved = vacancyRepository.save(vacancy);

        if ("insert".equals(operation)) {
            cachedRowCount.updateAndGet(current -> current < 0 ? current : current + 1);
        }

        parserMetrics.vacancySaved(operation);
        return saved;
    }

    @Transactional(readOnly = true)
    public Optional<Vacancy> findById(Long id) {
        return vacancyRepository.findById(id);
    }

    @Transactional(readOnly = true)
    public List<Vacancy> findAll() {
        return vacancyRepository.findAll();
    }

    /**
     * Возвращает страницу вакансий с фильтрами и сортировкой.
     *
     * <p>Для небольших таблиц (до {@code parser.answer.in-memory-threshold})
     * фильтрация и сортировка выполняются через {@code parallelStream} по
     * списку из {@code findAll()} — это сохраняет возможность
     * параллельной обработки на демо-данных. Как только таблица вырастает,
     * запрос уходит в H2: фильтры, сортировка и пагинация выполняются SQL
     * с LIMIT/OFFSET и индексами, поэтому в память попадает только одна
     * страница вместо всей таблицы. Размер таблицы для выбора пути
     * кэшируется и увеличивается при вставке, поэтому {@code count()} не
     * выполняется на каждом запросе.</p>
     */
    @Transactional(readOnly = true)
    public PageResponse<Vacancy> getAnswer(
            int page,
            int size,
            String sortBy,
            String direction,
            String city,
            String company,
            String title
    ) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String safeSortBy = normalizeSortBy(sortBy);
        boolean descending = "desc".equalsIgnoreCase(direction);

        String cityFilter = normalizeFilter(city);
        String companyFilter = normalizeFilter(company);
        String titleFilter = normalizeFilter(title);
        Map<String, String> filters = buildFilters(cityFilter, companyFilter, titleFilter);

        if (useInMemoryPath()) {
            parserMetrics.answerServed("memory");
            return getAnswerInMemory(
                    safePage,
                    safeSize,
                    safeSortBy,
                    descending,
                    cityFilter,
                    companyFilter,
                    titleFilter,
                    filters
            );
        }

        parserMetrics.answerServed("database");
        return getAnswerFromDatabase(
                safePage,
                safeSize,
                safeSortBy,
                descending,
                cityFilter,
                companyFilter,
                titleFilter,
                filters
        );
    }

    private boolean useInMemoryPath() {
        if (inMemoryThreshold <= 0) {
            return false;
        }

        long count = cachedRowCount.get();

        if (count < 0) {
            count = vacancyRepository.count();
            cachedRowCount.set(count);
        }

        return count <= inMemoryThreshold;
    }

    private PageResponse<Vacancy> getAnswerInMemory(
            int safePage,
            int safeSize,
            String safeSortBy,
            boolean descending,
            String cityFilter,
            String companyFilter,
            String titleFilter,
            Map<String, String> filters
    ) {
        String cityNeedle = lower(cityFilter);
        String companyNeedle = lower(companyFilter);
        String titleNeedle = lower(titleFilter);
        Comparator<Vacancy> comparator = comparatorFor(safeSortBy, descending);

        List<Vacancy> filtered = vacancyRepository.findAll()
                .parallelStream()
                .filter(vacancy -> matches(vacancy.getCity(), cityNeedle)
                        && matches(vacancy.getCompany(), companyNeedle)
                        && matches(vacancy.getTitle(), titleNeedle))
                .sorted(comparator)
                .toList();

        long totalElements = filtered.size();
        int totalPages = (int) Math.ceil(totalElements / (double) safeSize);
        long fromLong = (long) safePage * safeSize;
        int from = (int) Math.min(fromLong, totalElements);
        int to = Math.min(from + safeSize, filtered.size());

        return new PageResponse<>(
                filtered.subList(from, to),
                safePage,
                safeSize,
                totalElements,
                totalPages,
                safeSortBy,
                descending ? "desc" : "asc",
                Map.copyOf(filters)
        );
    }

    private PageResponse<Vacancy> getAnswerFromDatabase(
            int safePage,
            int safeSize,
            String safeSortBy,
            boolean descending,
            String cityFilter,
            String companyFilter,
            String titleFilter,
            Map<String, String> filters
    ) {
        Specification<Vacancy> specification = buildSpecification(
                cityFilter,
                companyFilter,
                titleFilter
        );
        Pageable pageable = PageRequest.of(
                safePage,
                safeSize,
                buildSort(safeSortBy, descending)
        );
        Page<Vacancy> pageResult = vacancyRepository.findAll(specification, pageable);

        return new PageResponse<>(
                pageResult.getContent(),
                safePage,
                safeSize,
                pageResult.getTotalElements(),
                pageResult.getTotalPages(),
                safeSortBy,
                descending ? "desc" : "asc",
                Map.copyOf(filters)
        );
    }

    private Specification<Vacancy> buildSpecification(
            String cityFilter,
            String companyFilter,
            String titleFilter
    ) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>(3);

            addContainsPredicate(predicates, criteriaBuilder, root.get("city"), cityFilter);
            addContainsPredicate(predicates, criteriaBuilder, root.get("company"), companyFilter);
            addContainsPredicate(predicates, criteriaBuilder, root.get("title"), titleFilter);

            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private void addContainsPredicate(
            List<Predicate> predicates,
            jakarta.persistence.criteria.CriteriaBuilder criteriaBuilder,
            jakarta.persistence.criteria.Expression<String> column,
            String filter
    ) {
        if (filter == null) {
            return;
        }

        String pattern = "%" + escapeLike(filter.toLowerCase(Locale.ROOT)) + "%";
        predicates.add(criteriaBuilder.like(
                criteriaBuilder.lower(column),
                pattern,
                '\\'
        ));
    }

    private String escapeLike(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /**
     * В памяти null-значения при asc идут последними, а после reversed() —
     * первыми. В SQL задаём тот же порядок явно через NULLS LAST/FIRST.
     */
    private Sort buildSort(String sortBy, boolean descending) {
        Sort.Direction direction = descending
                ? Sort.Direction.DESC
                : Sort.Direction.ASC;

        Sort.Order primary = switch (sortBy) {
            case "id" -> order("id", direction, descending, false);
            case "title" -> order("title", direction, descending, true);
            case "company" -> order("company", direction, descending, true);
            case "salary" -> order("salaryValue", direction, descending, false);
            case "city" -> order("city", direction, descending, true);
            default -> order("publicationDate", direction, descending, false);
        };

        if ("id".equals(sortBy)) {
            return Sort.by(primary);
        }

        return Sort.by(primary, Sort.Order.asc("id"));
    }

    private Sort.Order order(
            String property,
            Sort.Direction direction,
            boolean descending,
            boolean ignoreCase
    ) {
        Sort.Order order = Sort.Order.by(property).with(direction);

        if (ignoreCase) {
            order = order.ignoreCase();
        }

        return descending ? order.nullsFirst() : order.nullsLast();
    }

    private Map<String, String> buildFilters(
            String cityFilter,
            String companyFilter,
            String titleFilter
    ) {
        Map<String, String> filters = new LinkedHashMap<>();

        if (cityFilter != null) {
            filters.put("city", cityFilter);
        }

        if (companyFilter != null) {
            filters.put("company", companyFilter);
        }

        if (titleFilter != null) {
            filters.put("title", titleFilter);
        }

        return filters;
    }

    private String normalizeFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        String normalized = TextNormalizer.collapseWhitespace(value);
        return normalized.isEmpty() ? null : normalized;
    }

    private String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private boolean matches(String value, String lowerFilter) {
        if (lowerFilter == null) {
            return true;
        }

        return value != null
                && value.toLowerCase(Locale.ROOT).contains(lowerFilter);
    }

    private String normalizeSortBy(String sortBy) {
        if (sortBy == null || sortBy.isBlank()) {
            return "publicationDate";
        }

        String normalized = sortBy.toLowerCase(Locale.ROOT);

        return switch (normalized) {
            case "id", "title", "company", "salary", "city" -> normalized;
            case "publicationdate", "date" -> "publicationDate";
            default -> "publicationDate";
        };
    }

    private Comparator<Vacancy> comparatorFor(String sortBy, boolean descending) {
        Comparator<Vacancy> comparator = switch (sortBy) {
            case "id" -> Comparator.comparing(
                    Vacancy::getId,
                    Comparator.nullsLast(Comparator.naturalOrder())
            );
            case "title" -> Comparator.comparing(
                    Vacancy::getTitle,
                    Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)
            );
            case "company" -> Comparator.comparing(
                    Vacancy::getCompany,
                    Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)
            );
            case "salary" -> Comparator.comparing(
                    Vacancy::getSalaryValue,
                    Comparator.nullsLast(Comparator.naturalOrder())
            );
            case "city" -> Comparator.comparing(
                    Vacancy::getCity,
                    Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)
            );
            default -> Comparator.comparing(
                    Vacancy::getPublicationDate,
                    Comparator.nullsLast(Comparator.naturalOrder())
            );
        };

        return descending ? comparator.reversed() : comparator;
    }
}
