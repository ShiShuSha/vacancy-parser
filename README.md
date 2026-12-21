# Для проверяющего

Вся проверка, информация и итоги производительности расписаны здесь в README

Презентация - https://docs.google.com/presentation/d/1FX1cT4X6WoDO-6QXRqgN8Jli9rIUhZVc0PuxqjrJ458/edit?usp=sharing

# Parser - парсер вакансий Habr Career и Zarplata.ru

Spring Boot приложение, которое по ссылке на вакансию **напрямую запрашивает
страницу с сайта**, извлекает данные и сохраняет их в H2. Разбор выполняется в
кастомном пуле потоков, неудачные задачи повторяются по расписанию, а результаты
выдаются с фильтрацией, сортировкой и пагинацией.

Поддерживаемые сайты:

- `https://career.habr.com/vacancies/...`
- `https://zarplata.ru/vacancy/...`

Извлекаются: название, компания, зарплата, требования, город, дата размещения и URL.

## Быстрый запуск для проверяющего

Дополнительные настройки не нужны: база H2 работает в памяти, параметры пула и
таймаутов уже заданы в `application.properties`.

1. Откройте проект в IntelliJ IDEA (Maven-зависимости подтянутся автоматически).
2. Откройте `src/main/java/com/example/Parser/ParserApplication.java`.
3. Нажмите зелёную кнопку **Run** рядом с методом `main`.
4. Откройте `http://localhost:8080`.

Можно вообще не открывать IDE: дважды щёлкните `start.cmd` в корне проекта.
Скрипт запустит приложение и сам откроет браузер, когда сервер будет готов.

На стартовой странице есть кнопки для проверки:

- **Habr Career** и **Zarplata.ru** - разобрать реальную вакансию;
- **Асинхронно** - поставить задачу в пул и наблюдать её статус;
- **Показать /answer** - результаты из H2 с фильтрами, сортировкой и пагинацией;
- **Показать задачи** - список фоновых задач.

Альтернативный запуск из терминала:

```powershell
.\mvnw.cmd spring-boot:run
```

Linux / macOS:

```bash
./mvnw spring-boot:run
```

Требуется только **Java 21** и доступ в интернет к сайтам вакансий. Для
просмотра трейсов в Jaeger и дашбордов Grafana нужен Docker Desktop (см.
Шаг 5).

## Как парсер получает данные

- `HtmlFetchService` через `WebClient` выполняет HTTP-запрос к странице вакансии.
- HTML сразу разбирается в памяти через `jsoup` и JSON-LD.
- Сохранённые `.html`-файлы в проекте не используются: в корне проекта их нет.
- На диск попадает только журнал разборов `data/parse-history.log`.

## Шаг 1. Метрики Micrometer, Prometheus и Grafana

### Что добавлено

- В `pom.xml` подключены `spring-boot-starter-actuator` и
  `micrometer-registry-prometheus`.
- `ParserMetrics` измеряет полное время разбора, время этапов `fetch`, `html`,
  `persist`, считает успешные и ошибочные попытки и записи, сохранённые в H2.
- `VacancyParsingService` оборачивает этапы разбора в таймеры, а
  `VacancyService.upsert()` увеличивает счётчик `insert`/`update` только после
  успешного `repository.save()`.
- `ExecutorConfig` публикует размер пула, число активных потоков и очередь
  задач — это позволяет видеть, упирается ли приложение в пул при нагрузке.
- В `application.properties` открыты Actuator-эндпоинты и включены гистограммы
  HTTP-запросов для расчёта p95/p99.
- В `monitoring/` добавлен `docker-compose.yml` с Prometheus и Grafana.
  Datasource и дашборд подключаются автоматически при старте контейнеров.

### Actuator

| Эндпоинт | Назначение |
|----------|------------|
| `GET /actuator/health` | состояние приложения, БД, диска и liveness/readiness |
| `GET /actuator/info` | имя, описание и версия приложения |
| `GET /actuator/metrics` | список доступных метрик Micrometer |
| `GET /actuator/metrics/{name}` | значение конкретной метрики и её теги |
| `GET /actuator/prometheus` | все метрики в формате Prometheus |
| `GET /actuator/threaddump` | снимок всех потоков JVM в JSON |
| `GET /actuator/heapdump` | снимок heap в формате HPROF |

### Кастомные метрики

| Метрика Micrometer | Имя в Prometheus | Тип | Теги | Что показывает |
|--------------------|------------------|-----|------|----------------|
| `vacancy.parse.duration` | `vacancy_parse_duration_seconds` | Timer + histogram | `parser`, `result` | полное время разбора от проверки URL до сохранения в H2 |
| `vacancy.parse.stage.duration` | `vacancy_parse_stage_duration_seconds` | Timer + histogram | `stage` = `fetch` / `html` / `persist` | время загрузки страницы, разбора HTML и записи в БД |
| `vacancy.parses` | `vacancy_parses_total` | Counter | `parser`, `result` = `success` / `error` | количество успешных и ошибочных разборов |
| `vacancy.db.saved` | `vacancy_db_saved_total` | Counter | `operation` = `insert` / `update` | сколько записей реально попало в H2 |
| `vacancy.answer.served` | `vacancy_answer_served_total` | Counter | `mode` = `memory` / `database` | какой путь чтения обслужил `/answer` |
| `vacancy.parse.active` | `vacancy_parse_active` | Gauge | — | сколько разборов выполняется прямо сейчас |
| `vacancy.executor.pool.size` | `vacancy_executor_pool_size` | Gauge | — | текущее число потоков пула |
| `vacancy.executor.active` | `vacancy_executor_active` | Gauge | — | занятые потоки пула |
| `vacancy.executor.queued` | `vacancy_executor_queued` | Gauge | — | задачи, ожидающие в очереди |
| `vacancy.executor.max` | `vacancy_executor_max` | Gauge | — | максимальный размер пула |
| `http.server.requests` | `http_server_requests_seconds` | Timer + histogram | `method`, `uri`, `status`, `outcome` | throughput и latency HTTP-эндпоинтов |
| `jvm.gc.pause` | `jvm_gc_pause_seconds` | Timer | `gc`, `cause`, `action` | частота и длительность пауз GC |
| `jvm.memory.used` | `jvm_memory_used_bytes` | Gauge | `area`, `id` | использование heap и non-heap |

Метрики с точками Micrometer экспортирует в snake_case, а к счётчикам
добавляет суффикс `_total`. Например, `vacancy.parses` превращается в
`vacancy_parses_total`.

### Запуск и проверка

Запустите приложение:

```powershell
.\mvnw.cmd spring-boot:run
```

В другом терминале проверьте Actuator:

```powershell
curl.exe http://localhost:8080/actuator/health
curl.exe http://localhost:8080/actuator/info
curl.exe http://localhost:8080/actuator/metrics
curl.exe http://localhost:8080/actuator/metrics/vacancy.parses
curl.exe http://localhost:8080/actuator/metrics/vacancy.parse.duration
curl.exe http://localhost:8080/actuator/metrics/vacancy.db.saved
```

Разберите вакансию и посмотрите метрики в формате Prometheus:

```powershell
curl.exe -X POST "http://localhost:8080/api/vacancies/parse" `
  -H "Content-Type: application/json" `
  --data-binary "@parse-request.json"

curl.exe -s http://localhost:8080/actuator/prometheus | Select-String "vacancy_"
```

После первого HTTP-запроса появляется `http_server_requests_seconds`, после
первого разбора — `vacancy_parse_duration_seconds` и
`vacancy_parses_total{result="success"}`. Ошибочный разбор увеличивает
`vacancy_parses_total{result="error"}`, а успешное сохранение — 
`vacancy_db_saved_total{operation="insert"}` или `{operation="update"}`.

### Prometheus и Grafana

Запустите мониторинг (нужен Docker Desktop):

```powershell
docker compose -f monitoring/docker-compose.yml up -d
```

| Сервис | URL | Что смотреть |
|--------|-----|--------------|
| Prometheus | `http://localhost:9090` | `Status -> Targets`: цель `vacancy-parser` должна быть `UP` |
| Grafana | `http://localhost:3000` | логин `admin`, пароль `admin`; папка `Vacancy Parser`, дашборд `Vacancy Parser — производительность` |

Prometheus обращается к приложению по адресу
`host.docker.internal:8080`, поэтому приложение должно быть запущено на хосте.
Остановить мониторинг:

```powershell
docker compose -f monitoring/docker-compose.yml down
```

Дашборд содержит 18 панелей: HTTP throughput и latency p50/p95/p99, ошибки
4xx/5xx, количество разборов по результату, время разбора по парсеру, время
этапов `fetch` / `html` / `persist`, записи в H2, активные разборы и пул
потоков, heap, паузы и частоту GC, CPU и потоки JVM, а также добавленные на
Шаге 4 режим чтения `/answer` (`memory`/`database`) и долю запросов,
обслуженных через БД.

Скриншоты проверки дашборда (сделаны на Шаге 1, до добавления панелей 17–18):

![Grafana: HTTP throughput и latency](docs/screenshots/step1-grafana-overview.jpg)

![Grafana: этапы разбора и записи в H2](docs/screenshots/step1-grafana-details.jpg)

Основные PromQL-запросы дашборда:

```promql
# throughput HTTP
sum(rate(http_server_requests_seconds_count[1m]))

# p95 HTTP latency
histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket[5m])))

# успешные и ошибочные разборы
sum by (parser, result) (rate(vacancy_parses_total[1m]))

# p95 времени разбора
histogram_quantile(0.95, sum by (le, parser) (rate(vacancy_parse_duration_seconds_bucket[5m])))

# записи, попавшие в H2
sum by (operation) (rate(vacancy_db_saved_total[1m]))

# пауза GC
rate(jvm_gc_pause_seconds_sum[1m]) / clamp_min(rate(jvm_gc_pause_seconds_count[1m]), 0.000001)

# режим чтения /answer: память или база
sum by (mode) (rate(vacancy_answer_served_total[1m]))
```

### HTTP-запросы и thread dump

Снимок ответов Actuator на работающем приложении — в `docs/step5/actuator-check.txt`.
`GET /actuator/metrics/http.server.requests` возвращает `COUNT`, `TOTAL_TIME` (с) и
`MAX` (с) с тегами `method`, `uri`, `status`, `outcome`, `exception`; срез по
эндпоинту — `?tag=uri:/answer`. Из этой же гистограммы Prometheus считает
p50/p95/p99 (`histogram_quantile` по `http_server_requests_seconds_bucket`).

Например, на Шаге 4 `http_server_requests_seconds_count{uri="/answer"}` = 715 716
при средней 0,96 мс, а теги `outcome="CLIENT_ERROR", status="400"` отделяют
ошибки валидации от успешных разборов без парсинга логов. Первый запрос после
старта заметно медленнее из-за холодного старта JVM: в снимке по `/answer`
`MAX` — 44,74 мс при среднем 24,67 мс на двух запросах.

`/actuator/threaddump` в простое показал 60 потоков (RUNNABLE 25, TIMED_WAITING 19,
WAITING 16, BLOCKED 0), включая 10 `http-nio-8080-exec-*`, 4 `vacancy-parser-*`
и 1 `scheduling-*`. Под нагрузкой сняты два дампа (`docs/step2/thread-dump-load-1.txt`,
`-2.txt`): 110/109 потоков, 0 `BLOCKED`, 4 потока пула разбора, 12 HTTP-потоков
Tomcat и 15 потоков `ForkJoinPool.commonPool`; интерпретация — в
`docs/step2/report.md`.

### Что проверено

- `.\mvnw.cmd test` — 35 тестов на текущей ветке, включая `ParserMetricsTest` и `ParserTracingTest`.
- `/actuator/health` возвращает `UP`, `/actuator/info` — корректные данные приложения
  (кириллица в `info.app.description` экранирована Unicode-последовательностями,
  потому что `.properties` читаются как ISO-8859-1).
- `/actuator/prometheus` содержит кастомные метрики после успешного и
  ошибочного разбора.
- `/actuator/threaddump` возвращает снимок потоков (48 потоков в проверке).
- Prometheus поднялся, цель `vacancy-parser` в состоянии `UP`, запросы
  `up{job="vacancy-parser"}` и панели дашборда возвращают данные.
- Grafana автоматически загрузила datasource и дашборд
  `Vacancy Parser — производительность`; скриншоты лежат в
  `docs/screenshots/`.
- `docker compose -f monitoring/docker-compose.yml config` и JSON дашборда
  проходят синтаксическую проверку.

## Шаг 2. VisualVM, JMeter и JMH

### Что добавлено

- В `pom.xml` подключены `jmh-core` и `jmh-generator-annprocess` 1.37
  в `test` scope.
- `ParsingStrategiesBenchmark` сравнивает `for`, `Stream` и `parallelStream`
  на реалистичной HTML-фикстуре `src/test/resources/benchmark/habr-vacancy.html`.
- `load-tests/vacancy-parser.jmx` — JMeter-план с прогревом H2, конкурентным
  чтением `/answer`, синхронным разбором `POST /api/vacancies/parse` и
  чтением `/api/vacancies/jobs`.
- `load-tests/stub_server.py` — локальный HTTP-стаб на `8081`, который отдаёт
  детерминированную страницу вакансии вместо реального Habr.
- `scripts/` — установка инструментов, запуск приложения с JFR/GC-логом/JMX,
  запуск JMeter, снятие и анализ thread/heap dumps, запуск JMH.
- `docs/step2/` — отчёт, таблицы результатов, JFR-анализ, thread dumps,
  class histogram и скриншоты VisualVM.

### Как запустить

Установить VisualVM и JMeter в `tools/` (каталог исключён из git):

```powershell
.\scripts\setup-step2-tools.ps1
```

Собрать приложение и запустить его с JFR, GC-логом и JMX на `9010`:

```powershell
.\mvnw.cmd -DskipTests package
.\scripts\run-app-diagnostics.ps1
```

В другом терминале — нагрузочный тест и JMH:

```powershell
.\scripts\run-load-test.ps1
.\scripts\run-benchmarks.ps1
```

VisualVM: `tools\visualvm\bin\visualvm.exe`, подключение к `localhost:9010`
или к локальному PID приложения. JMeter GUI: `tools\jmeter\bin\jmeter.bat`,
план `load-tests/vacancy-parser.jmx`.

### JMH: for / Stream / parallelStream

| Страниц | `for`, мс/оп | `Stream`, мс/оп | `parallelStream`, мс/оп | Ускорение |
|--------:|-------------:|----------------:|------------------------:|----------:|
| 8 | 0,239 | 0,242 | 0,100 | 2,4× |
| 32 | 0,974 | 0,975 | 0,258 | 3,8× |
| 128 | 3,790 | 3,859 | 0,839 | 4,5× |

`for` и последовательный `Stream` работают одинаково, а `parallelStream` даёт
кратный выигрыш на CPU-bound разборе HTML. Полный лог:
`docs/step2/jmh-results.txt`.

### Нагрузочный тест JMeter

Один из стабильных прогонов: 50 250 запросов за 20,2 с, 0 ошибок.

| Запрос | Samples | Avg, мс | p95, мс | p99, мс | Throughput, req/s |
|--------|--------:|--------:|--------:|--------:|------------------:|
| `GET /answer` | 50 000 | 0,25 | 1 | 1 | 2508,91 |
| `POST /api/vacancies/parse` | 100 | 5,60 | 17 | 17 | 21,97 |
| `GET /api/vacancies/jobs` | 100 | 1,64 | 3 | 3 | 24,81 |

Read-сценарий держит ~2,5 тыс. req/s с p95 = 1 мс; синхронный разбор ограничен
пулом и записью в H2. Полная таблица: `docs/step2/jmeter-summary.md`.

![JMeter Dashboard](docs/step2/jmeter-report.png)

### VisualVM, JFR и дампы

Монитор VisualVM под нагрузкой:

![VisualVM Monitor](docs/step2/visualvm-monitor.png)

Heap dump, открытый в VisualVM:

![VisualVM Heap Dump](docs/step2/visualvm-heapdump.png)

Что показал профиль:

- CPU не является узким местом: JVM User в среднем 4,33 %, максимум 42,58 %;
  в hot methods доминирует сериализация Jackson, а не код парсера.
- Живой heap — 35,5 МБ; верхние классы: `byte[]`, `String`,
  `ConcurrentHashMap$Node`, `Object[]`. Утечки нет, после 50 тыс. запросов
  live set остаётся в районе 35–40 МБ при `-Xmx256m`.
- За 741 с: 130 young GC (avg 2,80 мс, max 11,92 мс) и 3 Full GC, вызванные
  снятием class histogram/heap dump, а не нагрузкой. Частые young GC —
  следствие аллокаций, а не длинных пауз.
- Thread dumps: 110/109 потоков, 0 `BLOCKED`, deadlock не обнаружен;
  4 потока `vacancy-parser-*`, 12 `http-nio-8080-exec-*`,
  15 `ForkJoinPool.commonPool-*`.
- Главные источники аллокаций: инфраструктура `parallelStream` (~20 %),
  буферы `byte[]`/`String` (HTTP + Jackson) и объекты Hibernate.

Найденные риски:

| Риск | Проявление | Что делать |
|------|------------|------------|
| `parallelStream` на маленькой выборке | ~20 % allocation pressure, частые young GC | последовательный stream для маленьких N или порог |
| `findAll()` + сортировка в памяти на каждый `/answer` | O(N log N) на запрос, Hibernate-аллокации | фильтры/пагинация/индексы в БД, DTO-проекции |
| Блокирующий `fetchHtmlBlocking()` в пуле | core=4, max=8, queue=100, `CallerRunsPolicy` | реактивная цепочка или отдельный bounded-пул |
| Общий `ForkJoinPool.commonPool` | 15 воркеров делят все `parallelStream` | отдельный пул или ограничение параллелизма |

Подробный отчёт с методикой, таблицами JFR, GC и heap: `docs/step2/report.md`.

### Что проверено

- `.\mvnw.cmd test` — 35 тестов на текущей ветке, `BUILD SUCCESS`.
- JMH — 9 конфигураций (3 стратегии × 3 размера).
- JMeter — 50 250 запросов, 0 ошибок; повторный прогон воспроизводит
  ~2,5 тыс. req/s.
- JFR — 75 с профиля, hot methods и allocation sites сохранены.
- Thread dumps — 2 снимка, 0 `BLOCKED`.
- Heap dump — 79,7 МБ HPROF, 35,5 МБ live, открывается в VisualVM.

## Шаг 3. Анализ памяти и GC

### Что добавлено

- `scripts/step3_memory_analysis.py` — полный прогон: сборка, HTML-стаб,
  приложение с GC-логом/JFR/JMX, пять сценариев, чекпоинты live heap,
  heap dump и отчёты Eclipse MAT.
- `scripts/parse_vacancies.py` — конкурентный клиент для `parse-burst`.
- `scripts/plot_step3_memory.py` — SVG-график used heap, сценариев и live set.
- `scripts/jfr_alloc_stacks.py` — аллокации JFR по классам и стекам; акцент на
  количестве сэмплов, а не на весах TLAB.
- `scripts/summarize_mat_report.py` — разбор HTML-отчётов MAT в Markdown.
- `scripts/summarize_jmh_gc.py` — сводка JMH `-prof gc` в Markdown.
- `load-tests/step3-read.jmx`, `load-tests/step3-parse.jmx` — JMeter-планы
  для конкурентного чтения и длительного разбора.
- `docs/step3/` — отчёт, GC/heap/JFR/MAT/JMH-сводки, CSV и график.
- `docs/step3/criteria-check.md` — историческая проверка на момент Шага 3.

### Как запустить

Приложение должно быть собрано; JMeter, VisualVM и Eclipse MAT — установлены
в `tools/` (каталог исключён из git):

```powershell
# Полный прогон Шага 3: ~2,5 минуты
python scripts\step3_memory_analysis.py --skip-build

# Пересобрать график и сводки из сохранённых артефактов
python scripts\plot_step3_memory.py
python scripts\jfr_alloc_stacks.py
python scripts\summarize_jmh_gc.py
```

Сырые JFR, HPROF, GC-лог и jstat-лог остаются в `diagnostics/step3/` и не
коммитятся. В репозиторий попадают сводки, CSV, скрипты и SVG.

### Что показал анализ

- **GC.** В простое и на `parse-burst` — 0 young GC; на `read-before-growth` —
  1 376 young GC/мин (avg 3,27 мс, p95 3,53 мс); на `parse-load` — 113 young GC/мин
  (avg 3,29 мс); на `read-after-growth` — 2 638 young GC/мин и 214 Full GC,
  52,48% времени в паузах.
- **Live heap.** 36,58 МБ на baseline → 39,72 МБ после 1 550 вакансий
  (+1,62 КиБ на вакансию инкрементально) → 73,78 МБ после 25 647 вакансий →
  83,59 МБ после конкурентного чтения.
- **Тяжёлые объекты (MAT).** `Vacancy` — 18,5 МиБ (28,77%), `SessionLocal` —
  12,8 МиБ (19,93%), `String` — 5,6 МиБ (8,67%), `LaunchedClassLoader` — 4,2 МиБ,
  `ParseJobService` — 3,7 МиБ.
- **Главная деградация — не парсинг, а чтение.** `/answer` на каждый запрос
  делает `findAll()` всей таблицы; после роста до 25 647 строк throughput упал
  с 5 363,64 до 87,92 req/s (в 61 раз), avg latency выросла с 3,38 до 209,25 мс.
- **JFR.** По весам `Instant` даёт 94,78%, но по сэмплам — 1,75%. В парсинге по
  сэмплам доминируют `byte[]` (28,84–30,18%); веса TLAB непригодны для атрибуции.
- **JMH `-prof gc`.** Около 68 КиБ аллокаций на HTML-страницу; `parallelStream`
  быстрее `for` в 2,3–5,6 раза при отличии по аллокациям не более 1,2%.

График: `docs/step3/memory-timeline.svg`. Подробный отчёт с методикой, таблицами
и рекомендациями: `docs/step3/report.md`. Историческая проверка критериев на
момент Шага 3: `docs/step3/criteria-check.md`; актуальная —
`docs/step5/criteria-check.md`.

## Шаг 4. Исправление деградации производительности

### Что исправлено

Прогон выполнен на тех же пяти сценариях и JMeter-планах, что и на Шаге 3,
но уже на исправленной сборке. В конце база содержала **31 923 вакансии**
против 25 647 на Шаге 3.

| Направление | Проблема Шага 3 | Что сделано |
|---|---|---|
| Повторные (N+1) запросы | `/answer` на каждый запрос делал `findAll()` всей таблицы; `upsert()` вызывал `save()` для detached-копии; парсер выбирался через `parallelStream` на каждый разбор | Гибридный `/answer`: до 2000 строк — `parallelStream`, выше — SQL-фильтры, сортировка и `Pageable`; кэш размера таблицы `cachedRowCount`; обновление управляемой сущности без `merge()`; последовательный выбор из кэшированного списка парсеров |
| Индексы | У `vacancies` был только уникальный индекс по `url` | Добавлены `idx_vacancy_city`, `idx_vacancy_company`, `idx_vacancy_title`, `idx_vacancy_publication_date`, `idx_vacancy_salary_value`; добавлено вычисляемое поле `salary_value` (`@JsonIgnore`) |
| Частые аллокации | Полное гидрирование таблицы; неограниченный рост карты задач между очистками; создание Timer/Counter на каждый вызов; regex, `NumberFormat` и `String.formatted()` на горячем пути | SQL-пагинация, немедленное ограничение карты задач (`max-count=1000`), кэш метров в `ParserMetrics`, `TextNormalizer`/`ParserSupport` без regex и `NumberFormat`, `StringBuilder` в истории, debug-логи, `salaryValue` считается один раз |
| Синхронизация потоков | `ReentrantLock` в `ParseHistoryService` при единственном писателе; очистка карты задач только по таймеру | Лишний lock убран; добавлен CAS-флаг `trimming` и `enforceJobLimit()` при создании/завершении задачи; `AtomicLong` для размера таблицы; кэши метрик через `ConcurrentHashMap` + `putIfAbsent` |

Параметры в `application.properties`:

- `parser.answer.in-memory-threshold=2000` — порог памяти/SQL для `/answer`;
- `parser.job.cleanup-delay-ms=60000` — очистка задач раз в минуту вместо 300 с;
- `server.tomcat.max-keep-alive-requests=10000` — переиспользование keep-alive
  соединений под высоким throughput.

**Индексы и честное ограничение.** Фильтры по городу, компании и названию
используют `lower(column) LIKE '%...%'`, поэтому ведущий `%` не даёт B-tree
индексу ускорить саму подстроковую фильтрацию (символы `%`, `_`, `\` при этом
экранируются и ищутся буквально). Индексы по `city`, `company`, `title`
проверены через JDBC metadata и пригодятся для точных/префиксных запросов;
реально в SQL-пагинации индексы помогают сортировке и `LIMIT/OFFSET` по
`publication_date` и `salary_value`. Главный выигрыш дал отказ от чтения всей
таблицы в память.

### Результаты до и после

| Сценарий | Метрика | Шаг 3 | Шаг 4 | Изменение |
|---|---|---:|---:|---:|
| `read-before-growth` | Throughput, req/s | 5 363,64 | 5 372,45 | +0,2% |
| `parse-load` | Throughput, req/s | 1 612,16 | 2 032,59 | +26,1% |
| `parse-load` | Avg latency, мс | 2,36 | 1,87 | −20,8% |
| `read-after-growth` | Throughput, req/s | 87,92 | **18 529,52** | **×211** |
| `read-after-growth` | Avg latency, мс | 209,25 | 0,96 | **−218×** |
| `read-after-growth` | p99 latency, мс | 421,00 | 5,00 | −84× |
| `read-after-growth` | Реальные Full GC | 214 | **0** | — |
| `read-after-growth` | Доля времени в GC-паузах | 52,48% | **2,63%** | — |
| `read-after-growth` | Young GC/мин | 2 638,3 | 665,3 | −75% |
| `read-after-growth` | Live heap после чтения, МБ | 83,59 | **57,96** | — |
| `read-after-growth` | Байт на добавленную вакансию | ~1 926 | ~696 | −64% |

Ошибок во всех сценариях — 0. `read-before-growth` идёт по пути в памяти
(1 550 ≤ 2000 строк), поэтому его показатели ожидаемо остались на уровне
Шага 3; это подтверждает, что ускорение `read-after-growth` дал SQL-путь.

Полные таблицы Шага 4:

- `docs/step4/load-summary.md` — JMeter (warmup, `parse-burst`, `read-before-growth`, `parse-load`, `read-after-growth`);
- `docs/step4/gc-summary.md`, `gc-events.csv` — Young/Full GC, паузы, live heap;
- `docs/step4/heap-growth.md`, `heap-growth.csv` — live heap по чекпоинтам;
- `docs/step4/jfr-alloc-stacks.md`, `jfr-*-analysis.txt` — аллокации JFR;
- `docs/step4/class-histogram-summary.txt` — histogram после нагрузки;
- `docs/step4/memory-timeline.svg` — график used heap, live set и сценариев;
- `docs/step4/prometheus-metrics.txt` — финальный scrape Prometheus;
- `docs/step4/criteria-check.md` — проверка по официальным критериям.

Главный график Шага 4: `docs/step4/memory-timeline.svg`. Подробный отчёт с
методикой, таблицами, JFR и ограничениями: `docs/step4/report.md`.

### Новая метрика и Grafana

Добавлена метрика `vacancy.answer.served` (`vacancy_answer_served_total`,
Counter, тег `mode=memory|database`). В финальном scrape:

- `vacancy_answer_served_total{mode="memory"}` = 160 829;
- `vacancy_answer_served_total{mode="database"}` = 554 887;
- `http_server_requests_seconds_count{uri="/answer"}` = 715 716 (сумма
  `memory + database` совпадает с HTTP-счётчиком);
- `vacancy_parses_total{parser="habr",result="success"}` = 31 923;
- `vacancy_db_saved_total{operation="insert"}` = 31 923.

В дашборд `monitoring/grafana/dashboards/vacancy-parser.json` добавлены панели
17 «Режим чтения /answer: память или база» и 18 «Доля /answer, обслуженных
через БД» (всего 18 панелей).

### Как запустить и проверить

```powershell
# 35 тестов и сборка
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package

# Полный прогон Шага 4 (~2,5 минуты; JMeter и стаб берутся из tools/ и load-tests/)
python scripts\step4_performance_analysis.py --skip-build

# Пересобрать только график и JFR-таблицы из diagnostics/step4
python scripts\plot_step4_memory.py
python scripts\jfr_alloc_stacks.py `
  --jfr-dir diagnostics\step4 `
  --step-label "Шага 4" `
  --output docs\step4\jfr-alloc-stacks.md
```

Сырые JFR, HPROF, GC-лог, jstat и JMeter JTL остаются в `diagnostics/step4/` и
исключены из git. В репозиторий попадают сводки, CSV, SVG, скрипты и отчёт.
Проверка по официальным критериям оценивания: `docs/step5/criteria-check.md`
(историческая на момент Шага 4 — `docs/step4/criteria-check.md`).

## Шаг 5. OpenTelemetry, Jaeger и диаграммы выполнения запросов

### Что добавлено

- В `pom.xml` подключены `spring-boot-micrometer-tracing-opentelemetry`,
  `micrometer-tracing-bridge-otel` и `opentelemetry-exporter-otlp`: спаны
  создаются через Micrometer Tracing (`Tracer`) и экспортируются в Jaeger v2
  по OTLP HTTP (`http://localhost:4318/v1/traces`).
- В `application.properties` включены `management.tracing.sampling.probability=1.0`
  (для демонстрации), экспорт OTLP HTTP с таймаутом 5 с и
  `logging.pattern.correlation=[traceId=%X{traceId:-},spanId=%X{spanId:-}]`.
- `tracing/ParserTracing` — обёртка над `Tracer` со `SpanScope`: теги, события,
  ошибки, длительность и идемпотентное закрытие спана.
- `VacancyParsingService` создаёт спаны `vacancy.parse` → `vacancy.fetch`
  (+ автоматический клиентский `http get` от `WebClient`) / `vacancy.html` /
  `vacancy.persist`, проставляет теги (`vacancy.parser`, `vacancy.url`,
  `vacancy.html.size`, `vacancy.title`, `vacancy.id`) и пишет INFO-логи времени
  каждого этапа и итога.
- `AnswerController` создаёт спан `vacancy.answer` с параметрами запроса и
  размерами выдачи (`total`, `returned`).
- `ExecutorConfig` оборачивает пул в `ContextExecutorService.wrap(...)`, а
  `WebClientConfig` передаёт `ObservationRegistry` в `WebClient.Builder`:
  контекст трейса пробрасывается из HTTP-потока и `@Scheduled` в рабочие потоки
  `vacancy-parser-N`.
- В `monitoring/docker-compose.yml` добавлен Jaeger v2
  (`jaegertracing/jaeger:2.23.0`, порты `16686`, `4317`, `4318`).
- `scripts/step5_trace_report.py` загружает трейсы из Jaeger API v3 и строит
  SVG-диаграммы и сводку `docs/step5/trace-spans.md`.
- Добавлен `ParserTracingTest` (4 теста); всего тестов — 35.

### Спаны и время этапов

Полный синхронный разбор Habr Career в тёплом режиме (`parse-habr-warm`):

```text
http post /api/vacancies/parse            602,57 мс  (SERVER)
└─ vacancy.parse                          600,11 мс  (INTERNAL)
   ├─ vacancy.fetch                       588,33 мс  (INTERNAL)
   │  └─ http get                         536,11 мс  (CLIENT, career.habr.com)
   ├─ vacancy.html                          8,57 мс  (INTERNAL)
   └─ vacancy.persist                       2,76 мс  (INTERNAL)
```

Холодный первый разбор (`parse-habr`) занимает 2 247,71 мс: 1 740,67 мс —
`fetch` (из них 1 658,63 мс — `http get`), 89,47 мс — разбор HTML, 335,19 мс —
первая вставка в H2. В асинхронном разборе (`parse-async-zarplata`) HTTP-спан
завершается за 4,77 мс с кодом `202`, а дочерний `vacancy.parse` продолжает
работу 508,80 мс в потоке пула под тем же `traceId`.

Логи этапов содержат время и `traceId`/`spanId` из MDC:

```text
... [acancy-parser-1] [traceId=e794c2b1...,spanId=7f8bbb00...] c.e.P.service.VacancyParsingService : Этап fetch завершён за 1739.104 мс (parser=habr, url=..., traceId=..., spanId=...)
... [acancy-parser-1] [traceId=e794c2b1...,spanId=e5200ba9...] c.e.P.service.VacancyParsingService : Разбор завершён: parser=habr, result=success, total=2166.114 мс (fetch=1739.104 мс, html=88.503 мс, persist=323.470 мс), ...
```

Полные строки — в `docs/step5/logs-excerpt.txt`, выдержка метрик — в
`docs/step5/prometheus-metrics-excerpt.txt`.

### Трейсы и диаграммы

Снято 10 реальных трейсов (сырые ответы Jaeger API v3 — в
`docs/step5/traces/`, диаграммы — в `docs/step5/diagrams/`, сводные таблицы
спанов — в `docs/step5/trace-spans.md`):

| Трейс | Что показывает | Длительность | Trace ID |
|---|---|---:|---|
| `parse-habr` | первый (холодный) разбор Habr Career | 2,25 с | `e794c2b1131ca3e68ad4dcab8de05509` |
| `parse-habr-warm` | повторный (тёплый) разбор Habr Career | 602,6 мс | `029823c5dc4b8f47c8ea3c38775a1945` |
| `parse-zarplata` | разбор Zarplata.ru (599 182 символа HTML) | 760,7 мс | `a3f80f78acb1f998f451fca4d0f4702b` |
| `parse-async-zarplata` | HTTP 202 за 4,77 мс → `vacancy.parse` в пуле | 510,1 мс | `78683d50d76fa3eac0fd39b69359ed91` |
| `parse-error` | неподдерживаемый сайт: 400 и `ERROR` на спане | 8,07 мс | `46a676512324303db4f46536956e0f65` |
| `answer-filter` | `/answer` с фильтром `city=Москва`, `sortBy=salary` | 5,33 мс | `f023da2d1b56543fdbdebb5a1a159df3` |
| `answer-unfiltered` | первый запрос `/answer` без фильтров (холодный) | 56,3 мс | `448c41f2f43193062b39518a01d7f94c` |
| `scheduled-retry` | плановый `retryFailedJobs` без кандидатов | 1,03 мс | `ab6459bd232cde289e4f2e53e913342e` |
| `scheduled-retry-error` | повтор упавшей задачи: дочерний спан с ошибкой | 12,8 мс | `cc9af09e2cf343179ea30fe905152f7d` |
| `scheduled-cleanup` | плановая `cleanupFinishedJobs` | 0,85 мс | `4d929d586413b28f56aa4fcca4b4e077` |

Пример диаграммы (SVG, открывается в браузере):

![Диаграмма синхронного разбора Habr Career](docs/step5/diagrams/trace-parse-habr.svg)

Скриншоты Jaeger (`http://localhost:16686`):

![Поиск трейсов в Jaeger](docs/screenshots/step5-jaeger-search.png)

![Трейс разбора Habr Career в Jaeger](docs/screenshots/step5-jaeger-parse-habr.png)

![Асинхронный разбор в Jaeger](docs/screenshots/step5-jaeger-parse-async.png)

### Jaeger в Docker

```powershell
docker compose -f monitoring/docker-compose.yml up -d
# UI:    http://localhost:16686
# Поиск: http://localhost:16686/search?service=Parser&operation=vacancy.parse&lookback=1h
```

Jaeger v2 хранит трейсы в памяти: после перезапуска контейнера они пропадают.
Для демонстрации сэмплируется 100% трейсов; в production вероятность стоит
снизить, а OTLP endpoint `management.opentelemetry.tracing.export.otlp.endpoint`
вынести в окружение. Без запущенного Jaeger приложение и метрики Prometheus
продолжают работать — просто спаны не сохраняются.

### Анализ сложности и bounded contexts

- `docs/step5/complexity-analysis.md` — обоснование `ConcurrentHashMap` вместо
  synchronized map (O(1), CAS, корзинные блокировки, амортизированная очистка),
  пример `O(n)` vs `O(log n)` на `/answer` (память `O(n log n)` против
  SQL-пагинации по индексу `O(log n + offset + s)` с `O(s)` памяти; рост
  throughput ×211 на Шаге 4), `AtomicLong`/`AtomicInteger`, `upsert` по
  уникальному индексу и честные ограничения `LIKE '%...%'`/`COUNT(*)`.
- `docs/step5/bounded-contexts.md` — 7 ограниченных контекстов (Acquisition,
  Parsing, Vacancy Catalog, Job Scheduling, Parse History, API / Delivery,
  Observability), их контракты, владение данными, отражение границ в трейсах и
  честные ограничения модульного монолита.

### Как запустить и проверить

```powershell
# 35 тестов и сборка
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package

# Jaeger + Prometheus + Grafana
docker compose -f monitoring/docker-compose.yml up -d

# Запуск приложения
java -Xms256m -Xmx256m -jar target\Parser-0.0.1-SNAPSHOT.jar

# Реальный разбор и чтение
curl.exe -s -X POST http://localhost:8080/api/vacancies/parse -H "Content-Type: application/json" -d "{\"url\":\"https://career.habr.com/vacancies/1000168362\"}"
curl.exe -s "http://localhost:8080/answer?page=0&size=10"

# Пересобрать диаграммы из сохранённых JSON (Jaeger не нужен)
python scripts\step5_trace_report.py
```

Подробный отчёт: `docs/step5/report.md`. Артефакты: `docs/step5/traces/`,
`docs/step5/diagrams/`, `docs/step5/trace-spans.md`, `docs/step5/logs-excerpt.txt`,
`docs/step5/prometheus-metrics-excerpt.txt`, `docs/screenshots/step5-jaeger-*.png`.
Проверка по официальным критериям: `docs/step5/criteria-check.md`.

## Соответствие критериям оценивания

Официальная таблица критериев (максимум 40 баллов): 5 + 7 + 12 + 16.
Актуальная проверка на текущей ветке: `docs/step5/criteria-check.md`.

| № | Критерий | Баллы | Где реализовано | Как проверить | Статус |
|---|---|---:|---|---|---|
| 1 | Подключение Spring Boot Actuator: health, info, metrics, thread dump, HTTP-запросы | 5 | `application.properties`, `ParserMetrics`, стандартные метрики Micrometer | `/actuator/health`, `/actuator/info`, `/actuator/metrics`, `/actuator/threaddump`; `docs/step2/thread-dump-load-1.txt`; `docs/step5/prometheus-metrics-excerpt.txt` | ✅ |
| 2 | Prometheus + Grafana, JMeter throughput/latency, корректные `@Transactional`, индексы на таблице | 7 | `micrometer-registry-prometheus`, `monitoring/` (18 панелей), JMeter-планы, `@Transactional` в `VacancyService`, 5 новых индексов в `Vacancy` (всего 6 с уникальным по `url`) | `docs/step4/load-summary.md`, `docs/step4/report.md`, дашборд Grafana, `docs/screenshots/`, тест `VacancyServiceIntegrationTest.createsIndexesForFilterAndSortColumns()` | ✅ |
| 3 | Кастомные метрики Micrometer, JMH для многопоточных решений, анализ GC, графики Grafana | 12 | `ParserMetrics` (таймеры, счётчики, histogram), `ParsingStrategiesBenchmark`, `docs/step3` и `docs/step4` | `docs/step2/jmh-results.txt`, `docs/step3/gc-summary.md`, `docs/step3/jfr-alloc-stacks.md`, `docs/step4/gc-summary.md`, `docs/step4/prometheus-metrics.txt`, `docs/step4/memory-timeline.svg`, `docs/step5/prometheus-metrics-excerpt.txt` | ✅ |
| 4 | OpenTelemetry: распределённый трейсинг и логирование, анализ алгоритмической сложности, bounded contexts | 16 | `ParserTracing`, спаны этапов в `VacancyParsingService`, спан `vacancy.answer`, экспорт OTLP HTTP в Jaeger v2, `ContextExecutorService.wrap`, корреляция логов `traceId`/`spanId`, 10 трейсов и SVG-диаграмм, `docs/step5/complexity-analysis.md`, `docs/step5/bounded-contexts.md` | `docs/step5/report.md`, `docs/step5/trace-spans.md`, `docs/step5/diagrams/`, `docs/step5/logs-excerpt.txt`, `docs/screenshots/step5-jaeger-*.png`, `docs/step5/criteria-check.md`, тест `ParserTracingTest` | ✅ |

Критерии 1–4 закрыты — **40 из 40 баллов**. Артефакты Шага 3 и подробная
проверка: `docs/step3/report.md`, `docs/step3/criteria-check.md`. Артефакты
Шага 4: `docs/step4/report.md`, `docs/step4/criteria-check.md`. Артефакты
Шага 5: `docs/step5/report.md`, `docs/step5/criteria-check.md`. Тесты:
`.\mvnw.cmd test` — 35 тестов, `BUILD SUCCESS`.

## Проверка по шагам

### 1. Разбор вакансии Habr Career

На стартовой странице нажмите **Habr Career** или выполните:

```powershell
curl.exe -X POST "http://localhost:8080/api/vacancies/parse" `
  -H "Content-Type: application/json" `
  --data-binary "@parse-request.json"
```

Ожидается `200 OK` и данные, полученные с реальной страницы:

```json
{
  "title": "Automation QA (Java)",
  "company": "ITK academy",
  "salary": "до 90 000 ₽",
  "requirements": "Инженер по автоматизации тестирования; Junior; Git; SQL; Java; Spring Boot; CI/CD; TestNG; Selenium; JSON",
  "city": "Таганрог",
  "publicationDate": "2026-11-22",
  "url": "https://career.habr.com/vacancies/1000168362",
  "id": 1
}
```

Ссылку можно изменить на любую другую вакансию Habr Career.

### 2. Разбор вакансии Zarplata.ru

Нажмите **Zarplata.ru** или выполните:

```powershell
curl.exe -X POST "http://localhost:8080/api/vacancies/parse" `
  -H "Content-Type: application/json" `
  --data-binary "@parse-zarplata-request.json"
```

Ожидается `200 OK`:

```json
{
  "title": "Бухгалтер",
  "company": "ООО Запсибгазпром-Газификация",
  "salary": "от 60 000 ₽ за месяц на руки",
  "requirements": "Профессиональный пользователь ПК, 1С, Excel, Контур; ...",
  "city": "Тюмень",
  "publicationDate": "2026-10-29",
  "url": "https://zarplata.ru/vacancy/138963182",
  "id": 2
}
```

### 3. Результаты из H2: фильтрация, сортировка и пагинация

```powershell
curl.exe "http://localhost:8080/answer?page=0&size=10&sortBy=publicationDate&direction=desc"
```

Пример с фильтрами:

```powershell
curl.exe "http://localhost:8080/answer?city=Тюмень&title=Бухгалтер&sortBy=salary&direction=desc&page=0&size=5"
```

Параметры:

| Параметр    | По умолчанию      | Описание |
|-------------|-------------------|----------|
| `page`      | `0`               | номер страницы, начиная с 0 |
| `size`      | `10`              | размер страницы, от 1 до 100 |
| `sortBy`    | `publicationDate` | `id`, `title`, `company`, `salary`, `city`, `publicationDate` |
| `direction` | `desc`            | `asc` или `desc` |
| `city`      | —                 | вхождение подстроки без учёта регистра |
| `company`   | —                 | вхождение подстроки без учёта регистра |
| `title`     | —                 | вхождение подстроки без учёта регистра |

До `parser.answer.in-memory-threshold=2000` строк фильтрация и сортировка
выполняются конвейером `findAll().parallelStream().filter(...).sorted(...)`;
выше порога фильтры, сортировка и пагинация уходят в SQL (`Specification` +
`Pageable`), и в память читается только страница. Спецсимволы `%`, `_` и `\` в
фильтрах ищутся буквально.

Пример ответа:

```json
{
  "content": [
    {
      "title": "Бухгалтер",
      "company": "ООО Запсибгазпром-Газификация",
      "salary": "от 60 000 ₽ за месяц на руки",
      "requirements": "...",
      "city": "Тюмень",
      "publicationDate": "2026-10-29",
      "url": "https://zarplata.ru/vacancy/138963182",
      "id": 2
    }
  ],
  "page": 0,
  "size": 10,
  "totalElements": 1,
  "totalPages": 1,
  "sortBy": "publicationDate",
  "direction": "desc",
  "filters": {
    "city": "Тюмень"
  }
}
```

### 4. Асинхронный разбор и фоновые задачи

```powershell
curl.exe -X POST "http://localhost:8080/api/vacancies/parse/async" `
  -H "Content-Type: application/json" `
  --data-binary "@parse-request.json"
```

Ответ `202 Accepted` содержит `id` задачи. Статус:

```powershell
curl.exe "http://localhost:8080/api/vacancies/jobs/{id}"
```

Все задачи:

```powershell
curl.exe "http://localhost:8080/api/vacancies/jobs"
```

Задача выполняется в `ThreadPoolExecutor`. Если она завершилась ошибкой,
`@Scheduled`-метод `retryFailedJobs()` повторит её (до 3 попыток).

### 5. Файловая история и демон-поток

После любого разбора откройте файл `data/parse-history.log`. В нём по одной
строке на событие:

```text
2026-11-03T10:15:30.123Z | START  | https://career.habr.com/vacancies/1000168362 | jobId=..., attempt=1
2026-11-03T10:15:31.456Z | DONE   | https://career.habr.com/vacancies/1000168362 | jobId=..., id=1, title=Automation QA (Java)
```

Запись выполняет отдельный демон-поток `parse-history-writer`. События проходят
через ограниченную `ArrayBlockingQueue`, а файл пишет только этот поток через
открытый `BufferedWriter` — внешняя блокировка не нужна.

### 6. Проверка ошибки

Файл `parse-empty.json` содержит пустой URL:

```powershell
curl.exe -X POST "http://localhost:8080/api/vacancies/parse" `
  -H "Content-Type: application/json" `
  --data-binary "@parse-empty.json"
```

Ожидается `400 Bad Request` в формате `ProblemDetail`.

### 7. Консоль H2

Откройте `http://localhost:8080/h2-console`.

- JDBC URL: `jdbc:h2:mem:vacancydb`
- User Name: `sa`
- Password: пусто

Таблица: `VACANCIES`.

### 8. Unit-тесты

```powershell
.\mvnw.cmd test
```

Ожидается `BUILD SUCCESS` и 35 тестов:

- `VacancyParserTest` — 5 тестов разбора HTML-структур Habr и Zarplata, включая извлечение требований из блока «Требования» и из строки «Навыки/Квалификация/Специализации»;
- `VacancyServiceTest` — 9 тестов фильтрации, сортировки, пагинации, SQL-пути, кэша размера таблицы и upsert без `merge`;
- `VacancyServiceIntegrationTest` — 5 интеграционных тестов: индексы через JDBC metadata, SQL-фильтрация/сортировка/пагинация, экранирование `%` и `_`, upsert за 2 prepared statement;
- `ParseJobTest` — 4 теста переходов состояния фоновой задачи;
- `ParseJobServiceTest` — 3 теста таймаута, очистки и немедленного ограничения карты задач;
- `ParseHistoryServiceTest` — 1 тест файловой истории;
- `ParserMetricsTest` — 3 теста счётчиков, таймеров, gauge активных разборов и кэша метров;
- `ParserTracingTest` — 4 теста спанов OpenTelemetry: теги/события, порядок закрытия scope и спана, запись ошибки, пустые traceId/spanId;
- `ParserApplicationTests` — 1 тест загрузки контекста Spring Boot.

## Эндпоинты

| Метод | URL | Назначение |
|-------|-----|------------|
| `GET`  | `/` | демо-страница для проверки |
| `POST` | `/api/vacancies/parse` | запросить страницу с сайта, разобрать в памяти и сохранить; ждёт результат |
| `POST` | `/api/vacancies/parse/async` | поставить задачу в пул и сразу вернуть `id` |
| `GET`  | `/api/vacancies/jobs` | список задач разбора |
| `GET`  | `/api/vacancies/jobs/{id}` | состояние задачи и результат |
| `GET`  | `/answer` | результаты из H2: фильтры, сортировка, пагинация |
| `GET`  | `/actuator/health` | состояние приложения и БД |
| `GET`  | `/actuator/info` | информация о приложении |
| `GET`  | `/actuator/metrics` | метрики Micrometer |
| `GET`  | `/actuator/prometheus` | метрики в формате Prometheus |
| `GET`  | `/actuator/threaddump` | снимок потоков JVM |
| `GET`  | `/actuator/heapdump` | снимок heap в формате HPROF |
| `GET`  | `/h2-console` | веб-консоль H2 |

Интерфейсы мониторинга (запускаются через `docker compose -f monitoring/docker-compose.yml up -d`):

- Prometheus — `http://localhost:9090`;
- Grafana — `http://localhost:3000` (`admin` / `admin`);
- Jaeger — `http://localhost:16686` (трейсы сервиса `Parser`, приём OTLP HTTP на порту `4318`).

Ошибки возвращаются в формате `ProblemDetail`:

- `400` — пустой/некорректный URL, неподдерживаемый сайт;
- `404` — задача не найдена;
- `502` — сайт недоступен или разметка не распознана;
- `504` — синхронный запрос не успел завершиться, задача продолжает работу в фоне.

## Как реализована многопоточность

- **Кастомный `ExecutorService`** - `ExecutorConfig` создаёт `ThreadPoolExecutor`
  с собственным daemon-`ThreadFactory`, ограниченной `ArrayBlockingQueue` и
  `CallerRunsPolicy`. Разборы запускаются через `CompletableFuture` в этом пуле.
- **Простые потоки** - `ParseHistoryService` создаёт обычный `Thread` с
  `Runnable` (`this::writeLoop`) и запускает его как daemon.
- **`@Scheduled`** - `ParseJobService.retryFailedJobs()` раз в минуту ищет
  неудачные задачи и повторяет их (до 3 попыток); `cleanupFinishedJobs()`
  раз в минуту удаляет завершённые задачи старше `retention-minutes`.
- **Блокирующие структуры и синхронизация** - `ArrayBlockingQueue` в пуле и в
  истории; `ConcurrentHashMap` для задач и кэшей метрик; `AtomicBoolean`
  (включая CAS-флаг `trimming` для ограничения карты задач), `AtomicInteger`,
  `AtomicReference` и `AtomicLong` (`cachedRowCount`); отдельный
  `ReentrantLock` в истории не используется, потому что файл пишет только
  демон-поток `parse-history-writer`.
- **Собственное файловое хранилище** - `data/parse-history.log`.
- **`parallelStream`** - `VacancyService.getAnswer()` до 2000 строк (порог
  `parser.answer.in-memory-threshold`) фильтрует и сортирует вакансии
  параллельным потоком, затем применяет пагинацию; выше порога фильтры,
  сортировка и пагинация выполняются в SQL через `Specification` и `Pageable`.
- **WebClient** - HTTP-запрос к сайту; HTML обрабатывается в памяти и не
  сохраняется на диск.
- **H2 + Spring Data JPA** - хранение и выдача результатов; повторный разбор
  того же URL обновляет запись, а не создаёт дубликат.

## Структура проекта

```text
src/main/java/com/example/Parser
├── config/       — пул потоков и WebClient
├── controller/   — REST-контроллеры и обработка ошибок
├── dto/          — запросы/ответы API
├── exception/    — исключения парсера
├── job/          — состояние фоновой задачи
├── metrics/      — кастомные метрики Micrometer
├── model/        — JPA-сущность Vacancy
├── parser/       — парсеры Habr и Zarplata, ParserSupport и извлечение секций
├── repository/   — Spring Data JPA
├── service/      — загрузка страницы, разбор, сохранение, история, выдача
├── tracing/      — спаны OpenTelemetry: ParserTracing и SpanScope
└── util/         — TextNormalizer без regex на горячем пути

src/main/resources/static/index.html — демо-страница проверки

monitoring/
├── docker-compose.yml — Prometheus + Grafana + Jaeger v2
├── prometheus/        — конфигурация scrape
└── grafana/           — datasource и дашборд

load-tests/
├── vacancy-parser.jmx — JMeter-план
├── step3-read.jmx     — конкурентное чтение /answer
├── step3-parse.jmx    — длительный разбор
└── stub_server.py     — локальный HTML-стаб

scripts/               — запуск, диагностика, JMH, JFR, MAT, нагрузочные тесты и step5_trace_report.py
docs/screenshots/      — скриншоты Grafana и Jaeger
docs/step2/            — отчёт, JFR, дампы и скриншоты Шага 2
docs/step3/            — отчёт, GC/heap/JFR/MAT/JMH-сводки и график Шага 3
docs/step4/            — отчёт, JMeter/GC/heap/JFR-сводки, график и проверка Шага 4
docs/step5/            — отчёт, трейсы, диаграммы, логи, анализ сложности, bounded contexts
```

## Примечания

- База `jdbc:h2:mem:vacancydb` хранится в памяти: после перезапуска данные
  очищаются. Журнал `data/parse-history.log` сохраняется между запусками.
- Если порт `8080` занят, укажите другой в `application.properties`
  (`server.port=8081`).
- Сайты могут ограничивать автоматические запросы (капча, 403). В этом случае
  используйте другую ссылку на вакансию или повторите запрос позже.
- Requirements(требования) может быть пустым, так как у вакансий разные названия требований.
- Для Grafana и Jaeger нужен запущенный Docker Desktop; приложение при этом
  продолжает работать на хосте на порту `8080`. Jaeger v2 хранит трейсы в
  памяти, а для демонстрации сэмплируется 100% трейсов
  (`management.tracing.sampling.probability=1.0`); в production вероятность
  стоит снизить. Если Jaeger не запущен, приложение и метрики Prometheus
  работают, но спаны не сохраняются.

## Прогресс по шагам задания

- [x] **Шаг 1.** Сбор метрик Micrometer + Prometheus: Actuator, время разбора,
  успешные и ошибочные разборы, записи в H2, дашборд Grafana.
- [x] **Шаг 2.** VisualVM и JMeter: профилирование, thread/heap dumps, JMH,
  нагрузочное тестирование эндпоинтов. Подробности: `docs/step2/report.md`.
- [x] **Шаг 3.** Анализ памяти и GC: частота сборок, самые тяжёлые объекты,
  влияние парсинга на heap. Подробности: `docs/step3/report.md`.
- [x] **Шаг 4.** Поиск и исправление деградации: N+1, индексы, лишние
  аллокации, синхронизация потоков. Подробности: `docs/step4/report.md`.
- [x] **Шаг 5.** OpenTelemetry и Jaeger: распределённый трейсинг этапов
  парсинга, логи времени с `traceId`/`spanId`, 10 диаграмм выполнения
  запросов, анализ алгоритмической сложности и bounded contexts.
  Подробности: `docs/step5/report.md`. Итог по критериям: **40/40**.
