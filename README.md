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

Требуется только **Java 21** и доступ в интернет к сайтам вакансий.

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

Дашборд содержит панели: HTTP throughput и latency p50/p95/p99, ошибки
4xx/5xx, количество разборов по результату, время разбора по парсеру, время
этапов `fetch` / `html` / `persist`, записи в H2, активные разборы и пул
потоков, heap, паузы и частоту GC, CPU и потоки JVM.

Скриншоты проверки дашборда:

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
```

### Что проверено

- `.\mvnw.cmd test` — 19 тестов, включая `ParserMetricsTest`.
- `/actuator/health` возвращает `UP`, `/actuator/info` — данные приложения.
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

- `.\mvnw.cmd test` — 19 тестов, `BUILD SUCCESS`.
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
- `docs/step3/criteria-check.md` — проверка проекта по критериям оценивания.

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
и рекомендациями: `docs/step3/report.md`. Проверка критериев:
`docs/step3/criteria-check.md`.

## Соответствие критериям оценивания

| № | Критерий | Где реализовано | Как проверить                                                                     |
|---|----------|-----------------|-----------------------------------------------------------------------------------|
| 1 | Минимально рабочий сервис на Spring Boot с unit-тестами (6) | `ParserApplication`, контроллеры, сервисы; тесты `VacancyParserTest`, `VacancyServiceTest`, `ParseJobTest`, `ParserMetricsTest`, `ParserApplicationTests` | `.\mvnw.cmd test` - 19 тестов                                                    |
| 2 | Простые потоки (`Thread`, `Runnable`) (10) | `ParseHistoryService`: `new Thread(this::writeLoop, "parse-history-writer")`, поток запускается как daemon | строка в логе о запуске демон-потока; файл `data/parse-history.log` после разбора |
| 3 | `ExecutorService` + Scheduler, блокирующие структуры, примитивы синхронизации, собственное файловое хранилище, демон-потоки с логированием (10) | `ExecutorConfig` (`ThreadPoolExecutor`, `ArrayBlockingQueue`, `CallerRunsPolicy`, daemon `ThreadFactory`); `ParseJobService` (`@Scheduled` retry); `ParseHistoryService` (`BlockingQueue`, `ReentrantLock`, файл, `Thread`) | логи приложения, `GET /api/vacancies/jobs`, `data/parse-history.log`              |
| 4 | `ExecutorService` + Scheduler, блокирующие структуры, H2 и фильтрация через `Parallel Stream` (14) | H2 + Spring Data JPA; `VacancyService.getAnswer()` фильтрует и сортирует через `parallelStream`; `@Scheduled` в `ParseJobService` | `GET /answer?city=...&company=...&title=...&sortBy=...&direction=...`             |

Артефакты Шага 3 и подробная проверка: `docs/step3/report.md`,
`docs/step3/criteria-check.md`. Тесты: `.\mvnw.cmd test` — 19 тестов, `BUILD SUCCESS`.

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
  "title": "Системный аналитик",
  "company": "ГК Неолант",
  "salary": "от 150 000 до 250 000 ₽",
  "requirements": "Опыт работы системным аналитиком не менее 5-и лет; ...",
  "city": "Калининград, Ставрополь",
  "publicationDate": "2026-10-13",
  "url": "https://career.habr.com/vacancies/1000169168",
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

Фильтрация и сортировка выполняются одним конвейером
`findAll().parallelStream().filter(...).sorted(...)`; только после этого
применяется пагинация.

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
2026-11-03T10:15:30.123Z | START  | https://career.habr.com/vacancies/1000169168 | jobId=..., attempt=1
2026-11-03T10:15:31.456Z | DONE   | https://career.habr.com/vacancies/1000169168 | jobId=..., id=1, title=Системный аналитик
```

Запись выполняет отдельный демон-поток `parse-history-writer`. События проходят
через ограниченную `ArrayBlockingQueue`, а доступ к файлу защищён `ReentrantLock`.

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

Ожидается `BUILD SUCCESS` и 19 тестов:

- `VacancyParserTest` — 5 тестов разбора HTML-структур Habr и Zarplata, включая извлечение требований из блока «Требования» и из строки «Навыки/Квалификация/Специализации»;
- `VacancyServiceTest` — 4 теста фильтрации, сортировки и пагинации;
- `ParseJobTest` — 4 теста переходов состояния фоновой задачи;
- `ParseJobServiceTest` — 2 теста таймаута и очистки задач;
- `ParseHistoryServiceTest` — 1 тест файловой истории;
- `ParserMetricsTest` — 2 теста счётчиков, таймеров и gauge активных разборов;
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
  неудачные задачи и повторяет их (до 3 попыток).
- **Блокирующие структуры и синхронизация** - `ArrayBlockingQueue` в пуле и в
  истории, `ReentrantLock` при записи файла, `ConcurrentHashMap` для задач,
  `AtomicInteger` / `AtomicReference` для их состояния.
- **Собственное файловое хранилище** - `data/parse-history.log`.
- **`parallelStream`** - `VacancyService.getAnswer()` фильтрует и сортирует
  вакансии из H2 параллельным потоком, затем применяет пагинацию.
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
├── parser/       — парсеры Habr и Zarplata
├── repository/   — Spring Data JPA
└── service/      — загрузка страницы, разбор, сохранение, история, выдача

src/main/resources/static/index.html — демо-страница проверки

monitoring/
├── docker-compose.yml — Prometheus + Grafana
├── prometheus/        — конфигурация scrape
└── grafana/           — datasource и дашборд

load-tests/
├── vacancy-parser.jmx — JMeter-план
├── step3-read.jmx     — конкурентное чтение /answer
├── step3-parse.jmx    — длительный разбор
└── stub_server.py     — локальный HTML-стаб

scripts/               — запуск, диагностика, JMH, JFR, MAT и нагрузочные тесты
docs/step2/            — отчёт, JFR, дампы и скриншоты Шага 2
docs/step3/            — отчёт, GC/heap/JFR/MAT/JMH-сводки и график Шага 3
```

## Примечания

- База `jdbc:h2:mem:vacancydb` хранится в памяти: после перезапуска данные
  очищаются. Журнал `data/parse-history.log` сохраняется между запусками.
- Если порт `8080` занят, укажите другой в `application.properties`
  (`server.port=8081`).
- Сайты могут ограничивать автоматические запросы (капча, 403). В этом случае
  используйте другую ссылку на вакансию или повторите запрос позже.
- Requirements(требования) может быть пустым, так как у вакансий разные названия требований.
- Для Grafana нужен запущенный Docker Desktop; приложение при этом продолжает
  работать на хосте на порту `8080`.

## Прогресс по шагам задания

- [x] **Шаг 1.** Сбор метрик Micrometer + Prometheus: Actuator, время разбора,
  успешные и ошибочные разборы, записи в H2, дашборд Grafana.
- [x] **Шаг 2.** VisualVM и JMeter: профилирование, thread/heap dumps, JMH,
  нагрузочное тестирование эндпоинтов. Подробности: `docs/step2/report.md`.
- [x] **Шаг 3.** Анализ памяти и GC: частота сборок, самые тяжёлые объекты,
  влияние парсинга на heap. Подробности: `docs/step3/report.md`.
- [ ] **Шаг 4.** Поиск и исправление деградации: N+1, индексы, лишние
  аллокации, синхронизация потоков.
- [ ] **Шаг 5.** OpenTelemetry и Jaeger: трейсинг этапов парсинга и диаграммы
  выполнения запросов.
