# Проверка проекта по официальным критериям оценивания

- **Дата:** 2026-12-20
- **Ветка:** `feature/step1-micrometer-prometheus-grafana`
- **Проверяемый этап:** Шаги 1–5 (все критерии, включая OpenTelemetry, анализ сложности и bounded contexts)

Документ фиксирует соответствие проекта официальной таблице критериев (максимум
40 баллов: 5 + 7 + 12 + 16). Шаг 5 закрывает критерий 4; артефакты предыдущих
шагов сохранены и перепроверены на текущей сборке.

## 1. Официальные критерии оценивания

| № | Критерий | Баллы | Что сделано | Подтверждение | Статус |
|---|---|---:|---|---|---|
| 1 | Подключение Spring Boot Actuator и обзор основных метрик (health, info, metrics). Анализ метрик: получение и интерпретация thread dump (`/actuator/threaddump`) и HTTP-запросов (`/actuator/http.server.requests`) | 5 | `spring-boot-starter-actuator`, открыты `health`, `info`, `metrics`, `prometheus`, `threaddump`, `heapdump`; `http.server.requests` с percentile-гистограммой; thread dumps сняты и разобраны; снят и разобран срез `http.server.requests` по URI (`COUNT`/`TOTAL_TIME`/`MAX`, теги `uri`/`status`/`outcome`); кириллица в `info.app.description` исправлена Unicode-экранированием | `application.properties`; `README.md` (Шаг 1, «HTTP-запросы и thread dump»); `docs/step5/actuator-check.txt`; `docs/step2/thread-dump-load-1.txt`, `thread-dump-load-2.txt`; `docs/step2/report.md`; `docs/step5/prometheus-metrics-excerpt.txt` (`http_server_requests_seconds_count`) | ✅ |
| 2 | Интеграция с Prometheus и визуализация метрик в Grafana (micrometer-registry-prometheus, дашборд). Замер пропускной способности (throughput) и задержки (latency) реального эндпоинта с помощью JMeter. Корректное использование транзакций `@Transactional`. Выставленные индексы на таблицу | 7 | `micrometer-registry-prometheus`, `monitoring/docker-compose.yml` (Prometheus + Grafana + Jaeger), дашборд на 18 панелей; JMeter-планы `load-tests/step3-read.jmx`, `step3-parse.jmx` и прогон Шага 4; `@Transactional` в `VacancyService` (`upsert`, `getAnswer(readOnly = true)`); 5 новых индексов в `Vacancy` (всего 6 с уникальным по `url`) | `docs/step4/load-summary.md`; `docs/step4/report.md`; скриншоты `docs/screenshots/`; `monitoring/grafana/dashboards/vacancy-parser.json`; `VacancyServiceIntegrationTest.createsIndexesForFilterAndSortColumns()`, `upsert*` тесты; `docs/step4/prometheus-metrics.txt`; `docs/step5/prometheus-metrics-excerpt.txt` | ✅ |
| 3 | Создание и экспозиция кастомных метрик Micrometer (счётчик обработанных задач, гистограмма времени выполнения). Написание и запуск JMH-бенчмарков для сравнения производительности многопоточных решений. Анализ использования GC. Графики из Grafana | 12 | `ParserMetrics`: счётчики разборов/записей/режима чтения, таймеры и гистограммы этапов `fetch`/`html`/`persist`, gauge пула и активных разборов; `ParsingStrategiesBenchmark` (`for`/`Stream`/`parallelStream`); анализ GC, heap, JFR и MAT на Шагах 3–4; дашборд Grafana и SVG-график heap; метрики этапов продолжает заполнять `VacancyParsingService` вместе с трейсингом | `docs/step2/jmh-results.txt`, `docs/step2/jmh-summary.md`; `docs/step3/gc-summary.md`, `docs/step3/jfr-alloc-stacks.md`, `docs/step3/mat-summary.md`; `docs/step4/gc-summary.md`, `docs/step4/heap-growth.md`, `docs/step4/jfr-alloc-stacks.md`, `docs/step4/memory-timeline.svg`; `docs/step4/prometheus-metrics.txt`; `docs/step5/prometheus-metrics-excerpt.txt` | ✅ |
| 4 | Настройка распределённого трейсинга и логирования с OpenTelemetry. Анализ алгоритмической сложности критических участков кода: обоснование выбора структур данных/алгоритмов (например, `ConcurrentHashMap` вместо synchronized map, O(n) vs O(log n)) с примером и пояснением. Применение принципов микросервисной архитектуры с выделением bounded contexts | 16 | OpenTelemetry через Micrometer Tracing (`micrometer-tracing-bridge-otel`, `opentelemetry-exporter-otlp`), экспорт OTLP HTTP в Jaeger v2; авто-спаны HTTP/WebClient/`@Scheduled` и кастомные спаны `vacancy.parse`/`fetch`/`html`/`persist`/`answer`; проброс контекста в пул (`ContextExecutorService.wrap`); логи времени этапов с `traceId`/`spanId` из MDC; 10 трейсов, 10 SVG-диаграмм и скриншоты Jaeger; анализ сложности (`ConcurrentHashMap`, `O(n)` vs `O(log n)` на примере `/answer`); 7 bounded contexts и контракты между ними | `pom.xml`; `application.properties`; `tracing/ParserTracing.java`; `service/VacancyParsingService.java`; `controller/AnswerController.java`; `config/ExecutorConfig.java`, `WebClientConfig.java`; `monitoring/docker-compose.yml`; `docs/step5/report.md`; `docs/step5/trace-spans.md`; `docs/step5/traces/*.json`; `docs/step5/diagrams/*.svg`; `docs/step5/logs-excerpt.txt`; `docs/screenshots/step5-jaeger-*.png`; `docs/step5/complexity-analysis.md`; `docs/step5/bounded-contexts.md`; `ParserTracingTest` (4 теста) | ✅ |

**Итого: 5 + 7 + 12 + 16 = 40 из 40 баллов.** Все четыре критерия закрыты и
подтверждены артефактами, тестами и реальными запросами к приложению.

## 2. Проверка требований Шага 5

| Требование | Что сделано | Где смотреть | Статус |
|---|---|---|---|
| Распределённый трейсинг OpenTelemetry | Подключены `spring-boot-micrometer-tracing-opentelemetry`, `micrometer-tracing-bridge-otel`, `opentelemetry-exporter-otlp`; экспорт по OTLP HTTP на `http://localhost:4318/v1/traces`; sampling `1.0` для демонстрации; `WebClient` с `ObservationRegistry`; `ContextExecutorService.wrap` для пула | `pom.xml`; `application.properties`; `WebClientConfig.java`; `ExecutorConfig.java`; `docs/step5/report.md` (разделы 1–2) | ✅ |
| Спаны этапов парсинга и запросов | `vacancy.parse` → `vacancy.fetch` (+ дочерний `http get`) / `vacancy.html` / `vacancy.persist`; события `url-validated`, `fetched`, `parsed`, `vacancy-validated`, `persisted`; теги `vacancy.parser`, `vacancy.url`, `vacancy.html.size`, `vacancy.title`, `vacancy.id`; `vacancy.answer` с параметрами и размерами выдачи; спаны `@Scheduled` и HTTP-спаны автоматически | `ParserTracing.java`; `VacancyParsingService.java`; `AnswerController.java`; `docs/step5/trace-spans.md` | ✅ |
| Логирование времени каждого этапа | INFO-логи «Этап fetch/html/persist завершён за … мс» в `finally` (фиксируются и при ошибке) и итоговый лог «Разбор завершён: … total=… (fetch=…, html=…, persist=…)»; `traceId`/`spanId` в MDC через `logging.pattern.correlation` и в сообщениях | `VacancyParsingService.logStage`, `logParseFinished`; `docs/step5/logs-excerpt.txt` | ✅ |
| Jaeger и диаграммы выполнения запросов | Jaeger v2 (`jaegertracing/jaeger:2.23.0`) в `monitoring/docker-compose.yml` (порты 16686, 4317, 4318); 10 реальных трейсов сохранены через API v3; 10 SVG-диаграмм и `trace-spans.md` строятся скриптом; 9 скриншотов Jaeger в `docs/screenshots/` | `monitoring/docker-compose.yml`; `scripts/step5_trace_report.py`; `docs/step5/diagrams/*.svg`; `docs/step5/trace-spans.md`; `docs/screenshots/step5-jaeger-*.png` | ✅ |
| Ошибки в трейсах | Неподдерживаемый сайт — 400, спан `vacancy.parse` со статусом `ERROR` и сообщением; повтор упавшей задачи планировщиком — дочерний `vacancy.parse` с `ERROR`; ошибки этапов записываются через `span.error(exception)` | `parse-error` (`46a67651…`), `scheduled-retry-error` (`cc9af09e…`); `docs/step5/report.md` (4.6, 4.8) | ✅ |
| Совместимость с метриками | Метрики `vacancy.parse.stage.duration`, `vacancy.parse.duration`, `vacancy.parses.total`, `vacancy.db.saved.total`, `vacancy.answer.served.total` и HTTP-счётчики продолжают заполняться; выдержка scrape приложена | `docs/step5/prometheus-metrics-excerpt.txt`; `docs/step5/report.md` (раздел 3) | ✅ |
| Анализ алгоритмической сложности | Сравнение `ConcurrentHashMap` и synchronized map (O(1), CAS, корзинные блокировки, амортизация очистки); пример `O(n)` vs `O(log n)` на `/answer` (память `O(n log n)` против SQL-пагинации по индексу `O(log n + offset + s)`, `O(s)` памяти); `AtomicLong`/`AtomicInteger`; `upsert` по уникальному индексу, выбор парсера, HTML `O(m)`; честные ограничения `LIKE '%...%'` и `COUNT(*)` | `docs/step5/complexity-analysis.md` | ✅ |
| Bounded contexts | 7 контекстов (Acquisition, Parsing, Vacancy Catalog, Job Scheduling, Parse History, API / Delivery, Observability), карта контекстов, единый язык, владение данными, контракты и антикоррупционные слои, отражение границ в трейсах, честные ограничения модульного монолита и план выделения сервисов | `docs/step5/bounded-contexts.md` | ✅ |
| Воспроизводимость | `scripts/step5_trace_report.py` (офлайн-пересборка диаграмм из JSON и `--fetch` из Jaeger API v3); `docker compose` для Jaeger; инструкция в отчёте и README | `docs/step5/report.md` (раздел 8); `README.md` (Шаг 5) | ✅ |

## 3. Тесты и сборка

```powershell
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package
```

- `mvnw.cmd test` — **35 тестов, 0 ошибок, 0 пропусков, BUILD SUCCESS**:
  `VacancyParserTest` (5), `VacancyServiceTest` (9),
  `VacancyServiceIntegrationTest` (5), `ParseJobTest` (4),
  `ParseJobServiceTest` (3), `ParseHistoryServiceTest` (1),
  `ParserMetricsTest` (3), `ParserTracingTest` (4),
  `ParserApplicationTests` (1).
- `ParserTracingTest` (4 теста, Mockito): создание дочернего спана, теги и
  события, закрытие scope до `span.end()`, запись ошибки и игнорирование
  `null`-тегов, пустые `traceId`/`spanId` без текущего спана и для no-op спана.
- `mvnw.cmd -q -DskipTests package` — успешно, собран
  `target/Parser-0.0.1-SNAPSHOT.jar` (87,76 МБ).
- Smoke-проверка на запущенном jar: `GET /actuator/health` — `200`; разбор
  Habr Career (`1000168362`, `1000170300`) и Zarplata.ru (`138963182`) —
  `200`; асинхронный разбор — `202`; неподдерживаемый сайт — `400`;
  `/answer` без фильтра и с фильтром — `200`; в H2 сохранены 3 вакансии;
  в Jaeger сохранены 10 трейсов, включая асинхронный, ошибку и фоновые задачи.

## 4. Ограничения и честные оговорки

- Jaeger v2 в `docker-compose.yml` хранит трейсы в памяти — после перезапуска
  контейнера они пропадают; для production нужны постоянное хранилище или
  OTel Collector.
- `management.tracing.sampling.probability=1.0` и OTLP endpoint
  `http://localhost:4318/v1/traces` заданы для локальной демонстрации; в
  production sampling стоит снизить, а endpoint вынести в окружение.
- Трейсы `/answer` сняты на таблице из 3 строк и показывают путь в памяти
  (`in-memory-threshold=2000`), а не SQL-путь; SQL-путь измерен на Шаге 4.
- Спан `task parseJobService.retryFailedJobs` имеет `outcome=SUCCESS`, даже
  когда дочерний `vacancy.parse` завершился ошибкой: исключение обработано в
  `whenComplete` и записано на дочерний спан. Асинхронный дочерний спан может
  закончиться позже родительского — Jaeger помечает это предупреждением
  `@jaeger@warnings` (clock skew).
- В логах `traceId`/`spanId` есть и в блоке MDC, и в тексте сообщений этапов.
- Bounded contexts выделены в модульном монолите (один процесс, одна H2,
  общее ядро `Vacancy`); отдельные сервисы, брокер и БД на контекст не
  разворачивались.
- SQL-фильтры `lower(column) LIKE '%...%'` остаются `O(n)` для подстрочного
  поиска; индексы по `city`/`company`/`title` помогают точным/префиксным
  запросам, а сортировке и пагинации помогают индексы по
  `publication_date`/`salary_value`.
- Порог `parser.answer.in-memory-threshold=2000` сохраняет путь
  `findAll().parallelStream()` для небольших таблиц; `Page` выполняет два
  SQL-запроса на страницу (выборка + `COUNT(*)`), это константа, а не N+1.
- Стенд локальный: реальные страницы Habr Career и Zarplata.ru, H2 in-memory,
  `-Xmx256m`, один JVM; время `fetch` зависит от сети и не является
  стабильным бенчмарком.

## 5. Итог

Шаги 1–5 выполнены. Официальная таблица критериев закрыта полностью:
**5 + 7 + 12 + 16 = 40 из 40 баллов**. Шаг 5 добавил распределённый трейсинг
OpenTelemetry с экспортом в Jaeger v2, логирование времени этапов с
корреляцией по `traceId`/`spanId`, 10 диаграмм выполнения запросов, анализ
алгоритмической сложности с примером `O(n)` vs `O(log n)` и описание bounded
contexts. Тесты: 35, `BUILD SUCCESS`.
