# Проверка проекта по официальным критериям оценивания (историческая, Шаг 3)

- **Дата:** 2026-12-15
- **Ветка:** `feature/step1-micrometer-prometheus-grafana`
- **Проверяемый шаг:** Шаг 3 — анализ памяти и GC
- **Актуальная проверка:** `docs/step4/criteria-check.md` (Шаги 1–4, 2026-12-18)

Документ фиксирует состояние проекта на момент Шага 3 и приведён к официальной
таблице критериев (максимум 40 баллов: 5 + 7 + 12 + 16). На Шаге 3 код
приложения не менялся: добавлены скрипты анализа, JMeter-планы и документация.
Индексы на таблицу `vacancies` и остальные оптимизации Шага 4 появились позже.

## 1. Официальные критерии оценивания на момент Шага 3

| № | Критерий | Баллы | Где реализовано | Подтверждение | Статус на Шаге 3 |
|---|---|---:|---|---|---|
| 1 | Spring Boot Actuator: health, info, metrics, thread dump, HTTP-запросы | 5 | Actuator, `ParserMetrics`, `application.properties` | `/actuator/health`, `/actuator/info`, `/actuator/metrics`, `/actuator/threaddump`; `docs/step2/thread-dump-load-1.txt`, `thread-dump-load-2.txt` | ✅ |
| 2 | Prometheus + Grafana, JMeter throughput/latency, `@Transactional`, индексы на таблицу | 7 | `micrometer-registry-prometheus`, `monitoring/`, JMeter-планы, `@Transactional` в `VacancyService`; индексов, кроме уникального `url`, ещё нет | `docs/step3/load-summary.md`, дашборд Grafana, `docs/screenshots/` | ⚠️ частично: индексы добавлены на Шаге 4 |
| 3 | Кастомные метрики Micrometer, JMH для многопоточных решений, анализ GC, графики Grafana | 12 | `ParserMetrics`, `ParsingStrategiesBenchmark`, анализ GC/heap/JFR/MAT | `docs/step2/jmh-results.txt`, `docs/step3/gc-summary.md`, `jfr-alloc-stacks.md`, `mat-summary.md`, `memory-timeline.svg` | ✅ |
| 4 | OpenTelemetry: трейсинг и логирование, анализ алгоритмической сложности, bounded contexts | 16 | Не начат | — | ❌ |

На момент Шага 3 были закрыты критерии 1 и 3 (5 + 12 = 17 из 40 баллов);
критерий 2 не был закрыт из-за отсутствия индексов, критерий 4 относится к
Шагу 5. После Шага 4 критерий 2 закрыт — см. `docs/step4/criteria-check.md`.

## 2. Проверка требований Шага 3

По заданию требовалось изучить, как парсинг влияет на GC, как часто вызывается
GC и какие объекты занимают больше всего памяти.

| Требование | Что сделано | Где смотреть | Статус |
|---|---|---|---|
| Как парсинг влияет на сборку мусора | Пять сценариев: `idle`, `parse-burst`, `read-before-growth`, `parse-load`, `read-after-growth`; отдельно измерены аллокации, young GC, live set и heap dump | `docs/step3/report.md`, `docs/step3/gc-summary.md`, `docs/step3/load-summary.md` | ✅ |
| Как часто вызывается GC | Для каждого сценария посчитаны young GC, GC/мин, avg/p95/max паузы, сумма пауз и доля времени в паузах; диагностические Full GC от `jcmd GC.run` исключены | `docs/step3/gc-summary.md`, `docs/step3/gc-events.csv` | ✅ |
| Какие объекты занимают больше всего памяти | Heap dump разобран в Eclipse MAT 1.17.0: Top Components, Dominators, Leak Suspects, System Overview; дополнительно снят `jcmd GC.class_histogram` | `docs/step3/mat-summary.md`, `docs/step3/class-histogram-summary.txt`, `docs/step3/report.md` | ✅ |
| Влияние парсинга на heap | Чекпоинты после `GC.run` + `GC.heap_info`; рассчитаны байты на вакансию и построен график used heap/live set | `docs/step3/heap-growth.md`, `docs/step3/heap-growth.csv`, `docs/step3/memory-timeline.svg` | ✅ |
| Аллокации по классам и стекам | JFR `jdk.ObjectAllocationSample` разобран по количеству сэмплов; показано, почему веса TLAB нельзя использовать как объём | `docs/step3/jfr-alloc-stacks.md`, `docs/step3/jfr-*-analysis.txt` | ✅ |
| Аллокации на операцию | JMH `-prof gc` для `for`, `Stream`, `parallelStream` на 8/32/128 страницах | `docs/step3/jmh-gc-results.txt`, `docs/step3/jmh-summary.md` | ✅ |
| Визуализация | SVG с used heap по jstat, live set после `GC.run`, границами сценариев и чекпоинтами | `docs/step3/memory-timeline.svg` | ✅ |
| Воспроизводимость | Оркестратор и отдельные скрипты; сырые JFR/HPROF/GC-логи исключены из git | `scripts/step3_memory_analysis.py`, `scripts/plot_step3_memory.py`, `scripts/jfr_alloc_stacks.py`, `scripts/summarize_mat_report.py`, `scripts/summarize_jmh_gc.py` | ✅ |

## 3. Ключевые результаты Шага 3

- **GC.** `idle` и `parse-burst` — 0 young GC. `read-before-growth` — 1 376 young GC/мин (avg 3,27 мс, p95 3,53 мс). `parse-load` — 113 young GC/мин (avg 3,29 мс). `read-after-growth` — 2 638 young GC/мин плюс 214 реальных Full GC (`G1 Compaction Pause`), 52,48% времени в паузах.
- **Live heap.** 36,58 МБ на baseline → 39,72 МБ после 1 550 вакансий → 73,78 МБ после 25 647 вакансий → 83,59 МБ после конкурентного чтения. Инкрементально парсинг добавляет 1,4–1,6 КиБ на вакансию.
- **Тяжёлые объекты (MAT).** `Vacancy` — 18,5 МиБ (28,77%), `SessionLocal` — 12,8 МиБ (19,93%), `String` — 5,6 МиБ (8,67%), `LaunchedClassLoader` — 4,2 МиБ (6,51%), `ParseJobService` — 3,7 МиБ (5,74%).
- **Деградация.** Причина — не парсинг, а `/answer`, который на каждый запрос делает `findAll()` всей таблицы. После роста до 25 647 строк throughput упал с 5 363,64 до 87,92 req/s (в 61 раз), avg latency выросла с 3,38 до 209,25 мс.
- **JFR.** По весам `Instant` занимает 94,78%, но по сэмплам — 1,75%. В парсинге по сэмплам доминируют `byte[]` (28,84% в burst и 30,18% в parse-load). Веса TLAB — не объём аллокаций.
- **JMH.** Около 68 КиБ аллокаций на HTML-страницу во всех стратегиях. `parallelStream` быстрее `for` в 2,3–5,6 раза, отличие по аллокациям — не более 1,2%.

## 4. Как проверить Шаг 3

```powershell
# Тесты и сборка
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package

# Полный прогон Шага 3 (приложение уже собрано)
python scripts\step3_memory_analysis.py --skip-build

# Пересборка сводок и графика из сохранённых артефактов
python scripts\plot_step3_memory.py
python scripts\jfr_alloc_stacks.py
python scripts\summarize_jmh_gc.py
```

Сырые `JFR`, `HPROF`, GC-лог и jstat-лог лежат в `diagnostics/step3/` и исключены из git. В репозиторий попадают только сводки, CSV, скрипты и SVG.

## 5. Ограничения Шага 3

- Прогон длился 143 с, поэтому `@Scheduled`-очистка задач (интервал 300 с) не успела сработать. Накопление 25 097 задач зафиксировано, но длительная утечка не проверялась.
- Использовался локальный HTML-стаб вместо реального Habr: без сетевых задержек и капчи.
- H2 in-memory: структуры БД сами занимают около 17 МиБ, дисковый I/O не учитывается.
- JFR-веса TLAB искажают доли классов; выводы построены на количестве сэмплов и GC-логе.
- JMH измеряет разбор HTML-фикстуры в изоляции, а не полный HTTP/H2-путь.
- На момент Шага 3 оптимизации Шага 4 ещё не были внесены: read-путь и карта задач оставались источником деградации.

## 6. Итог

Шаг 3 выполнен: частота GC, паузы, тяжёлые объекты и влияние парсинга на heap
измерены, визуализированы и описаны. На момент Шага 3 проект закрывал
официальные критерии 1 и 3; критерий 2 был закрыт на Шаге 4 (индексы), критерий
4 остаётся на Шаг 5. Актуальная проверка: `docs/step4/criteria-check.md`.
