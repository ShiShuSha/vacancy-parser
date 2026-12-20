# Bounded contexts (ограниченные контексты)

- **Дата:** 2026-12-20
- **Приложение:** Vacancy Parser 0.0.1-SNAPSHOT, Spring Boot 4.1.1, Java 21.0.2
- **Ветка:** `feature/step1-micrometer-prometheus-grafana`

Документ закрывает часть критерия 4 официальной таблицы — применение принципов
микросервисной архитектуры с выделением bounded contexts.

Важная оговорка: проект развёрнут как **модульный монолит** в одном процессе
JVM и с одной базой H2. Отдельные сервисы, сетевые границы и независимые
хранилища не реализованы. Ниже показано, как предметная область разделена на
ограниченные контексты внутри монолита, где проходят их границы, какие
контракты используются и как каждый контекст виден в распределённом трейсинге.
Это честная отправная точка для распиливания на сервисы, а не утверждение, что
микросервисы уже есть.

## 1. Карта контекстов

```text
                 ┌─────────────────────────────────────────────┐
 HTTP-клиент ──▶ │ API / Delivery                              │
                 │ VacancyController · AnswerController        │
                 │ GlobalExceptionHandler · DTO · index.html   │
                 └───────────┬───────────────────┬─────────────┘
                             │                   │
               POST /parse   │                   │ GET /answer
                             ▼                   ▼
             ┌───────────────────────────┐   ┌───────────────────────────┐
             │ Job Scheduling            │   │ Vacancy Catalog           │
             │ ParseJobService           │   │ VacancyService            │
             │ ParseJob · retry · cleanup│   │ VacancyRepository · SQL   │
             └──────┬───────────┬────────┘   └────────────▲──────────────┘
                    │ execute() │ record()                │ upsert()
                    ▼           ▼                         │
        ┌───────────────────────┐  ┌───────────────────────┐
        │ Parsing               │  │ Parse History         │
        │ VacancyParsingService │  │ ParseHistoryService   │
        │ VacancyParser impls   │  │ data/parse-history.log│
        └──────┬────────────────┘  └───────────────────────┘
               │ fetchHtmlBlocking() + upsert()
               ▼
        ┌───────────────────────┐
        │ Acquisition           │
        │ HtmlFetchService      │
        │ WebClient + Netty     │
        └───────────────────────┘

 Сквозной контекст Observability: ParserMetrics · ParserTracing ·
 Actuator/Prometheus/Grafana · OTLP HTTP → Jaeger
```

Стрелки показывают направление вызовов в коде. `Parsing` вызывает
`Acquisition` за HTML и `Vacancy Catalog` для сохранения; `Job Scheduling`
запускает `Parsing` в пуле и пишет события в `Parse History`.

## 2. Контексты и их ответственность

| Контекст | Пакеты и классы | Единый язык (ubiquitous language) | Чем владеет | Спаны в Jaeger | В отдельном сервисе |
|---|---|---|---|---|---|
| **Acquisition** (загрузка страниц) | `service/HtmlFetchService`, `config/WebClientConfig` | страница, HTML, редирект, таймаут 25 с, лимит 5 МБ | HTTP-соединения `WebClient`/Netty, стратегия загрузки | `vacancy.fetch` → дочерний клиентский `http get` | crawler/fetch-service с кэшем и ограничением частоты запросов |
| **Parsing** (разбор HTML) | `service/VacancyParsingService`, `parser/*` (`VacancyParser`, `HabrVacancyParser`, `ZarplataVacancyParser`, `ParserSupport`, `DescriptionSectionExtractor`), `util/TextNormalizer` | вакансия, название, компания, зарплата, требования, город, дата публикации, `parser=habr\|zarplata` | правила разметки сайтов и извлечения полей; долгоживущего состояния нет | `vacancy.parse`, `vacancy.html` | parser-service с плагинами парсеров по сайтам |
| **Vacancy Catalog** (хранение и выдача) | `service/VacancyService`, `repository/VacancyRepository`, `model/Vacancy`, `dto/PageResponse` | вакансия в каталоге, `upsert` по URL, страница, фильтр, сортировка, `totalElements`, `salary_value` | таблица `vacancies`, индексы, кэш размера `cachedRowCount` | `vacancy.persist`, `vacancy.answer` | catalog-service со своей БД (PostgreSQL) и read-моделью |
| **Job Scheduling** (фоновые задачи) | `service/ParseJobService`, `job/ParseJob`, `ParseJobState`, `ParseJobStatus`, `dto/ParseJobView`, методы `/jobs` в `VacancyController` | задача разбора, попытка, таймаут 40 с, повтор (до 3), очистка, лимит карты 1000 | карта `jobs` (`ConcurrentHashMap`), расписание `@Scheduled`, постановка в пул | авто-спаны `task parseJobService.retryFailedJobs`, `task parseJobService.cleanupFinishedJobs` → дочерний `vacancy.parse` | job-service/оркестратор с очередью и воркерами |
| **Parse History** (журнал разборов) | `service/ParseHistoryService` | событие истории: `START`/`DONE`/`FAILED`, `jobId`, детали ошибки | файл `data/parse-history.log`, ограниченная очередь 200 и демон-поток | отдельного спана нет; вызов происходит внутри `vacancy.parse` и планировщика | audit-service или конвейер логов |
| **API / Delivery** (точка входа) | `controller/VacancyController`, `AnswerController`, `GlobalExceptionHandler`, `dto/ParseRequest`, `dto/ParseJobView`, `static/index.html` | HTTP-контракт, `ProblemDetail`, коды `200/202/400/404/502/504` | долгоживущего состояния нет | корневые SERVER-спаны `http post /api/vacancies/parse`, `http post /api/vacancies/parse/async`, `http get /answer` | API gateway или BFF |
| **Observability** (наблюдаемость, сквозной) | `metrics/ParserMetrics`, `tracing/ParserTracing`, Actuator, `monitoring/` | метрика, таймер, счётчик, гистограмма, спан, этап, `traceId`/`spanId` | реестр метров Micrometer, MDC, OTLP-экспорт | все спаны и теги | OTel Collector + Jaeger + Prometheus + Grafana |

## 3. Границы и контракты между контекстами

### 3.1. Acquisition ↔ Parsing

`HtmlFetchService.fetchHtmlBlocking(url)` возвращает HTML-строку или бросает
исключение. `Parsing` не знает про `WebClient`, Netty, редиректы и лимит
размера; `Acquisition` не знает про jsoup и структуру вакансии. Замена
HTTP-клиента или добавление кэша страниц не затрагивает парсеры. В Jaeger
граница видна как вложенность: `vacancy.fetch` (INTERNAL) → `http get` (CLIENT).

### 3.2. Parsing ↔ Vacancy Catalog

`Parsing` вызывает `VacancyService.upsert(vacancy)` и не обращается к
`VacancyRepository` или SQL напрямую. `Vacancy Catalog` не знает, откуда
пришла сущность, и отвечает за уникальность по `url`, индексы, транзакции и
выдачу `/answer`. Граница видна как последовательные спаны `vacancy.html` →
`vacancy.persist`.

**Общее ядро (shared kernel).** Класс `Vacancy` одновременно является
JPA-сущностью, результатом парсера и элементом ответа `/answer`
(`PageResponse<Vacancy>`). Это сознательный компромисс монолита, который
экономит маппинг, но связывает `Parsing`, `Vacancy Catalog` и `API`. При
распиливании на сервисы стоит разделить:

- `ParsedVacancy` — результат парсера (без JPA-аннотаций);
- `Vacancy` — сущность каталога;
- `VacancyView` — DTO ответа API (без `salary_value`, скрытого сейчас через
  `@JsonIgnore`).

Также `TextNormalizer` используется и парсерами, и `VacancyService` для
нормализации фильтров — это небольшой общий утилитарный модуль.

### 3.3. Job Scheduling ↔ Parsing ↔ Parse History

`ParseJobService` не разбирает HTML: он создаёт `ParseJob`, помечает попытку
через `markRunning()`, отправляет `parsingService.parseAndSave(url)` в
`ExecutorService` и обрабатывает завершение через `orTimeout`/`whenComplete`.
Состояние задачи инкапсулировано в `ParseJob`; наружу отдаётся неизменяемый
снимок `ParseJobState`/`ParseJobView`. Контракт с `Parsing` — одна сигнатура
`Vacancy parseAndSave(String url)`.

`ParseJobService` также вызывает `ParseHistoryService.record(...)` для событий
`START`, `DONE`, `FAILED`. `Parse History` не зависит от `ParseJobService` и
принимает только строки `(url, status, details)`.

В Jaeger граница между планировщиком и парсингом видна в трейсе
`scheduled-retry-error`: спан `task parseJobService.retryFailedJobs` (поток
`scheduling-1`) и дочерний `vacancy.parse` (поток `vacancy-parser-5`) имеют
общий `traceId`, потому что контекст проброшен через
`ContextExecutorService.wrap(...)`.

### 3.4. API ↔ предметная область

`API / Delivery` не содержит бизнес-логики: контроллеры принимают DTO,
вызывают `ParseJobService`/`VacancyService` и возвращают ответ. Исключения
предметной области (`VacancyParseException`, `ParseTimeoutException`,
`IllegalArgumentException`, `NoSuchElementException`) переводятся в
`ProblemDetail` в `GlobalExceptionHandler` — это антикоррупционный слой между
доменом и HTTP-контрактом. `ParseRequest` и `ParseJobView` изолируют API от
внутреннего устройства задач.

### 3.5. Observability как сквозной контекст

`ParserTracing` и `ParserMetrics` — единственные точки, через которые
предметные контексты создают телеметрию. `Parsing` открывает спаны этапов
`vacancy.*` и пишет длительности этапов в лог; `API` добавляет спан
`vacancy.answer`; `Scheduling` и HTTP-слой инструментируются Spring Boot
автоматически. В реальных микросервисах этот контекст выносится в
платформенный OTel Collector, а сервисы только экспортируют OTLP и
пробрасывают W3C `traceparent`.

## 4. Как границы контекстов видны в трейсах

| Контекст | Операция | Пример из Шага 5 | Длительность |
|---|---|---|---:|
| API / Delivery | `http post /api/vacancies/parse` | `parse-habr` | 2 247,71 мс |
| API / Delivery | `http post /api/vacancies/parse/async` | `parse-async-zarplata` | 4,77 мс (ответ 202) |
| API / Delivery | `http get /answer` | `answer-filter` | 5,33 мс |
| Job Scheduling | `task parseJobService.retryFailedJobs` | `scheduled-retry-error` | 12,29 мс |
| Job Scheduling | `task parseJobService.cleanupFinishedJobs` | `scheduled-cleanup` | 0,85 мс |
| Parsing | `vacancy.parse` | `parse-habr` | 2 166,68 мс |
| Parsing | `vacancy.html` | `parse-habr-warm` | 8,57 мс |
| Acquisition | `vacancy.fetch` + `http get` | `parse-habr` | 1 740,67 + 1 658,63 мс |
| Vacancy Catalog | `vacancy.persist` | `parse-habr-warm` | 2,76 мс |
| Vacancy Catalog | `vacancy.answer` | `answer-filter` | 2,78 мс |

Трейс `parse-async-zarplata` наглядно показывает границу контекстов и потоков:
корневой HTTP-спан завершается за 4,77 мс (API вернул `202` и `jobId`), а
дочерний `vacancy.parse` продолжает выполняться 508,80 мс в потоке
`vacancy-parser-4` под тем же `traceId`. Трейс `parse-habr-warm` показывает
вклад контекстов в тёплом режиме: сеть (`vacancy.fetch`/`http get`) — 536,11 мс,
разбор HTML — 8,57 мс, сохранение — 2,76 мс.

## 5. Принципы микросервисной архитектуры в монолите

| Принцип | Как применён | Честное ограничение |
|---|---|---|
| Единая ответственность | Каждый контекст — отдельные пакеты/классы с одной причиной изменения: загрузка, разбор, хранение, планирование, история, API, наблюдаемость | Всё в одном Maven-модуле и одном Spring-контексте |
| Владение данными | Только `Vacancy Catalog` работает с таблицей `vacancies`; только `Job Scheduling` — с картой `jobs`; только `Parse History` — с файлом истории | Одна H2 in-memory и общий `DataSource` |
| Явные контракты и антикоррупционные слои | Интерфейс `VacancyParser` скрывает разметку сайтов; `GlobalExceptionHandler` — HTTP-ошибки; DTO отделяют API от задач | `Vacancy` — общая JPA-сущность парсера, каталога и API |
| Слабая связанность | Внедрение через конструкторы и `@Qualifier("vacancyExecutor")`; контексты не создают друг друга вручную | Вызовы синхронные, в одном процессе, без сети и брокера |
| Ограниченное состояние | Очередь истории 200, карта задач ≤ 1000 с вытеснением, пул 4–8 потоков с очередью 100 | Нет распределённого лимита на несколько экземпляров |
| Асинхронная граница | `Job Scheduling` → `Parsing` через `CompletableFuture.supplyAsync` и пул; контекст трейсинга пробрасывается | Нет очереди сообщений и гарантий доставки между контекстами |
| Наблюдаемость по границам | Спаны и теги соответствуют контекстам; `traceId` в логах; метрики этапов и пула | In-memory Jaeger и sampling 100% только для демонстрации |

**Что изменилось бы при реальном разделении на микросервисы:**

1. `API` — шлюз или BFF, вызывает `Job Scheduling` и `Vacancy Catalog` по HTTP;
2. `Job Scheduling` — сервис-оркестратор с очередью (например, RabbitMQ/Kafka)
   и пулом воркеров; статусы задач — в его БД;
3. `Parsing` + `Acquisition` — сервис разбора, получающий команды из очереди,
   со своим HTTP-клиентом, кэшем и rate limit;
4. `Vacancy Catalog` — сервис каталога с собственной БД (PostgreSQL с
   триграммным индексом для подстрочного поиска и keyset-пагинацией);
5. `Parse History` — отдельный audit-сервис или поток событий;
6. `Observability` — OTel Collector, Jaeger с постоянным хранилищем,
   Prometheus и Grafana; `traceparent` пробрасывается между сервисами по W3C
   Trace Context, и один трейс, как сейчас между потоками монолита, охватит все
   сервисы.

## 6. Вывод

В проекте выделены семь ограниченных контекстов с явными ответственностями и
контрактами: Acquisition, Parsing, Vacancy Catalog, Job Scheduling, Parse
History, API / Delivery и сквозной Observability. Границы проведены по
пакетам и зависимостям, состояние принадлежит ровно одному контексту, а
распределённый трейсинг показывает переходы между контекстами и потоками.
Ограничения модульного монолита (общий процесс, одна БД, общее ядро `Vacancy`,
синхронные вызовы) зафиксированы явно; направление эволюции к микросервисам
описано в разделе 5.
