# Шаг 4. Поиск и исправление деградации производительности

- **Дата:** 2026-12-18
- **Приложение:** Vacancy Parser 0.0.1-SNAPSHOT, Spring Boot 4.1.1, Java 21.0.2
- **Стенд:** Windows, G1, `-Xms256m -Xmx256m`, H2 in-memory, локальный HTML-стаб Habr на порту `8081`
- **Ветка:** `feature/step1-micrometer-prometheus-grafana`

Цель шага — найти и исправить деградацию производительности по четырём направлениям:

1. повторные (N+1) запросы к БД;
2. отсутствие индексов;
3. частые аллокации объектов;
4. лишняя синхронизация потоков.

Замеры выполнены на тех же пяти сценариях и тех же JMeter-планах, что и на Шаге 3, поэтому результаты сравнимы напрямую.

Короткий итог: чтение после роста базы (`read-after-growth`) ускорилось с **87,92 до 18 529,52 req/s (в 211 раз)**, средняя задержка упала с **209,25 до 0,96 мс**, реальных Full GC стало **0 вместо 214**, доля времени в GC-паузах — **2,63% вместо 52,48%**, а live heap после чтения — **57,96 МБ вместо 83,59 МБ**, хотя строк в базе стало больше (31 923 против 25 647). Разбор (`parse-load`) стал быстрее на **26%**, а live heap на вакансию снизился примерно в **2,8 раза**.

## 1. Сценарии и методика

Перед baseline выполнялся прогрев на 50 вакансиях. Затем шли те же пять сценариев, что и на Шаге 3; использованы готовые планы `load-tests/step3-read.jmx` и `load-tests/step3-parse.jmx`.

| Сценарий | Длительность сегмента | Нагрузка | Запросов в таблице | Результат |
|---|---:|---|---:|---|
| `idle` | 15,2 с | нет нагрузки | 0 | фоновая работа приложения |
| `parse-burst` | 12,6 с | 6 батчей × 250 `POST /api/vacancies/parse`, 8 потоков | 1 500 | 419–619 req/s на батч |
| `read-before-growth` | 38,9 с | 20 потоков `GET /answer?page=0&size=100` | 160 819 | 5 372,45 req/s, avg 3,38 мс |
| `parse-load` | 20,3 с | 4 потока `POST /api/vacancies/parse` | 30 373 | 2 032,59 req/s, avg 1,87 мс |
| `read-after-growth` | 36,4 с | как `read-before-growth` | 554 885 | 18 529,52 req/s, avg 0,96 мс |

В конце база содержала **31 923 вакансии**: 50 прогрева + 1 500 burst + 30 373 `parse-load`. На Шаге 3 строк было меньше (25 647), потому что при той же длительности `parse-load` успевало выполниться меньше разборов; при сравнении heap это учтено через байты на вакансию.

Что снималось:

- **GC-лог** G1, `jstat -gc -t` раз в секунду, JFR на каждый сценарий;
- **чекпоинты live heap**: `jcmd GC.run` + `GC.heap_info` + количество вакансий;
- **`jcmd GC.class_histogram`** после нагрузочных сценариев;
- **Prometheus scrape** после прогона: `/actuator/prometheus`;
- **JMeter** для `read-before-growth`, `parse-load` и `read-after-growth`.

Диагностические Full GC от `jcmd GC.run` и heap inspection исключены из нагрузочной статистики и показаны отдельно. Сырые JFR, HPROF, GC-лог, jstat и JMeter JTL лежат в `diagnostics/step4/` и не коммитятся.

## 2. Что было исправлено

| Направление | Проблема, найденная на Шаге 3 | Исправление |
|---|---|---|
| Повторные запросы / N+1 | `/answer` на каждый запрос делал `findAll()` всей таблицы; `upsert()` использовал `save()` для detached-сущности (`merge()`); на каждый разбор заново выбирался парсер через `parallelStream` | Гибридный `/answer`: до 2000 строк — `parallelStream`, выше — SQL-фильтры, сортировка и `Pageable`; кэш размера таблицы; обновление управляемой сущности без `merge()`; последовательный выбор из кэшированного списка парсеров |
| Индексы | У таблицы `vacancies` был только уникальный индекс по `url` | Добавлены `idx_vacancy_city`, `idx_vacancy_company`, `idx_vacancy_title`, `idx_vacancy_publication_date`, `idx_vacancy_salary_value`; добавлено вычисляемое поле `salary_value` |
| Аллокации | Полное гидрирование таблицы в persistence context; карта задач росла до `@Scheduled`-очистки; метрики создавали Builder/Meter на каждый вызов; регулярные выражения и `NumberFormat` на горячем пути; `String.formatted()` в истории | SQL-пагинация, немедленное ограничение карты задач (`max-count=1000`), кэш Timer/Counter, `TextNormalizer`/`ParserSupport` без regex и `NumberFormat`, `StringBuilder` в истории, debug-логи на горячем пути, `salaryValue` считается один раз |
| Синхронизация | `ReentrantLock` в `ParseHistoryService` при единственном писателе; очистка карты задач только по таймеру, без взаимного исключения при ручном ограничении | Убран лишний lock (файл пишет только демон-поток); добавлен CAS-флаг `trimming` и `enforceJobLimit()` при создании/завершении задачи; lock-free `AtomicLong` для размера таблицы; кэши метрик через `ConcurrentHashMap` + `putIfAbsent` |

### 2.1. Повторные запросы и N+1

**`/answer`.** В `VacancyService.getAnswer()` добавлен порог `parser.answer.in-memory-threshold=2000`:

- **до порога включительно** фильтрация и сортировка идут по `findAll().parallelStream()` — это сохраняет демонстрацию `parallelStream` на небольших данных и не ломает сценарий `read-before-growth`;
- **выше порога** используется `JpaSpecificationExecutor` + `Pageable`: фильтры `lower(column) LIKE ? ESCAPE '\'`, сортировка, `LIMIT/OFFSET`, в память попадает только страница. `Page` выполняет два SQL-запроса на страницу (выборка страницы и `count(*)` для `totalElements`) — это константа, а не N+1;
- размер таблицы для выбора пути кэшируется в `AtomicLong cachedRowCount`: первый вызов делает `count()`, новые вставки увеличивают счётчик, на каждом `/answer` `count()` больше не выполняется;
- порядок `NULL` согласован с прежним поведением: для `asc` — `NULLS LAST`, для `desc` — `NULLS FIRST`, добавлен tie-breaker `id asc`;
- символы `%`, `_` и `\` в пользовательских фильтрах экранируются и ищутся буквально.

**`upsert()`.** Вакансия ищется по `url`; если запись уже есть, поля копируются в управляемую сущность из этой же транзакции, и Hibernate сохраняет изменения через dirty checking. Отдельный `merge()`/`save()` для detached-копии не вызывается. Интеграционный тест фиксирует ровно **2 prepared statement** для обновления (`SELECT` + `UPDATE`) и **2** для вставки (`SELECT` + `INSERT`).

**Парсеры и метрики.** `VacancyParsingService` один раз при старте строит `List<ParserBinding>` с тегом парсера и на разборе делает последовательный проход по двум парсерам вместо `parallelStream().filter().findFirst()`. `ParserMetrics` кэширует `Timer` и `Counter` по тегам, поэтому на каждый разбор не создаются новые Builder/Meter и не выполняется повторный поиск в реестре.

### 2.2. Индексы

В `Vacancy` добавлены индексы:

| Индекс | Колонка | Назначение |
|---|---|---|
| `uk_vacancy_url` (уже был) | `url` | уникальность вакансии и быстрый `findByUrl` |
| `idx_vacancy_city` | `city` | фильтрация по городу |
| `idx_vacancy_company` | `company` | фильтрация по компании |
| `idx_vacancy_title` | `title` | фильтрация по названию |
| `idx_vacancy_publication_date` | `publication_date` | сортировка и пагинация по дате |
| `idx_vacancy_salary_value` | `salary_value` | сортировка и пагинация по зарплате |

Для сортировки по зарплате добавлено поле `salaryValue` (`salary_value`): оно заполняется в конструкторе, `setSalary()`, `@PrePersist` и `@PreUpdate`, помечено `@JsonIgnore`, поэтому JSON-контракт API не изменился. Раньше числовое значение зарплаты заново извлекалось из строки на каждом сравнении при сортировке.

**Честное ограничение.** Фильтры по городу, компании и названию ищут подстроку без учёта регистра: `lower(column) LIKE '%...%'`. Ведущий `%` не позволяет B-tree-индексу ускорить саму текстовую фильтрацию — эти индексы проверены и пригодятся для точных/префиксных запросов или после перехода на полнотекстовый/триграммный индекс. Реально индексы помогают сортировке и пагинации по `publication_date` и `salary_value` (и уникальный индекс — `findByUrl`). При этом даже без индекса на `LIKE` SQL-путь перестал гидрировать всю таблицу: в память читается только страница, а `COUNT(*)` и `LIMIT/OFFSET` выполняет H2.

Наличие всех пяти индексов проверяется через JDBC `DatabaseMetaData` в `VacancyServiceIntegrationTest.createsIndexesForFilterAndSortColumns()`. Там же проверены регистронезависимая фильтрация, сортировка, пагинация, экранирование `%`/`_` и совпадение SQL-пути с прежним поведением памяти.

### 2.3. Аллокации, heap и GC

- **`/answer`:** после порога 2000 строк исчезло гидрирование всей таблицы и удержание сущностей в persistence context. На 31 923 строках читается одна страница вместо всех строк; после `read-after-growth` live heap почти не вырос относительно `parse-load` (57,66 → 57,96 МБ).
- **`ParseJobService`:** карта задач ограничивается сразу при вставке/завершении, а не только раз в 300 с. На каждом шаге с `max-count=1000` удаляется пачка самых старых завершённых задач; тяжёлая сортировка выполняется только при превышении лимита и под CAS-флагом `trimming`. Время жизни задач ограничено, поэтому 31 923 `ParseJob`/`ParseJobState`/`CompletableFuture` не удерживаются в heap.
- **`ParserMetrics`:** кэш метров убирает создание Builder/Counter/Timer на каждый разбор и сохранение.
- **Парсеры и история:** `TextNormalizer` заменяет `replaceAll("\\s+")` и `trim()` ручным проходом; `ParserSupport` форматирует деньги без `NumberFormat` и проверяет дату без regex; `ParseHistoryService.record()` собирает строку через `StringBuilder`, а не `String.formatted()`; горячие `log.info` переведены в `debug`.
- **Tomcat:** `server.tomcat.max-keep-alive-requests=10000` вместо закрытия keep-alive каждые 100 запросов — меньше TIME_WAIT и накладных расходов на соединения при высоком throughput.
- **Синхронизация:** убран `ReentrantLock` из `ParseHistoryService` (единственный писатель — демон-поток); lock-free `AtomicLong` для размера таблицы; CAS-флаг для очистки карты задач.

#### Live heap: до и после

![Heap и сценарии Шага 4](memory-timeline.svg)

| Метрика | Шаг 3 | Шаг 4 |
|---|---:|---:|
| Вакансий после `parse-load` | 25 647 | 31 923 |
| Live heap после `parse-load`, МБ | 73,78 | 57,66 |
| Live heap после `read-after-growth`, МБ | 83,59 | 57,96 |
| Прирост от baseline после чтения, МБ | +47,01 | +21,17 |
| Байт на добавленную вакансию (после чтения) | ~1 926 | ~696 |
| Прирост `parse-load` поверх 1 550 вакансий, Б/вакансия | ~1 482 | ~626 |
| Live после Young GC avg / max в `read-after-growth`, МБ | 205,7 / 254,0 | 59,2 / 60,0 |

Прирост на вакансию в Шаге 4 меньше в основном за счёт того, что перестали удерживаться десятки тысяч объектов задач разбора и полные persistence context-ы чтения; остаётся в основном сама строка H2, её индексы и строковые поля.

#### GC: до и после

| Показатель `read-after-growth` | Шаг 3 | Шаг 4 |
|---|---:|---:|
| Young GC | 1 431 | 402 |
| Young GC/мин | 2 638,3 | 665,3 |
| Young GC avg / p95 / max, мс | 5,66 / 10,15 / 19,48 | 2,37 / 2,67 / 13,79 |
| Реальные Full GC | 214 | 0 |
| Сумма пауз, с | 17,08 | 0,95 |
| Доля времени в паузах | 52,48% | 2,63% |
| Освобождено Young, ГБ | 4,8 | 59,7 |

На `read-before-growth` (путь в памяти, до 2000 строк) показатели остались в том же диапазоне: 797 Young GC (1 233,8/мин), 0 реальных Full GC, доля пауз 5,90%, throughput 5 372,45 req/s против 5 363,64 на Шаге 3. Это подтверждает, что ускорение `read-after-growth` дал именно переход на SQL-путь, а не общее изменение стенда.

Диагностические Full GC (13 за весь прогон: 6 в `parse-burst` и 7 вне сценариев, включая heap inspection) вызваны чекпоинтами `jcmd GC.run` и в таблицу нагрузочных пауз не входят.

### 2.4. Синхронизация потоков

| Место | Было | Стало | Почему безопасно |
|---|---|---|---|
| `ParseHistoryService` | `ReentrantLock fileLock` вокруг записи в файл | Lock убран; пишет только демон-поток `parse-history-writer` | Единственный писатель открывает один `BufferedWriter` и пишет батчи; `record()` только кладёт строку в `ArrayBlockingQueue`; при остановке `shutdown()` дожидается потока и дописывает остаток |
| `ParseJobService` | Карта `ConcurrentHashMap` ограничивалась только `@Scheduled`-очисткой раз в 300 с | `AtomicBoolean trimming` + `enforceJobLimit()` при создании и завершении; интервал очистки 60 с | `compareAndSet(false, true)` не даёт двум потокам одновременно сортировать карту; `ConcurrentHashMap` допускает конкурентные чтения/записи; сортировка и удаление — только под флагом |
| `ParserMetrics` | Новые Meter/Builder на каждый вызов | `ConcurrentHashMap` + `putIfAbsent` для кэшей | Одинаковые теги дают один и тот же метр; `putIfAbsent` защищает от дубликатов при гонке первого создания |
| `VacancyService` | `count()` при каждом `/answer` | `AtomicLong cachedRowCount` | Атомарное чтение/инкремент без блокировки; `count()` выполняется один раз до первой вставки |
| `VacancyParsingService` | `parallelStream()` по списку парсеров на каждый разбор | Неизменяемый `List<ParserBinding>`, последовательный проход | Нет создания задач и синхронизации на общем `ForkJoinPool`; список неизменяем после старта |

## 3. Результаты JMeter: до и после

Полная таблица Шага 4: `load-summary.md`.

| Сценарий | Samples | Errors | Avg, мс | p95, мс | p99, мс | Throughput, req/s |
|---|---:|---:|---:|---:|---:|---:|
| warmup | 50 | 0 | 151,26 | 914,78 | 920,61 | 49,80 |
| parse-burst-300 | 250 | 0 | 17,60 | 21,84 | 167,95 | 418,68 |
| parse-burst-550 | 250 | 0 | 13,21 | 20,21 | 101,90 | 543,13 |
| parse-burst-800 | 250 | 0 | 12,72 | 19,35 | 126,90 | 565,54 |
| parse-burst-1050 | 250 | 0 | 13,41 | 19,78 | 162,30 | 541,42 |
| parse-burst-1300 | 250 | 0 | 11,66 | 19,09 | 119,94 | 618,90 |
| parse-burst-1550 | 250 | 0 | 12,32 | 18,90 | 159,61 | 582,68 |
| read-before-growth | 160 819 | 0 | 3,38 | 6,00 | 8,00 | 5 372,45 |
| parse-load | 30 373 | 0 | 1,87 | 4,00 | 4,00 | 2 032,59 |
| read-after-growth | 554 885 | 0 | 0,96 | 2,00 | 5,00 | 18 529,52 |

Сравнение ключевых сценариев:

| Сценарий | Метрика | Шаг 3 | Шаг 4 | Изменение |
|---|---|---:|---:|---:|
| `read-before-growth` | Throughput, req/s | 5 363,64 | 5 372,45 | +0,2% |
| `parse-load` | Throughput, req/s | 1 612,16 | 2 032,59 | +26,1% |
| `parse-load` | Avg latency, мс | 2,36 | 1,87 | −20,8% |
| `read-after-growth` | Throughput, req/s | 87,92 | 18 529,52 | **×210,8** |
| `read-after-growth` | Avg latency, мс | 209,25 | 0,96 | **−217,7×** |
| `read-after-growth` | p99 latency, мс | 421,00 | 5,00 | −84,2× |

Ошибок во всех сценариях — 0.

## 4. JFR и class histogram

JFR-сэмплы по классам (подробные таблицы и стеки — `jfr-alloc-stacks.md`):

| Сценарий | Сэмплов Шаг 3 | Сэмплов Шаг 4 | Топ классов Шага 4, % сэмплов |
|---|---:|---:|---|
| `parse-burst` | 1 706 | 1 282 | `byte[]` 24,26; `ConditionNode` 8,58; `Instant` 4,84; `DefaultChannelPromise` 3,90; `String` 3,67 |
| `parse-load` | 4 560 | 4 683 | `byte[]` 25,05; `Object[]` 7,79; `String` 3,03; `ArrayList` 2,69; `HashMap$Node[]` 2,18 |
| `read-before-growth` | 8 861 | 8 882 | `Object[]` 25,32; `CollectorTask` 8,50; `EntityEntryImpl` 6,81; `Long` 6,17; `Vacancy` 5,75 |
| `read-after-growth` | 8 398 | 8 880 | `Object[]` 15,03; `byte[]` 5,56; `HashMap$Node` 5,51; `EntityEntryImpl` 4,37; `Vacancy` 3,89 |

Выводы по JFR:

- На `parse-load` при росте числа разборов на 26% количество сэмплов выросло лишь на 2,7%, а `byte[]` остаётся главным классом (25,05% против 30,18% на Шаге 3); на `parse-burst` сэмплов стало на 25% меньше (1 282 против 1 706).
- Веса TLAB по-прежнему нельзя использовать как объём: в `parse-load` `Instant` занимает 95,68% веса, но только 1,43% сэмплов; сумма весов 116,84 ГБ при освобождённых Young GC 4,6 ГБ. Выводы сделаны по количеству сэмплов и GC-логу.
- На `read-after-growth` доля Hibernate-объектов (`EntityEntryImpl`, `Vacancy`, `EntityHolderImpl`, `HashMap$Node`) остаётся заметной, потому что каждый запрос читает страницу и сериализует её, но абсолютного числа запросов стало в 211 раз больше при 0 реальных Full GC.

`class-histogram-summary.txt` после `parse-burst + parse-load` показывает, что в top-32 преобладают структуры H2 и JDK: `byte[]` — 13,79 МБ, `SimpleRowValue` — 6,13 МБ, `String` — 3,96 МБ, `Class` — 2,84 МБ, `ConcurrentHashMap$Node` — 2,55 МБ, массивы `Value[]` — 2,36 МБ. Массового удержания `ParseJob`/`ParseJobView`/`CompletableFuture` в histogram больше нет — карта задач ограничена 1000 записями.

## 5. Prometheus и Grafana

Добавлена кастомная метрика Micrometer:

| Метрика | Тип | Теги | Назначение |
|---|---|---|---|
| `vacancy.answer.served` → `vacancy_answer_served_total` | Counter | `mode` = `memory` / `database` | какой путь чтения обслужил `/answer` |

Фактические значения из финального scrape (`prometheus-metrics.txt`):

| Метрика | Значение |
|---|---:|
| `vacancy_answer_served_total{mode="memory"}` | 160 829 |
| `vacancy_answer_served_total{mode="database"}` | 554 887 |
| `http_server_requests_seconds_count{uri="/answer"}` | 715 716 |
| `vacancy_parses_total{parser="habr",result="success"}` | 31 923 |
| `vacancy_db_saved_total{operation="insert"}` | 31 923 |
| `vacancy_parse_duration_seconds_count` / `_sum` | 31 923 / 56,99 с |

Сумма `memory + database` равна 715 716 — совпадает с HTTP-счётчиком `/answer` (включая 12 запросов чекпоинтов, не входящих в JMeter-выборку). В дашборд Grafana добавлены две панели (всего 18):

- панель 17 «Режим чтения /answer: память или база»:
  `sum by (mode) (rate(vacancy_answer_served_total[1m]))`;
- панель 18 «Доля /answer, обслуженных через БД»:
  `sum(vacancy_answer_served_total{mode="database"}) / clamp_min(sum(vacancy_answer_served_total), 1)`.

## 6. Тесты и проверки

- `.\mvnw.cmd test` — **31 тест, 0 ошибок, 0 пропусков, BUILD SUCCESS**:
  - `VacancyParserTest` — 5;
  - `VacancyServiceTest` — 9 (включая SQL-путь, порог, кэш размера таблицы и upsert без `merge`);
  - `VacancyServiceIntegrationTest` — 5 (индексы через JDBC metadata, SQL-фильтры/сортировка/пагинация, экранирование `%` и `_`, upsert за 2 prepared statement);
  - `ParseJobTest` — 4;
  - `ParseJobServiceTest` — 3 (включая немедленное ограничение карты задач);
  - `ParseHistoryServiceTest` — 1;
  - `ParserMetricsTest` — 3 (включая переиспользование кэшированных метров);
  - `ParserApplicationTests` — 1.
- `.\mvnw.cmd -q -DskipTests package` — успешно.
- Полный прогон `python scripts\step4_performance_analysis.py --skip-build` — все пять сценариев, JFR, GC-лог, heap-чекпоинты, class histogram, Prometheus scrape и генерация сводок/SVG/JFR-таблиц.
- Smoke-проверка на реальных страницах: Habr Career `1000170300`, `1000168362` и Zarplata.ru `138963182` разобраны с `200 OK`; `/answer` возвращает сохранённые записи; `/actuator/prometheus` содержит `vacancy_answer_served_total` и `vacancy_parses_total`.

## 7. Воспроизводимость

```powershell
# Тесты и сборка
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package

# Полный прогон Шага 4 (нужны JMeter в tools/ и load-tests/stub_server.py;
# приложение и стаб скрипт запускает сам)
python scripts\step4_performance_analysis.py --skip-build

# Пересобрать график и JFR-таблицы без полного прогона
python scripts\plot_step4_memory.py
python scripts\jfr_alloc_stacks.py `
  --jfr-dir diagnostics\step4 `
  --step-label "Шага 4" `
  --output docs\step4\jfr-alloc-stacks.md
```

Артефакты в репозитории:

- `docs/step4/load-summary.md` — JMeter-сводка;
- `docs/step4/gc-summary.md`, `gc-events.csv` — частота и паузы GC;
- `docs/step4/heap-growth.md`, `heap-growth.csv` — live heap по чекпоинтам;
- `docs/step4/jfr-alloc-stacks.md`, `jfr-*-analysis.txt` — аллокации JFR;
- `docs/step4/class-histogram-summary.txt` — histogram после нагрузки;
- `docs/step4/memory-timeline.svg` — график heap и сценариев;
- `docs/step4/prometheus-metrics.txt` — метрики Prometheus;
- `docs/step4/run-metadata.txt`, `scenario-timeline.csv` — параметры прогона;
- `docs/step4/report.md` — этот отчёт;
- `docs/step4/criteria-check.md` — проверка по официальным критериям.

## 8. Ограничения

- Ведущий `%` в `LIKE '%...%'` не использует B-tree-индексы текстовых колонок; индексы по `city`, `company`, `title` проверены, но для подстрокового поиска нужен полнотекстовый/триграммный индекс. Индексы по `publication_date` и `salary_value` реально помогают сортировке и пагинации.
- Порог `in-memory-threshold=2000` оставляет путь `findAll().parallelStream()` для небольших таблиц: `read-before-growth` по-прежнему даёт ~1 234 Young GC/мин и 5,9% пауз. Это осознанный компромисс для сохранения параллельного stream-пайплайна; порог можно снизить в `application.properties`.
- `Page` выполняет `count(*)` на каждый запрос страницы; это константные 2 SQL-запроса, не N+1, но при миллионах строк стоит перейти на `Slice`/keyset-пагинацию или кэшировать count.
- `cachedRowCount` обновляется только вставками через `VacancyService`; внешние вставки в обход сервиса (например, тестовый `saveAllAndFlush`) могут сделать счётчик устаревшим. В приложении запись идёт только через `VacancyService`/`upsert()`, поэтому это ограничение не проявляется в рантайме.
- Стенд остаётся локальным: HTML-стаб вместо реального Habr, H2 in-memory, `-Xmx256m`, один JVM. Сетевые задержки, капча и дисковый I/O не измеряются.
- JFR-веса TLAB искажают доли по объёму; выводы сделаны по количеству сэмплов и GC-логу. Количество сэмплов JFR — вероятностная величина, поэтому его нельзя читать как точный объём аллокаций.
- Шаг 5 (OpenTelemetry/Jaeger, анализ алгоритмической сложности и bounded contexts) не начат; критерий 4 официальной таблицы пока не заявляется выполненным.
