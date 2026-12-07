# Шаг 2. Профилирование и нагрузочное тестирование

## Цель

Найти узкие места парсера вакансий с помощью VisualVM, JFR, JMeter и JMH:
посмотреть CPU, память и GC, снять thread/heap dumps, сравнить `for`,
`Stream` и `parallelStream` и проверить эндпоинты под одновременной нагрузкой.

## Стенд

| Параметр | Значение |
|----------|----------|
| JVM | OpenJDK 21.0.2 (Microsoft build 21.0.2+13-LTS) |
| CPU | 16 логических ядер |
| RAM | 32 ГБ |
| Heap | `-Xms256m -Xmx256m`, G1 GC |
| Приложение | `target/Parser-0.0.1-SNAPSHOT.jar`, H2 in-memory |
| VisualVM | 2.2.2 (JMX `localhost:9010`, локальное подключение по PID) |
| JMeter | 5.6.3, non-GUI |
| JMH | 1.37 |
| Профилировщик | JFR, `settings=profile`, `dumponexit=true` |
| Источник HTML | локальный stub `http://localhost:8081` |

Нагрузка выполнялась на той же машине, что и приложение, поэтому абсолютные
цифры throughput нельзя переносить на production. Для сравнения вариантов и
поиска узких мест стенд достаточен: все запросы детерминированы, внешняя сеть
не влияет на результат.

## Что добавлено в проект

- `pom.xml` — зависимости `jmh-core` и `jmh-generator-annprocess` версии 1.37
  в `test` scope.
- `src/test/java/com/example/Parser/benchmark/ParsingStrategiesBenchmark.java` —
  JMH-бенчмарк трёх стратегий разбора.
- `src/test/resources/benchmark/habr-vacancy.html` — реалистичная HTML-фикстура
  страницы вакансии.
- `load-tests/vacancy-parser.jmx` — JMeter-план: прогрев H2, `GET /answer`,
  синхронный `POST /api/vacancies/parse`, `GET /api/vacancies/jobs`.
- `load-tests/stub_server.py` — локальный HTTP-стаб, который отдаёт фикстуру
  на любой путь `/career.habr.com/vacancies/...`.
- `scripts/setup-step2-tools.ps1` — скачивание и распаковка VisualVM/JMeter.
- `scripts/run-app-diagnostics.ps1` — запуск приложения с JFR, GC-логом и JMX.
- `scripts/run-load-test.ps1` — запуск JMeter, stub-сервера и расчёт сводки.
- `scripts/capture-diagnostics.ps1` — thread dump, class histogram, heap dump,
  JFR dump через `jcmd`.
- `scripts/analyze-thread-dump.ps1` — краткая сводка по thread dump.
- `scripts/run-benchmarks.ps1` — сборка classpath и запуск JMH.

## Методика

### JMH

Бенчмарк разбирает одну и ту же HTML-фикстуру `pages` раз через
`HabrVacancyParser.parse()`. Сравниваются:

- `parseWithFor` — обычный цикл `for`;
- `parseWithStream` — последовательный `IntStream`;
- `parseWithParallelStream` — `IntStream.parallel()`.

Параметры: `pages = 8, 32, 128`; режим `AverageTime`; 2 прогрева и 3 измерения
по 1 секунде; один fork; heap 512 МБ. Разбор выполняется в памяти, без HTTP и
без H2, поэтому бенчмарк измеряет именно CPU-стоимость парсинга и создания
объектов.

### JMeter

План `load-tests/vacancy-parser.jmx`:

| Группа | Потоки | Итерации | Запросов | Назначение |
|--------|--------|----------|----------|------------|
| Seed 50 vacancies | 1 | 50 | 50 | заполнить H2 перед чтением |
| `GET /answer` | 100 | 500 | 50 000 | основной read-сценарий |
| `POST /api/vacancies/parse` | 10 | 10 | 100 | синхронный разбор и запись |
| `GET /api/vacancies/jobs` | 5 | 20 | 100 | чтение списка задач |

Ramp-up: 20 с для `/answer`, 5 с для остальных групп. URL для разбора
уникализируется query-параметром, чтобы каждый поток создавал/обновлял запись,
а не читал только один и тот же URL. Stub отдаёт один и тот же HTML, поэтому
результат разбора детерминирован.

### JFR, VisualVM и дампы

Приложение запускалось скриптом `run-app-diagnostics.ps1`:

```powershell
.\scripts\run-app-diagnostics.ps1
```

Скрипт включает:

- `-XX:StartFlightRecording=filename=diagnostics/app.jfr,settings=profile,dumponexit=true`;
- `-Xlog:gc*:file=diagnostics/gc.log:time,uptime,level,tags`;
- JMX на `9010` без аутентификации (только localhost);
- heap 256 МБ и G1.

Во время нагрузки снимались два thread dump и class histogram, после нагрузки —
HPROF. JFR и heap dump также открывались в VisualVM.

## Результаты

### JMH: for, Stream, parallelStream

| Страниц | `for`, мс/оп | `Stream`, мс/оп | `parallelStream`, мс/оп | Ускорение parallel к `for` |
|--------:|-------------:|----------------:|------------------------:|---------------------------:|
| 8 | 0,239 ± 0,035 | 0,242 ± 0,043 | 0,100 ± 0,019 | 2,4× |
| 32 | 0,974 ± 0,067 | 0,975 ± 0,171 | 0,258 ± 0,267 | 3,8× |
| 128 | 3,790 ± 0,411 | 3,859 ± 0,194 | 0,839 ± 0,203 | 4,5× |

Выводы:

- `for` и последовательный `Stream` практически не отличаются: JIT одинаково
  хорошо оптимизирует оба варианта, накладные расходы Stream незаметны.
- `parallelStream` даёт кратный выигрыш уже на 8 страницах и увеличивает его
  до ~4,5× на 128 страницах. Разбор HTML — CPU-bound задача, поэтому
  распараллеливание оправдано.
- У измерения на 32 страницах большой доверительный интервал: всего 3
  измерительные итерации. Это ориентир для выбора стратегии, а не
  сертификационный microbenchmark.

Полный лог: `docs/step2/jmh-results.txt`, консоль: `docs/step2/jmh-console.txt`.

### JMeter: нагрузка на эндпоинты

Один из стабильных прогонов (20,2 с, 50 250 запросов, 0 ошибок):

| Запрос | Samples | Errors | Avg, мс | p50, мс | p95, мс | p99, мс | Max, мс | Throughput, req/s |
|--------|--------:|-------:|--------:|--------:|--------:|--------:|--------:|------------------:|
| `GET /answer` | 50 000 | 0 | 0,25 | 0 | 1 | 1 | 13 | 2508,91 |
| `POST /api/vacancies/parse` | 100 | 0 | 5,60 | 5 | 17 | 17 | 19 | 21,97 |
| `GET /api/vacancies/jobs` | 100 | 0 | 1,64 | 2 | 3 | 3 | 4 | 24,81 |
| `POST /api/vacancies/parse` (seed) | 50 | 0 | 5,64 | 5 | 7 | 42 | 42 | 165,02 |

Наблюдения:

- Read-сценарий стабильно держит ~2,5 тыс. запросов/с на локальном H2;
  p95 = 1 мс, p99 = 1 мс, максимум 13 мс.
- Синхронный разбор ограничен пулом и последовательной записью в H2:
  ~22 запроса/с, p95 = 17 мс. Это ожидаемо: каждый запрос ждёт HTTP-stub,
  разбор и `repository.save()`.
- Ошибок и таймаутов нет; `CallerRunsPolicy` и очередь не saturation-ятся на
  этом профиле.
- Повторный прогон дал те же ~2,5 тыс. req/s и 0 ошибок, то есть результат
  воспроизводим.

Итоговый JMeter Dashboard:

![JMeter Dashboard](jmeter-report.png)

Сводка: `docs/step2/jmeter-summary.md`. HTML-отчёт JMeter генерируется в
`load-tests/report/index.html` (каталог исключён из git).

### VisualVM: монитор и heap dump

Монитор локального процесса под нагрузкой:

![VisualVM Monitor](visualvm-monitor.png)

На снимке: CPU 6,7 %, heap 85,9 МБ из 260,4 МБ, 87 живых потоков, class load
21 916. Пилообразный heap и короткие просадки — это young GC; утечки по графику
не видно.

Heap dump, открытый в VisualVM:

![VisualVM Heap Dump](visualvm-heapdump.png)

Живой объём — 35,5 МБ. Верхние классы: `byte[]` — 8,9 МБ (~25 %), `String` —
2,6 МБ, `ConcurrentHashMap$Node` — 2,6 МБ, `Object[]` — 2,0 МБ,
`ConcurrentHashMap$Node[]` — 2,0 МБ, `Method` — 1,8 МБ. Это буферы HTTP/JSON,
строки, кэши Spring/Hibernate и карта задач; одного доминирующего « leaking»
класса нет.

Снимок Sampler (распределение по потокам):

![VisualVM CPU Sampler](visualvm-cpu-sampler.png)

### JFR: CPU, горячие методы и аллокации

JFR-запись: 75 с, профильные настройки. Средняя загрузка JVM CPU — 4,33 %,
максимум — 42,58 %; system CPU — 1,29 % в среднем. Машина в это время была
загружена и другими процессами (среднее 21,62 %, максимум 100 %), поэтому
ориентируемся на JVM User.

Горячие методы (сэмплы JFR):

| Метод | Сэмплы | Доля |
|-------|-------:|-----:|
| `tools.jackson.core.json.UTF8JsonGenerator._writeStringSegment2` | 14 | 6,28 % |
| `java.util.concurrent.ConcurrentHashMap.get` | 5 | 2,24 % |
| `tools.jackson.core.json.UTF8JsonGenerator._outputMultiByteChar` | 4 | 1,79 % |
| `tools.jackson.core.json.UTF8JsonGenerator.writeString` | 3 | 1,35 % |
| `java.lang.String.hashCode` | 3 | 1,35 % |
| `java.util.concurrent.ForkJoinPool.awaitWork` | 3 | 1,35 % |
| `org.springframework.util.ObjectUtils.nullSafeEquals` | 3 | 1,35 % |
| `java.util.concurrent.locks.LockSupport.unpark` | 3 | 1,35 % |

В верхушке нет метода приложения: CPU распределён между сериализацией JSON,
коллекциями, загрузкой классов и инфраструктурой пула. Это признак того, что
**CPU не является главным узким местом** на этом профиле.

Аллокации по сайтам:

| Сайт аллокации | Давление |
|----------------|---------:|
| `java.util.stream.Nodes$CollectorTask.makeChild` | 7,46 % |
| `java.util.Arrays.copyOfRangeByte` | 6,86 % |
| `jdk.internal.misc.Unsafe.allocateUninitializedArray` | 4,58 % |
| `java.util.stream.Nodes$ToArrayTask$OfRef.makeChild` | 4,15 % |
| `java.lang.invoke.DirectMethodHandle.allocateInstance` | 3,44 % |
| `java.util.Arrays.copyOf(byte[])` | 3,40 % |
| `java.util.stream.SpinedBuffer.<init>` | 3,17 % |
| Hibernate `StatefulPersistenceContext.addEntry` | 2,66 % |
| `java.util.HashMap.newNode` | 2,43 % |
| Hibernate `EntityInitializerImpl.extractConcreteTypeStateValues` | 2,26 % |
| `java.util.HashMap.resize` | 2,16 % |
| `java.util.ArrayList$ArrayListSpliterator.trySplit` | 1,78 % |

По классам: `byte[]` — 17,73 %, `Object[]` — 12,74 %,
`Nodes$CollectorTask` — 7,46 %, `Nodes$ToArrayTask$OfRef` — 4,20 %,
`String` — 2,96 %, Hibernate `EntityEntryImpl` — 2,66 %,
`HashMap$Node` — 2,43 %, `Vacancy` — 2,38 %.

Примерно пятая часть давления на аллокации связана с инфраструктурой
`parallelStream` (`CollectorTask`, `ToArrayTask`, `SpinedBuffer`, `trySplit`,
`Nodes.builder`, `ReferencePipeline`). Вторая заметная группа — буферы
`byte[]`/`String` (HTTP-ответ, JSON Jackson) и объекты Hibernate.

### GC

За полный прогон приложения (741 с, `diagnostics/gc.log`):

| Показатель | Значение |
|------------|----------|
| Young GC | 130 сборок |
| Пауза Young GC | avg 2,80 мс, max 11,92 мс, сумма 364,53 мс |
| Full GC | 3 сборки, все инициированы диагностикой |
| Пауза Full GC | avg 49,46 мс, max 59,51 мс, сумма 148,39 мс |

Full GC с причинами `Heap Inspection Initiated GC` (2 раза, при снятии
class histogram) и `Heap Dump Initiated GC` (1 раз при снятии HPROF). Это не
следствие нагрузки: обычные old-сборки в JFR занимали 1,6–3,6 мс. Суммарные
паузы GC за 12 минут — около 0,5 с, то есть заметного GC-давления на latency
нет, но частота young GC (130 за 741 с) подтверждает высокий темп аллокаций.

В 75-секундном JFR-окне: 52 сборки (46 young + 6 old), максимальная пауза
young — 8,29 мс; самую длинную паузу (59,5 мс) дала диагностическая old-сборка.

### Thread dumps

Сняты два снимка во время нагрузки (`docs/step2/thread-dump-load-1.txt` и
`-2.txt`). Сводка:

| Показатель | Снимок 1 | Снимок 2 |
|------------|---------:|---------:|
| Всего потоков | 110 | 109 |
| RUNNABLE | 32 | 32 |
| TIMED_WAITING | 31 | 30 |
| WAITING | 26 | 26 |
| BLOCKED | 0 | 0 |
| `vacancy-parser-*` | 4 | 4 |
| `http-nio-8080-exec-*` | 12 | 12 |
| `ForkJoinPool.commonPool-*` | 15 | 15 |

Потоков в состоянии `BLOCKED` и признаков deadlock нет. Рабочие потоки пула
в момент снимка стояли в `ArrayBlockingQueue.poll()` — пул был свободен,
очередь не накопилась. 15 потоков commonPool — это стандартный parallelism
`ForkJoinPool` для 16 ядер; их используют `parallelStream` в `/answer` и
параллельный разбор.

### Heap dump

HPROF снят через `jcmd GC.heap_dump`:

```text
Dumping heap to ...\diagnostics\heapdump.hprof ...
Heap dump file created [79698785 bytes in 0.352 secs]
```

В VisualVM: 35,5 МБ живых объектов, 5 030 GC roots. Верхние классы:

| Класс | Байт | Комментарий |
|-------|-----:|-------------|
| `byte[]` | 8 850 352 | буферы HTTP/JSON, H2/Jackson |
| `String` | 2 569 272 | строки JSON, URL, HTML |
| `ConcurrentHashMap$Node` | 2 557 272 | кэши Spring/Hibernate, карта задач |
| `Object[]` | 2 007 872 | массивы коллекций |
| `ConcurrentHashMap$Node[]` | 2 046 328 | таблицы `ConcurrentHashMap` |
| `Method` | 1 831 456 | метаданные reflection |

Отдельного класса-утечки нет: после 50 тыс. запросов live set остаётся в
районе 35–40 МБ при `-Xmx256m`. HPROF не коммитится (исключён в `.gitignore`),
его можно пересоздать командой:

```powershell
jcmd <pid> GC.heap_dump diagnostics\heapdump.hprof
```

## Найденные узкие места

| № | Узкое место | Доказательство | Влияние | Что делать дальше |
|---|-------------|----------------|---------|-------------------|
| 1 | Аллокации `parallelStream` в `VacancyService.filterAndSort` | ~20 % allocation pressure: `CollectorTask`, `ToArrayTask`, `SpinedBuffer`, `trySplit` | Частые young GC (130 за 12 мин), но паузы короткие; на 60 строках параллелизм не окупает накладные расходы | Для маленьких выборок использовать последовательный stream или порог; для больших — фильтрацию/сортировку в БД |
| 2 | `vacancyRepository.findAll()` и сортировка в памяти на каждый `/answer` | JFR: Hibernate-аллокации; код `filterAndSort()`; рост O(N log N) с размером таблицы | Сейчас 2,5 тыс. req/s на 60 записях, но с ростом H2 деградация неизбежна | Пагинация и фильтры на стороне БД, индексы, DTO-проекции |
| 3 | Загрузка полных Hibernate-сущностей в read-only сценарии | `StatefulPersistenceContext.addEntry` 2,66 %, `EntityEntryImpl` 2,66 %, `Vacancy` 2,38 % | Лишние объекты и работа persistence context на каждый запрос | Проекции/DTO, `@Query` с нужными полями, не тянуть `requirements` в список |
| 4 | Блокирующий `fetchHtmlBlocking()` внутри кастомного пула | `HtmlFetchService` вызывает `.block()`; пул core=4, max=8, queue=100, `CallerRunsPolicy` | При медленном внешнем сайте 4–8 потоков могут занять все слоты, очередь переполнится и Tomcat-потоки начнут разбор сами | Полностью реактивная цепочка или отдельный bounded-пул с bulkhead/таймаутом; не блокировать общий пул |
| 5 | Сериализация JSON и `String.hashCode` в hot path | JFR: Jackson `_writeStringSegment2` 6,28 %, `writeString` 1,35 %, `String.hashCode` 1,35 % | Не критично на текущих размерах страницы, но растёт с payload | Ограничить `size`, DTO-проекции, при необходимости — стриминг ответа |
| 6 | Повторный `toLowerCase()` для каждого фильтра и каждой вакансии | `VacancyService.matches()` вызывает `toLowerCase(Locale.ROOT)` на значение и фильтр | При 60 строках незаметно, при больших выборках — лишние аллокации строк | Нормализовать фильтры один раз, сравнивать `regionMatches`/предвычисленные значения |

Отдельно: `parallelStream` использует общий `ForkJoinPool.commonPool`
(15 потоков). При одновременных `/answer` и других параллельных операциях
пул общий, поэтому возможна конкуренция за воркеры. Это не проявилось на
локальном стенде, но является риском при росте нагрузки.

## Что проверено

- `.\mvnw.cmd test` — 19 тестов, `BUILD SUCCESS`.
- JMH: 9 конфигураций (3 стратегии × 3 размера), все отработали.
- JMeter: 50 250 запросов, 0 ошибок; повторный прогон — те же ~2,5 тыс. req/s.
- JFR: 75 с, профиль CPU/GC/аллокаций; hot methods и allocation sites
  сохранены в `docs/step2/jfr-analysis.txt`.
- Thread dumps: 2 снимка, 0 `BLOCKED`, deadlock не обнаружен.
- Heap dump: 79,7 МБ файл, 35,5 МБ live; VisualVM открывает HPROF, top-классы
  сохранены в `docs/step2/class-histogram-summary.txt`.
- VisualVM: JMX `localhost:9010` и локальное подключение по PID; сняты Monitor,
  Sampler и heap dump screenshots.
- GC-лог: 130 young GC, 3 диагностических Full GC; паузы young в среднем
  2,8 мс.

## Ограничения

- Всё запускалось на одной машине: JMeter конкурировал с приложением за CPU.
- H2 in-memory и локальный stub быстрее реального Habr; сетевые задержки и
  ошибки внешнего сайта в этих цифрах не учтены.
- JMH-прогон короткий (2 прогрева + 3 измерения), доверительные интервалы
  широкие; это сравнение стратегий, а не финальный benchmark.
- Нагрузочный тест длился 20 с; для поиска редких деградаций нужен более
  длительный soak-тест.

## Артефакты

| Файл | Что внутри |
|------|------------|
| `docs/step2/jmh-results.txt` | итоговая таблица JMH |
| `docs/step2/jmh-console.txt` | полный лог JMH |
| `docs/step2/jmeter-summary.md` | сводка JMeter |
| `docs/step2/jmeter-report.png` | JMeter Dashboard |
| `docs/step2/jfr-analysis.txt` | JFR: hot methods, аллокации, GC, CPU |
| `docs/step2/thread-dump-load-1.txt`, `-2.txt` | сырые thread dumps |
| `docs/step2/thread-dump-summary-1.txt`, `-2.txt` | краткие сводки |
| `docs/step2/class-histogram-summary.txt` | top классов из `jcmd` |
| `docs/step2/visualvm-monitor.png` | VisualVM Monitor под нагрузкой |
| `docs/step2/visualvm-heapdump.png` | heap dump в VisualVM |
| `docs/step2/visualvm-cpu-sampler.png` | снимок Sampler |

## Вывод

На локальном стенде приложение стабильно обрабатывает ~2,5 тыс. read-запросов
в секунду с p95 = 1 мс и нулём ошибок. CPU не является узким местом: JVM User
в среднем 4,33 %, в hot methods доминирует сериализация Jackson, а не код
парсера. Основные проблемы — аллокации на `parallelStream` и Hibernate,
частота young GC и холостой полный проход `findAll()` на каждый `/answer`.
Критических блокировок и утечек памяти не найдено: 0 `BLOCKED`, live set
35–40 МБ, паузы GC короткие. Найденные риски (полный скан, блокирующий fetch
в пуле, общий commonPool) стоит исправлять на шаге анализа и оптимизации,
а не в рамках текущего шага.

Шаг 2 завершён: VisualVM/JMeter настроены, профиль и дампы сняты, JMH и
нагрузочные результаты сохранены, узкие места зафиксированы.
