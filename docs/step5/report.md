# Шаг 5. OpenTelemetry, Jaeger и логирование этапов парсинга

- **Дата:** 2026-12-20
- **Приложение:** Vacancy Parser 0.0.1-SNAPSHOT, Spring Boot 4.1.1, Java 21.0.2
- **Стенд:** Windows, G1, `-Xms256m -Xmx256m`, H2 in-memory, Jaeger v2 (`jaegertracing/jaeger:2.23.0`), Prometheus 3.1.0, Grafana 11.5.0
- **Ветка:** `feature/step1-micrometer-prometheus-grafana`

Цель шага — настроить распределённый трейсинг OpenTelemetry с экспортом в
Jaeger, логировать время каждого этапа разбора и получить диаграммы выполнения
реальных запросов. Дополнительно в рамках критерия 4 официальной таблицы
подготовлены анализ алгоритмической сложности (`docs/step5/complexity-analysis.md`)
и описание ограниченных контекстов (`docs/step5/bounded-contexts.md`).

Короткий итог: приложение экспортирует спаны по OTLP HTTP в Jaeger v2, каждый
полный разбор даёт дерево из **6 спанов** глубиной 4 (`http post` →
`vacancy.parse` → `vacancy.fetch` → `http get`, а также `vacancy.html` и
`vacancy.persist`), контекст пробрасывается в пул потоков и в
`@Scheduled`-задачи, а `traceId`/`spanId` из MDC совпадают с Jaeger. Снято
**10 реальных трейсов** (синхронный и асинхронный разбор, повторный разбор,
ошибка, `/answer`, фоновые задачи), для каждого построена SVG-диаграмма и
сохранён сырой JSON. Тестов стало **35** (добавлен `ParserTracingTest` из 4
тестов), `mvnw.cmd test` и сборка проходят; метрики Micrometer и Prometheus
продолжают работать.

## 1. Что добавлено

| Компонент | Изменение | Назначение |
|---|---|---|
| `pom.xml` | `spring-boot-micrometer-tracing-opentelemetry`, `micrometer-tracing-bridge-otel`, `opentelemetry-exporter-otlp` | Micrometer Tracing как фасад, мост в OpenTelemetry, экспорт по OTLP |
| `application.properties` | `management.tracing.sampling.probability=1.0`, `management.tracing.export.enabled=true`, OTLP HTTP endpoint `http://localhost:4318/v1/traces`, `timeout=5s`, `schedule-delay=2s`, `logging.pattern.correlation` | Включение трейсинга, экспорт в Jaeger и вывод `traceId`/`spanId` в каждой строке лога |
| `tracing/ParserTracing.java` | Компонент-обёртка над `io.micrometer.tracing.Tracer` и `SpanScope` (`AutoCloseable`) | Создание дочерних спанов, теги, события, ошибки, длительность, идемпотентное закрытие |
| `service/VacancyParsingService.java` | Спаны `vacancy.parse`, `vacancy.fetch`, `vacancy.html`, `vacancy.persist`; теги и события; INFO-логи времени этапов и итога | Декомпозиция разбора по этапам и корреляция логов с трейсами |
| `controller/AnswerController.java` | Спан `vacancy.answer` с параметрами запроса и размерами выдачи | Трейсинг чтения `/answer` |
| `config/ExecutorConfig.java` | `ContextExecutorService.wrap(executor)` вокруг `ThreadPoolExecutor` | Проброс контекста Observation/OpenTelemetry из HTTP-потока и планировщика в потоки `vacancy-parser-N` |
| `config/WebClientConfig.java` | `WebClient.Builder` с `.observationRegistry(observationRegistry)` | Автоматические клиентские спаны `http get` (kind CLIENT) для запросов к сайтам |
| `monitoring/docker-compose.yml` | Сервис `jaeger` (`jaegertracing/jaeger:2.23.0`), порты `16686`, `4317`, `4318` | Локальный сбор и веб-интерфейс Jaeger вместе с Prometheus и Grafana |
| `scripts/step5_trace_report.py` | Загрузка трейсов через Jaeger API v3, генерация SVG и `trace-spans.md` | Воспроизводимые диаграммы и сводка из сохранённых JSON |
| `src/test/.../tracing/ParserTracingTest.java` | 4 теста на Mockito | Проверка порядка закрытия scope/спана, тегов, событий, ошибок и пустых traceId |
| `docs/step5/` | Отчёт, анализ сложности, bounded contexts, проверка критериев, трейсы, диаграммы, выдержки логов и метрик | Артефакты шага |

### 1.1. Зависимости и конфигурация

В `pom.xml` добавлены:

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-micrometer-tracing-opentelemetry</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-tracing-bridge-otel</artifactId>
</dependency>
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-exporter-otlp</artifactId>
</dependency>
```

Фактические версии в classpath: `micrometer-tracing-bridge-otel` 1.7.1,
`opentelemetry-exporter-otlp` 1.62.0, `context-propagation` 1.2.1.

В `application.properties`:

```properties
management.tracing.sampling.probability=1.0
management.tracing.export.enabled=true
management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:4318/v1/traces
management.opentelemetry.tracing.export.otlp.transport=http
management.opentelemetry.tracing.export.otlp.timeout=5s
management.opentelemetry.tracing.export.schedule-delay=2s

logging.pattern.correlation=[traceId=%X{traceId:-},spanId=%X{spanId:-}]
```

`micrometer-registry-otlp` намеренно не подключался: метрики по-прежнему идут
в Prometheus через `micrometer-registry-prometheus`, а OTLP используется только
для трейсов. Сэмплирование `1.0` выбрано для демонстрации, чтобы в Jaeger
попадали все запросы; для production вероятность нужно снизить (см. раздел 6).

### 1.2. Как устроен `ParserTracing`

`ParserTracing.startSpan(name)` вызывает `tracer.nextSpan().name(name).start()`
и делает спан текущим через `tracer.withSpan(span)`. `SpanScope` хранит спан и
scope, умеет добавлять строковые и числовые теги, события, ошибки и
идемпотентно закрываться: сначала `scope.close()`, затем `span.end()`.
Длительность этапа измеряется через монотонный `System.nanoTime()`
(`elapsedNanos()`/`elapsedMillis()`), а `traceId()`/`spanId()` возвращают
пустую строку для no-op спана или отсутствующего контекста. Тест
`ParserTracingTest` проверяет порядок операций: теги и события наносятся до
`scope.close()` и `span.end()`, повторное закрытие безопасно, `null`-теги не
передаются в спан.

## 2. Спаны, теги и проброс контекста

### 2.1. Автоматические и кастомные спаны

| Спан | Вид | Родитель | Откуда берётся | Теги и события |
|---|---|---|---|---|
| `http post /api/vacancies/parse` | SERVER | — (корень) | Spring MVC Observation | `http.url`, `method`, `status`, `outcome`, `exception`, `uri` |
| `http post /api/vacancies/parse/async` | SERVER | — (корень) | Spring MVC Observation | то же; завершается сразу с `202` |
| `http get /answer` | SERVER | — (корень) | Spring MVC Observation | то же |
| `vacancy.parse` | INTERNAL | HTTP-спан или `task ...` | `VacancyParsingService` | `vacancy.url`, `vacancy.parser`, `vacancy.result`, `vacancy.html.size`, `vacancy.id`; события `url-validated`, `fetched`, `parsed`, `vacancy-validated`, `persisted`; `error` при исключении |
| `vacancy.fetch` | INTERNAL | `vacancy.parse` | `VacancyParsingService` | `vacancy.stage=fetch`, `vacancy.parser`, `vacancy.url`, `vacancy.html.size` |
| `http get` | CLIENT | `vacancy.fetch` | WebClient ObservationRegistry | `client.name` (хост), `http.url`, `method`, `status`, `outcome`, `uri` |
| `vacancy.html` | INTERNAL | `vacancy.parse` | `VacancyParsingService` | `vacancy.stage=html`, `vacancy.parser`, `vacancy.html.size`, `vacancy.title` |
| `vacancy.persist` | INTERNAL | `vacancy.parse` | `VacancyParsingService` | `vacancy.stage=persist`, `vacancy.parser`, `vacancy.id` |
| `vacancy.answer` | INTERNAL | `http get /answer` | `AnswerController` | `vacancy.answer.page`, `.size`, `.sort_by`, `.direction`, `.filter.city/.company/.title`, `.total`, `.returned` |
| `task parseJobService.retryFailedJobs` | INTERNAL | — (корень) | Spring `@Scheduled` Observation | `code.function`, `code.namespace`, `outcome` |
| `task parseJobService.cleanupFinishedJobs` | INTERNAL | — (корень) | Spring `@Scheduled` Observation | то же |

Сервис в Jaeger называется `Parser` (`spring.application.name`). HTTP-спаны
создаются автоматически стартером Micrometer Tracing; клиентский `http get` —
благодаря `ObservationRegistry` в `WebClient.Builder`; спаны планировщика —
автоматически для `@Scheduled`-методов. Кастомные спаны этапов создаются через
`ParserTracing`.

### 2.2. Проброс контекста в пул и планировщик

Разбор выполняется не в HTTP-потоке, а в пуле `vacancy-parser-N`
(`ParseJobService` → `CompletableFuture.supplyAsync(..., executorService)`).
Чтобы спаны разбора были дочерними к входящему HTTP-запросу, а `traceId`
попадал в MDC рабочих потоков, бин `vacancyExecutor` обёрнут в
`ContextExecutorService.wrap(executor)`. Micrometer Context Propagation
захватывает контекст Observation/OpenTelemetry в момент постановки задачи и
восстанавливает его в рабочем потоке.

Подтверждение из сохранённых трейсов:

- `parse-habr`: `vacancy.parse` (`e5200ba93a3d79fe`) — дочерний к `http post /api/vacancies/parse` (`cfd1786f3514968d`), хотя выполняется в потоке `vacancy-parser-1`;
- `parse-async-zarplata`: HTTP-спан `http post /api/vacancies/parse/async` (`f0514e69eddcdaa4`) завершается за 4,77 мс, а `vacancy.parse` (`a4047644ae824baf`) с `parentSpanId=f0514e69eddcdaa4` продолжает работу в потоке `vacancy-parser-4` под тем же `traceId`;
- `scheduled-retry-error`: спан планировщика `task parseJobService.retryFailedJobs` (`fa488aca3f9b1f08`, поток `scheduling-1`) и дочерний `vacancy.parse` (`34f05139d879e52c`, поток `vacancy-parser-5`) связаны одним `traceId`.

## 3. Логирование этапов и корреляция с трейсами

`VacancyParsingService` пишет INFO-строку по завершении каждого этапа (в блоке
`finally`, поэтому длительность фиксируется и при ошибке) и итоговую строку:

```text
2026-12-20T14:43:48.837+05:00  INFO 33192 --- [Parser] [acancy-parser-1] [traceId=e794c2b1131ca3e68ad4dcab8de05509,spanId=7f8bbb00e28c0cfe] c.e.P.service.VacancyParsingService      : Этап fetch завершён за 1739.104 мс (parser=habr, url=https://career.habr.com/vacancies/1000168362, traceId=e794c2b1131ca3e68ad4dcab8de05509, spanId=7f8bbb00e28c0cfe)
...
2026-12-20T14:43:49.262+05:00  INFO 33192 --- [Parser] [acancy-parser-1] [traceId=e794c2b1131ca3e68ad4dcab8de05509,spanId=e5200ba93a3d79fe] c.e.P.service.VacancyParsingService      : Разбор завершён: parser=habr, result=success, total=2166.114 мс (fetch=1739.104 мс, html=88.503 мс, persist=323.470 мс), url=https://career.habr.com/vacancies/1000168362, traceId=e794c2b1131ca3e68ad4dcab8de05509, spanId=e5200ba93a3d79fe
```

- `logging.pattern.correlation` выводит `traceId` и `spanId` из MDC в каждой
  строке лога, включая автоматические записи Spring, Tomcat и планировщика.
- В сообщениях этапов `traceId`/`spanId` продублированы явно, чтобы строку
  можно было искать и читать без учёта формата лога.
- `spanId` в логах совпадает со `spanId` соответствующих спанов в Jaeger:
  у `parse-habr` это `7f8bbb00e28c0cfe` (`vacancy.fetch`), `6abf9bc156b82be2`
  (`vacancy.html`), `961208e4948dba91` (`vacancy.persist`),
  `e5200ba93a3d79fe` (`vacancy.parse`).
- Время этапов в логах и длительности спанов совпадают с точностью до
  долей миллисекунды (лог измеряет этап внутри сервиса, спан — от `startSpan`
  до `close`, включая накладные расходы на теги).
- Логи этапов остались согласованы с метриками Micrometer: таймеры
  `vacancy.parse.stage.duration{stage="fetch|html|persist"}` и
  `vacancy.parse.duration` обновляются в тех же блоках `finally`, счётчики
  `vacancy.parses.total` и `vacancy.db.saved.total` — как раньше.

Выдержки из реального лога и scrape `/actuator/prometheus`:

- `docs/step5/logs-excerpt.txt` — строки по каждому сценарию с `traceId`/`spanId`;
- `docs/step5/prometheus-metrics-excerpt.txt` — кастомные метрики и HTTP-счётчики
  после сценариев (например, `vacancy_parse_stage_duration_seconds_count{stage="fetch"} 4`,
  `vacancy_parses_total{parser="habr",result="success"} 2.0`,
  `vacancy_answer_served_total{mode="memory"} 2.0`).

Пример корреляции: в логе ошибки неподдерживаемого сайта `traceId=46a676512324303db4f46536956e0f65`,
`spanId=f65b2c7f5f2d8e0b` — это спан `vacancy.parse` с ошибкой; в той же
строке лога виден `WARN` от `ParseJobService` с `spanId=bef3950441c4fb93`
(корневой HTTP-спан, в контексте которого завершился `CompletableFuture`).

## 4. Трейсы и диаграммы выполнения запросов

Приложение запущено из собранного jar с `-Xms256m -Xmx256m`; H2 in-memory
после старта пуста. Сценарии выполнены реальными HTTP-запросами к приложению:
синхронный разбор Habr Career, синхронный разбор Zarplata.ru, повторный разбор
Habr, асинхронный разбор Zarplata.ru, запрос неподдерживаемого сайта (400),
два запроса `/answer` (без фильтра и с фильтром по городу и сортировкой по
зарплате), ожидание фоновых задач планировщика (включая повтор упавшей
задачи). В конце в H2 было 3 вакансии (id 1, 2, 3): синхронные разборы
создали id 1 (Habr) и id 2 (Zarplata), повторный разбор другого URL Habr
добавил id 3, а асинхронный разбор Zarplata.ru обновил существующую запись
id 2 через `upsert`.

В Jaeger v2 API трейсы запрашиваются через `/api/v3/traces?...` и
`/api/v3/traces/{traceId}` (старый `/api/traces` в v2 возвращает 404). Скрипт
`scripts/step5_trace_report.py --fetch --trace имя=<traceId>` сохранил сырые
ответы в `docs/step5/traces/*.json`, затем без обращения к Jaeger построил
SVG-диаграммы `docs/step5/diagrams/trace-*.svg` и сводку
`docs/step5/trace-spans.md` (полные таблицы спанов, смещения, доли, теги).

### 4.1. Сводка трейсов

| Трейс | Операция | Trace ID | Спанов | Длительность | Ошибка | Что показывает |
|---|---|---|---:|---:|---|---|
| `parse-habr` | `http post /api/vacancies/parse` | `e794c2b1131ca3e68ad4dcab8de05509` | 6 | 2,25 с | нет | первый (холодный) разбор Habr Career |
| `parse-habr-warm` | `http post /api/vacancies/parse` | `029823c5dc4b8f47c8ea3c38775a1945` | 6 | 602,6 мс | нет | повторный (тёплый) разбор Habr Career |
| `parse-zarplata` | `http post /api/vacancies/parse` | `a3f80f78acb1f998f451fca4d0f4702b` | 6 | 760,7 мс | нет | разбор тяжёлой страницы Zarplata.ru (599 182 символа) |
| `parse-async-zarplata` | `http post /api/vacancies/parse/async` | `78683d50d76fa3eac0fd39b69359ed91` | 6 | 510,1 мс | нет | HTTP 202 за 4,77 мс и разбор в пуле под тем же `traceId` |
| `parse-error` | `http post /api/vacancies/parse` | `46a676512324303db4f46536956e0f65` | 2 | 8,07 мс | да | неподдерживаемый сайт: 400 и `ERROR` на `vacancy.parse` |
| `answer-filter` | `http get /answer` | `f023da2d1b56543fdbdebb5a1a159df3` | 2 | 5,33 мс | нет | фильтр `city=Москва`, сортировка `salary desc`, 1 запись |
| `answer-unfiltered` | `http get /answer` | `448c41f2f43193062b39518a01d7f94c` | 2 | 56,3 мс | нет | первый запрос `/answer` (холодный), 3 записи |
| `scheduled-retry` | `task parseJobService.retryFailedJobs` | `ab6459bd232cde289e4f2e53e913342e` | 1 | 1,03 мс | нет | плановый запуск планировщика без задач для повтора |
| `scheduled-retry-error` | `task parseJobService.retryFailedJobs` | `cc9af09e2cf343179ea30fe905152f7d` | 2 | 12,8 мс | да | повтор упавшей задачи: дочерний `vacancy.parse` с ошибкой |
| `scheduled-cleanup` | `task parseJobService.cleanupFinishedJobs` | `4d929d586413b28f56aa4fcca4b4e077` | 1 | 0,85 мс | нет | плановая очистка завершённых задач |

Скриншоты интерфейса Jaeger лежат в `docs/screenshots/`:

- `step5-jaeger-search.png` — поиск по `service=Parser`, `operation=vacancy.parse`;
- `step5-jaeger-parse-habr.png`, `step5-jaeger-parse-habr-warm.png`,
  `step5-jaeger-parse-zarplata.png`, `step5-jaeger-parse-async.png` — разборы;
- `step5-jaeger-parse-error.png`, `step5-jaeger-scheduled-retry-error.png` — ошибки;
- `step5-jaeger-answer-filter.png`, `step5-jaeger-answer-unfiltered.png` — `/answer`.

### 4.2. Синхронный разбор Habr Career (`parse-habr`)

![Синхронный разбор Habr Career](diagrams/trace-parse-habr.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | 0,00 | 2 247,71 | 100,0% | корневой HTTP-спан, `status=200` |
| `vacancy.parse` | 62,36 | 2 166,68 | 96,4% | `parser=habr`, `result=success`, `vacancy.id=1` |
| `vacancy.fetch` | 62,89 | 1 740,67 | 77,4% | `html.size=87 318` |
| `http get` (CLIENT) | 92,38 | 1 658,63 | 73,8% | `client.name=career.habr.com`, `status=200` |
| `vacancy.html` | 1 803,61 | 89,47 | 4,0% | `title=Automation QA (Java)` |
| `vacancy.persist` | 1 893,14 | 335,19 | 14,9% | первая вставка в H2 (холодный JPA/Hibernate) |

Что видно: между приходом HTTP-запроса и началом `vacancy.parse` проходит
**62,36 мс** — это постановка задачи в пул, ожидание свободного потока и
инициализация контекста. Основное время занимает сеть: `vacancy.fetch` —
1 740,67 мс, из них клиентский `http get` — 1 658,63 мс; ~29 мс до старта
`http get` и ~52 мс после его окончания приходятся на настройку реактивного
клиента/сборку тела ответа. Разбор HTML (89,47 мс) и сохранение (335,19 мс)
в первом запросе выглядят заметно из-за холодного старта JVM и JPA — это
подтверждает следующий, тёплый трейс.

### 4.3. Повторный разбор Habr Career (`parse-habr-warm`)

![Повторный разбор Habr Career](diagrams/trace-parse-habr-warm.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | 0,00 | 602,57 | 100,0% | `status=200` |
| `vacancy.parse` | 1,49 | 600,11 | 99,6% | `parser=habr`, `result=success`, `vacancy.id=3` |
| `vacancy.fetch` | 1,54 | 588,33 | 97,6% | `html.size=87 859` |
| `http get` (CLIENT) | 1,83 | 536,11 | 89,0% | `status=200` |
| `vacancy.html` | 589,93 | 8,57 | 1,4% | разбор DOM и JSON-LD |
| `vacancy.persist` | 598,54 | 2,76 | 0,5% | `upsert` новой вакансии |

Что видно: в тёплом режиме разбор HTML ускорился с 89,47 до **8,57 мс**
(в 10,4 раза), сохранение — с 335,19 до **2,76 мс** (в 121 раз). Ожидание
пула сократилось с 62,36 до 1,49 мс. Практически всё время запроса теперь —
сетевой `vacancy.fetch` (588,33 мс). Этот трейс — наглядное доказательство,
что «узкое место» разбора находится в Acquisition, а не в Parsing или Catalog.

### 4.4. Синхронный разбор Zarplata.ru (`parse-zarplata`)

![Синхронный разбор Zarplata.ru](diagrams/trace-parse-zarplata.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | 0,00 | 760,74 | 100,0% | `status=200` |
| `vacancy.parse` | 1,35 | 757,42 | 99,6% | `parser=zarplata`, `result=success`, `vacancy.id=2` |
| `vacancy.fetch` | 1,49 | 728,61 | 95,8% | `html.size=599 182` |
| `http get` (CLIENT) | 1,85 | 562,61 | 74,0% | `client.name=zarplata.ru`, `status=200` |
| `vacancy.html` | 730,15 | 24,70 | 3,2% | `title=Бухгалтер В архиве с 28 ноября 2026` |
| `vacancy.persist` | 754,90 | 3,57 | 0,5% | вставка новой вакансии |

Что видно: страница Zarplata.ru почти в 7 раз больше по размеру (599 182
против 87 859 символов), но разбор HTML занимает только 24,70 мс — jsoup
работает линейно по размеру (`O(m)`). Разница между `vacancy.fetch` (728,61 мс)
и `http get` (562,61 мс) — 166 мс на DNS/TLS-рукопожатие первого запроса к
`zarplata.ru`, постановку реактивного запроса и сборку крупного тела ответа.
Сохранение — 3,57 мс.

### 4.5. Асинхронный разбор Zarplata.ru (`parse-async-zarplata`)

![Асинхронный разбор Zarplata.ru](diagrams/trace-parse-async-zarplata.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http post /api/vacancies/parse/async` | 0,00 | 4,77 | 0,9% | `status=202` — ответ клиенту с `jobId` |
| `vacancy.parse` | 1,34 | 508,80 | 99,7% | выполняется в `vacancy-parser-4`, `vacancy.id=2` |
| `vacancy.fetch` | 1,41 | 492,29 | 96,5% | `html.size=599 182` |
| `http get` (CLIENT) | 1,72 | 419,79 | 82,3% | `status=200` |
| `vacancy.html` | 493,77 | 13,73 | 2,7% | разбор DOM |
| `vacancy.persist` | 507,54 | 2,30 | 0,5% | `upsert` существующей вакансии id=2 |

Что видно: HTTP-спан завершается за **4,77 мс** — API сразу вернул `202` с
`jobId`, не дожидаясь разбора. Дочерний `vacancy.parse` выполняет работу в
другом потоке (`vacancy-parser-4`) под тем же `traceId` и той же родительской
связью; суммарная длительность трейса — 510,15 мс. Это демонстрирует проброс
контекста через `ContextExecutorService` и то, что трейс покрывает работу,
продолжающуюся после отправки HTTP-ответа. `vacancy.persist` обновил уже
существующую вакансию id=2 (2,30 мс).

### 4.6. Ошибка разбора: неподдерживаемый сайт (`parse-error`)

![Ошибка разбора](diagrams/trace-parse-error.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | 0,00 | 8,07 | 100,0% | `status=400`, `outcome=CLIENT_ERROR` |
| `vacancy.parse` | 0,89 | 1,84 | 22,8% | `parser=unknown`, `result=error`, статус `ERROR` |

Что видно: `findParser` бросает `IllegalArgumentException` до этапов `fetch`,
`html` и `persist`, поэтому в трейсе только два спана. Ошибка записана на
`vacancy.parse` (`span.error(exception)`), в Jaeger у спана статус `ERROR` и
сообщение «Неподдерживаемый сайт: https://example.com/vacancy/1.
Поддерживаются career.habr.com и zarplata.ru». HTTP-слой возвращает `400` в
формате `ProblemDetail`. Тот же URL позже был повторён планировщиком (см.
`scheduled-retry-error`).

### 4.7. Запросы `/answer`

**С фильтром по городу и сортировкой по зарплате (`answer-filter`):**

![Запрос /answer с фильтром](diagrams/trace-answer-filter.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http get /answer` | 0,00 | 5,33 | 100,0% | `status=200` |
| `vacancy.answer` | 0,82 | 2,78 | 52,1% | `city=Москва`, `sort_by=salary`, `direction=desc`, `total=1`, `returned=1` |

**Без фильтров (`answer-unfiltered`, первый запрос `/answer` после старта):**

![Запрос /answer без фильтров](diagrams/trace-answer-unfiltered.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `http get /answer` | 0,00 | 56,26 | 100,0% | `status=200` |
| `vacancy.answer` | 4,73 | 41,27 | 73,4% | `sort_by=publicationDate`, `direction=desc`, `total=3`, `returned=3` |

Что видно: в таблице всего 3 строки, поэтому оба запроса идут по пути в
памяти (`parser.answer.in-memory-threshold=2000`). Первый запрос `/answer`
занял 56,26 мс (41,27 мс внутри `vacancy.answer`) — это холодный старт:
загрузка классов Hibernate/JDBC и JIT; следующий запрос с фильтром занял уже
2,78 мс. Спан `vacancy.answer` несёт параметры запроса и размеры выдачи
(`total`, `returned`), поэтому в Jaeger сразу видно, какой фильтр и сортировка
были применены. SQL-путь на большой таблице в трейсах Шага 5 не снимался —
его производительность измерена на Шаге 4 (18 529,52 req/s, 0,96 мс).

### 4.8. Фоновые задачи планировщика

**Плановый повтор без упавших задач (`scheduled-retry`):**

![Фоновая задача retryFailedJobs](diagrams/trace-scheduled-retry.svg)

Один спан `task parseJobService.retryFailedJobs` длительностью 1,03 мс:
планировщик прошёл карту задач и не нашёл кандидатов на повтор.

**Повтор упавшей задачи (`scheduled-retry-error`):**

![Повтор упавшей задачи с ошибкой](diagrams/trace-scheduled-retry-error.svg)

| Спан | Смещение, мс | Длительность, мс | Доля | Комментарий |
|---|---:|---:|---:|---|
| `task parseJobService.retryFailedJobs` | 0,00 | 12,29 | 96,1% | `code.namespace=...ParseJobService`, `outcome=SUCCESS` |
| `vacancy.parse` | 12,26 | 0,53 | 4,1% | `parser=unknown`, `result=error`, статус `ERROR` |

Что видно: планировщик нашёл упавшую задачу (`example.com/vacancy/1`), записал
в лог «Планировщик повторяет 1 неудачных задач» и отправил разбор в пул. В
логе строка планировщика (`scheduling-1`) и строки разбора и обработки
ошибки (`vacancy-parser-5`) имеют один `traceId=cc9af09e2cf343179ea30fe905152f7d`.
Спан задачи помечен
`outcome=SUCCESS`, потому что сам метод планировщика завершился без
исключения: ошибка разбора обработана в `whenComplete`/`handleCompletion` и
записана на дочерний `vacancy.parse` (`ERROR`). Дочерний спан стартует на
12,26 мс и заканчивается на 12,79 мс — чуть позже родительского (12,29 мс),
так как планировщик не ждёт завершения асинхронной работы; из-за этого Jaeger
добавил к спану служебный тег `@jaeger@warnings` о clock skew. Это не
расхождение часов, а особенность неблокирующего запуска задачи.

**Очистка завершённых задач (`scheduled-cleanup`):**

![Фоновая задача cleanupFinishedJobs](diagrams/trace-scheduled-cleanup.svg)

Один спан `task parseJobService.cleanupFinishedJobs` длительностью 0,85 мс:
`removeIf` по карте задач и проверка лимита.

## 5. Jaeger в Docker

В `monitoring/docker-compose.yml` добавлен сервис:

```yaml
  jaeger:
    image: jaegertracing/jaeger:2.23.0
    container_name: vacancy-jaeger
    ports:
      - "16686:16686" # веб-интерфейс Jaeger
      - "4317:4317"   # OTLP gRPC
      - "4318:4318"   # OTLP HTTP (использует приложение)
    restart: unless-stopped
```

Запуск и проверка:

```powershell
docker compose -f monitoring/docker-compose.yml up -d
docker ps --filter "name=vacancy-"
# UI: http://localhost:16686
# Поиск: http://localhost:16686/search?service=Parser&operation=vacancy.parse&lookback=1h
# API v3: http://localhost:16686/api/v3/services
```

Контейнеры `vacancy-jaeger`, `vacancy-prometheus`, `vacancy-grafana` запущены и
работают. Jaeger v2 принимает OTLP HTTP на порту `4318`; приложение отправляет
спаны на `http://localhost:4318/v1/traces` (хост-машина, где запущено
приложение). Если приложение запускается не на хосте с Docker, endpoint нужно
переопределить свойством `management.opentelemetry.tracing.export.otlp.endpoint`
или переменной окружения.

## 6. Ограничения и честные оговорки

- **Jaeger v2 хранит трейсы в памяти.** После перезапуска контейнера
  `vacancy-jaeger` трейсы пропадают. Для длительного хранения нужен Jaeger с
  внешним хранилищем (Cassandra/Elasticsearch/ClickHouse) или OTel Collector.
- **Сэмплирование 100%** (`management.tracing.sampling.probability=1.0`) удобно
  для демонстрации, но в production создаёт заметную нагрузку на экспорт;
  вероятность стоит снизить (например, 0.1) или использовать tail-based
  sampling в коллекторе.
- **Endpoint захардкожен на `localhost:4318`** в `application.properties` —
  подходит для локального запуска; в другом окружении переопределяется.
- **Без Jaeger приложение продолжает работать**: экспорт трейсов идёт в фоне
  с таймаутом 5 с и периодичностью 2 с; недоступность коллектора не влияет на
  HTTP-эндпоинты и метрики Prometheus, но спаны не сохраняются.
- **Трейсы `/answer` сняты на маленькой таблице (3 строки)** и показывают путь
  в памяти, а не SQL-путь; зависимость времени от холодного старта видна по
  разнице 56,26 мс у первого запроса и 5,33 мс у второго.
- **Спан `task parseJobService.retryFailedJobs` имеет `outcome=SUCCESS` при
  упавшем дочернем разборе** — исключение обработано внутри `whenComplete`;
  статус `ERROR` стоит на дочернем `vacancy.parse`.
- **Асинхронный дочерний спан может закончиться позже родительского спана
  планировщика** (12,79 против 12,29 мс); Jaeger помечает это предупреждением
  `@jaeger@warnings` о clock skew.
- **В логах `traceId`/`spanId` выводятся дважды**: в блоке MDC (для всех строк)
  и в тексте сообщений этапов (для удобства поиска по логу).
- **Метрики и трейсы — разные каналы**: метрики идут в Prometheus
  (`micrometer-registry-prometheus`), трейсы — в Jaeger по OTLP HTTP;
  `micrometer-registry-otlp` не подключался.
- **Модульный монолит, а не микросервисы**: bounded contexts выделены логически
  (пакеты, контракты, владение состоянием), общий процесс и общая H2;
  подробности и ограничения — в `docs/step5/bounded-contexts.md`.
- **Подстрочный `LIKE '%...%'` в SQL-фильтрах `/answer` остаётся `O(n)`** —
  индексы по `city`/`company`/`title` не ускоряют поиск с ведущим `%`;
  подробный разбор — в `docs/step5/complexity-analysis.md`.

## 7. Тесты и проверка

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
- `ParserTracingTest` проверяет: создание дочернего спана, нанесение тегов и
  событий, закрытие scope до `span.end()`, запись ошибки и игнорирование
  `null`-тегов, пустые `traceId`/`spanId` при отсутствии текущего спана и для
  no-op спана.
- `mvnw.cmd -q -DskipTests package` — успешно, собран
  `target/Parser-0.0.1-SNAPSHOT.jar` (87,76 МБ).
- Smoke-проверка на запущенном jar: `GET /actuator/health` — `200`;
  синхронные разборы Habr Career (`1000168362`) и Zarplata.ru (`138963182`) —
  `200`; повторный разбор Habr (`1000170300`) — `200`; асинхронный разбор
  Zarplata.ru — `202`; неподдерживаемый сайт — `400`; `/answer` — `200`.
  В H2 сохранены 3 вакансии, в Jaeger — 10 сохранённых трейсов, в
  `/actuator/prometheus` — метрики этапов и счётчики разборов.

## 8. Как повторить

```powershell
# 1. Поднять Prometheus, Grafana и Jaeger (нужен Docker Desktop)
docker compose -f monitoring/docker-compose.yml up -d

# 2. Тесты и сборка
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package

# 3. Запуск приложения
java -Xms256m -Xmx256m -jar target\Parser-0.0.1-SNAPSHOT.jar

# 4. Реальные запросы (в другом окне)
curl.exe -s -X POST http://localhost:8080/api/vacancies/parse `
  -H "Content-Type: application/json" `
  -d "{\"url\":\"https://career.habr.com/vacancies/1000168362\"}"
curl.exe -s -X POST http://localhost:8080/api/vacancies/parse/async `
  -H "Content-Type: application/json" `
  -d "{\"url\":\"https://zarplata.ru/vacancy/138963182\"}"
curl.exe -s "http://localhost:8080/answer?page=0&size=10&sortBy=salary&direction=desc&city=%D0%9C%D0%BE%D1%81%D0%BA%D0%B2%D0%B0"

# 5. Открыть Jaeger и найти трейсы
# http://localhost:16686/search?service=Parser&operation=vacancy.parse&lookback=1h

# 6. Пересобрать диаграммы и сводку из сохранённых JSON (Jaeger не нужен)
python scripts\step5_trace_report.py

# 7. Загрузить новые трейсы из работающего Jaeger и пересобрать всё
python scripts\step5_trace_report.py --fetch `
  --trace parse-habr=<traceId> `
  --trace answer-filter=<traceId>
```

## 9. Артефакты

- `docs/step5/trace-spans.md` — сводка по всем 10 трейсам и полные таблицы спанов;
- `docs/step5/traces/*.json` — сырые ответы Jaeger API v3;
- `docs/step5/diagrams/trace-*.svg` — 10 диаграмм выполнения запросов;
- `docs/step5/logs-excerpt.txt` — реальные строки лога с `traceId`/`spanId`;
- `docs/step5/prometheus-metrics-excerpt.txt` — выдержка `/actuator/prometheus`;
- `docs/step5/complexity-analysis.md` — анализ алгоритмической сложности;
- `docs/step5/bounded-contexts.md` — ограниченные контексты и границы;
- `docs/step5/criteria-check.md` — проверка по официальным критериям (40/40);
- `docs/screenshots/step5-jaeger-*.png` — скриншоты Jaeger;
- `scripts/step5_trace_report.py` — загрузка трейсов и генерация диаграмм;
- `monitoring/docker-compose.yml` — Prometheus, Grafana и Jaeger v2.

Сырые логи и временные скриншоты остаются в `diagnostics/step5/` и исключены
из git (каталог `diagnostics/` в `.gitignore`).
