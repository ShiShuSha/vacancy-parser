# Проверка проекта по официальным критериям оценивания

- **Дата:** 2026-12-18
- **Ветка:** `feature/step1-micrometer-prometheus-grafana`
- **Проверяемый этап:** Шаги 1–4 (OpenTelemetry и bounded contexts — Шаг 5, не начат)

Документ фиксирует соответствие проекта официальной таблице критериев (максимум
40 баллов: 5 + 7 + 12 + 16). Актуальные артефакты Шага 4 подтверждают закрытие
критерия 2 (индексы) и сохранение результатов предыдущих шагов.

## 1. Официальные критерии оценивания

| № | Критерий | Баллы | Что сделано | Подтверждение | Статус |
|---|---|---:|---|---|---|
| 1 | Подключение Spring Boot Actuator и обзор основных метрик (health, info, metrics). Анализ метрик: получение и интерпретация thread dump (`/actuator/threaddump`) и HTTP-запросов (`/actuator/http.server.requests`) | 5 | `spring-boot-starter-actuator`, открыты `health`, `info`, `metrics`, `prometheus`, `threaddump`, `heapdump`; `http.server.requests` с percentile-гистограммой; thread dumps сняты и разобраны | `application.properties`; `README.md` (Шаг 1); `docs/step2/thread-dump-load-1.txt`, `thread-dump-load-2.txt`; `docs/step2/report.md`; `docs/step4/prometheus-metrics.txt` (`http_server_requests_seconds_count`) | ✅ |
| 2 | Интеграция с Prometheus и визуализация метрик в Grafana (micrometer-registry-prometheus, дашборд). Замер пропускной способности (throughput) и задержки (latency) реального эндпоинта с помощью JMeter. Корректное использование транзакций `@Transactional`. Выставленные индексы на таблицу | 7 | `micrometer-registry-prometheus`, `monitoring/docker-compose.yml` (Prometheus + Grafana), дашборд на 18 панелей; JMeter-планы `load-tests/step3-read.jmx`, `step3-parse.jmx` и прогон Шага 4; `@Transactional` в `VacancyService` (`upsert`, `getAnswer(readOnly = true)`); 5 новых индексов в `Vacancy` (всего 6 с уникальным по `url`) | `docs/step4/load-summary.md`; `docs/step4/report.md`; скриншоты `docs/screenshots/`; `monitoring/grafana/dashboards/vacancy-parser.json`; `VacancyServiceIntegrationTest.createsIndexesForFilterAndSortColumns()`, `upsert*` тесты; `docs/step4/prometheus-metrics.txt` | ✅ |
| 3 | Создание и экспозиция кастомных метрик Micrometer (счётчик обработанных задач, гистограмма времени выполнения). Написание и запуск JMH-бенчмарков для сравнения производительности многопоточных решений. Анализ использования GC. Графики из Grafana | 12 | `ParserMetrics`: счётчики разборов/записей/режима чтения, таймеры и гистограммы этапов `fetch`/`html`/`persist`, gauge пула и активных разборов; `ParsingStrategiesBenchmark` (`for`/`Stream`/`parallelStream`); анализ GC, heap, JFR и MAT на Шагах 3–4; дашборд Grafana и SVG-график heap | `docs/step2/jmh-results.txt`, `docs/step2/jmh-summary.md`; `docs/step3/gc-summary.md`, `docs/step3/jfr-alloc-stacks.md`, `docs/step3/mat-summary.md`; `docs/step4/gc-summary.md`, `docs/step4/heap-growth.md`, `docs/step4/jfr-alloc-stacks.md`, `docs/step4/memory-timeline.svg`; `docs/step4/prometheus-metrics.txt` | ✅ |
| 4 | Настройка распределённого трейсинга и логирования с OpenTelemetry. Анализ алгоритмической сложности критических участков кода: обоснование выбора структур данных/алгоритмов (например, `ConcurrentHashMap` вместо synchronized map, O(n) vs O(log n)) с примером и пояснением. Применение принципов микросервисной архитектуры с выделением bounded contexts | 16 | Планируется на Шаге 5 | — | ⏳ не начат |

**Итого на текущем этапе:** критерии 1–3 закрыты — **5 + 7 + 12 = 24 из 40
баллов**. Критерий 4 (16 баллов) относится к Шагу 5 и сознательно не
заявляется выполненным.

## 2. Проверка требований Шага 4

По заданию требовалось найти и исправить деградацию производительности:
N+1/повторные запросы, отсутствие индексов, частые аллокации, синхронизацию
потоков.

| Требование | Что сделано | Где смотреть | Статус |
|---|---|---|---|
| Повторные (N+1) запросы к БД | `/answer` выше порога 2000 строк переведён на `Specification` + `Pageable` с SQL-фильтрами, сортировкой и пагинацией; размер таблицы кэшируется в `AtomicLong`; `upsert` обновляет управляемую сущность без `merge()`; интеграционные тесты фиксируют 2 prepared statement на upsert; выбор парсера последовательный, без `parallelStream` | `docs/step4/report.md` (раздел 2.1); `VacancyServiceTest`, `VacancyServiceIntegrationTest` | ✅ |
| Отсутствие индексов | В `Vacancy` добавлены `idx_vacancy_city`, `idx_vacancy_company`, `idx_vacancy_title`, `idx_vacancy_publication_date`, `idx_vacancy_salary_value`; поле `salary_value` заполняется в конструкторе/сеттере/`@PrePersist`/`@PreUpdate` и скрыто из JSON; индексы проверены через JDBC `DatabaseMetaData` | `Vacancy.java`, `VacancyServiceIntegrationTest.createsIndexesForFilterAndSortColumns()`, `docs/step4/report.md` (раздел 2.2) | ✅ |
| Частые аллокации объектов | Устранено полное гидрирование таблицы на чтении; карта задач ограничивается при `max-count=1000`; метрики кэшируются; убраны regex/`NumberFormat`/`String.formatted()` на горячем пути; `salaryValue` вычисляется один раз; горячие `log.info` переведены в `debug`; keep-alive Tomcat 10000 | `docs/step4/report.md` (раздел 2.3); `docs/step4/load-summary.md`, `gc-summary.md`, `heap-growth.md`, `jfr-alloc-stacks.md` | ✅ |
| Синхронизация потоков | Убран `ReentrantLock` из `ParseHistoryService` (единственный писатель — демон-поток); добавлен CAS-флаг `trimming` и `enforceJobLimit()`; `AtomicLong` для размера таблицы; кэши метров через `ConcurrentHashMap` + `putIfAbsent`; неизменяемый список `ParserBinding` | `docs/step4/report.md` (раздел 2.4); `ParseHistoryServiceTest`, `ParseJobServiceTest.capsJobsMapWithoutWaitingForScheduledCleanup()`, `ParserMetricsTest.reusesCachedMetersAcrossRepeatedCalls()` | ✅ |
| Подтверждение до/после | Тот же стенд и те же JMeter-планы, что на Шаге 3: `read-after-growth` 87,92 → 18 529,52 req/s, avg 209,25 → 0,96 мс, реальные Full GC 214 → 0, паузы 52,48% → 2,63%, live heap 83,59 → 57,96 МБ при росте базы 25 647 → 31 923 строки | `docs/step4/report.md`, `docs/step4/load-summary.md`, `docs/step4/gc-summary.md`, `docs/step4/heap-growth.md`, `docs/step4/memory-timeline.svg` | ✅ |
| Новая метрика и Grafana | `vacancy.answer.served` (`vacancy_answer_served_total{mode}`); панели 17–18 в дашборде; значения 160 829 `memory` и 554 887 `database` в scrape | `ParserMetrics.java`, `monitoring/grafana/dashboards/vacancy-parser.json`, `docs/step4/prometheus-metrics.txt` | ✅ |
| Воспроизводимость | `scripts/step4_performance_analysis.py` (полный прогон и генерация сводок, SVG, JFR-таблиц), `scripts/plot_step4_memory.py`, `scripts/jfr_alloc_stacks.py --jfr-dir diagnostics/step4` | `docs/step4/report.md` (раздел 7) | ✅ |

## 3. Тесты и сборка

```powershell
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package
```

- `mvnw.cmd test` — **31 тест, 0 ошибок, 0 пропусков, BUILD SUCCESS**:
  `VacancyParserTest` (5), `VacancyServiceTest` (9),
  `VacancyServiceIntegrationTest` (5), `ParseJobTest` (4),
  `ParseJobServiceTest` (3), `ParseHistoryServiceTest` (1),
  `ParserMetricsTest` (3), `ParserApplicationTests` (1).
- `mvnw.cmd -q -DskipTests package` — успешно, собран
  `target/Parser-0.0.1-SNAPSHOT.jar`.
- Smoke-проверка: реальные страницы Habr Career (`1000170300`, `1000168362`) и
  Zarplata.ru (`138963182`) разобраны с `200 OK`; `/answer` возвращает
  сохранённые записи; `/actuator/prometheus` содержит
  `vacancy_answer_served_total` и `vacancy_parses_total`.

## 4. Ограничения и честные оговорки

- SQL-фильтры по `city`/`company`/`title` ищут подстроку через
  `lower(column) LIKE '%...%'`; ведущий `%` не использует B-tree-индексы.
  Индексы проверены и помогают сортировке/пагинации по `publication_date` и
  `salary_value`; для подстрокового поиска в больших таблицах нужен
  полнотекстовый/триграммный индекс.
- Порог `parser.answer.in-memory-threshold=2000` оставляет путь
  `findAll().parallelStream()` для небольших таблиц; `read-before-growth`
  (1 550 строк) по-прежнему даёт ~1 234 Young GC/мин и 5,9% пауз.
- `Page` выполняет `count(*)` на каждый запрос страницы (2 SQL-запроса на
  страницу — константа, не N+1); `cachedRowCount` обновляется вставками через
  `VacancyService`, внешние вставки в обход сервиса могут его рассинхронизировать.
- Стенд локальный: HTML-стаб, H2 in-memory, `-Xmx256m`, один JVM; реальные
  сетевые задержки и дисковый I/O не измеряются.
- JFR-веса TLAB искажают доли по объёму; выводы сделаны по количеству сэмплов и
  GC-логу.
- Шаг 5 (OpenTelemetry/Jaeger, анализ сложности, bounded contexts) не начат,
  критерий 4 официальной таблицы не заявляется выполненным.

## 5. Итог

Шаги 1–4 выполнены и подтверждены артефактами и тестами. Официальные критерии
1–3 (24 из 40 баллов) закрыты, включая выставленные индексы и корректные
`@Transactional`. Критерий 4 (16 баллов) остаётся на Шаг 5.
