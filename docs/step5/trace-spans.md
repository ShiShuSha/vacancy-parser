# Трейсы Jaeger: диаграммы выполнения запросов

Артефакты получены из Jaeger v2 (`jaegertracing/jaeger:2.23.0`), куда приложение
экспортирует спаны OpenTelemetry по OTLP HTTP (`http://localhost:4318/v1/traces`).
Сырые ответы Jaeger API v3 лежат в `docs/step5/traces/`, SVG-диаграммы — в
`docs/step5/diagrams/`. Диаграммы и таблицы пересобираются командой
`python scripts/step5_trace_report.py`.

## Сводка

| Трейс | Операция | Trace ID | Спанов | Глубина | Длительность | Ошибка | Диаграмма |
|---|---|---|---:|---:|---:|---|---|
| `parse-habr` — Синхронный разбор Habr Career (первый запрос) | `http post /api/vacancies/parse` | `e794c2b1131ca3e68ad4dcab8de05509` | 6 | 4 | 2.25 с | нет | [`diagrams/trace-parse-habr.svg`](diagrams/trace-parse-habr.svg) |
| `parse-habr-warm` — Синхронный разбор Habr Career (повторный запрос) | `http post /api/vacancies/parse` | `029823c5dc4b8f47c8ea3c38775a1945` | 6 | 4 | 602.6 мс | нет | [`diagrams/trace-parse-habr-warm.svg`](diagrams/trace-parse-habr-warm.svg) |
| `parse-zarplata` — Синхронный разбор Zarplata.ru | `http post /api/vacancies/parse` | `a3f80f78acb1f998f451fca4d0f4702b` | 6 | 4 | 760.7 мс | нет | [`diagrams/trace-parse-zarplata.svg`](diagrams/trace-parse-zarplata.svg) |
| `parse-async-zarplata` — Асинхронный разбор Zarplata.ru | `http post /api/vacancies/parse/async` | `78683d50d76fa3eac0fd39b69359ed91` | 6 | 4 | 510.1 мс | нет | [`diagrams/trace-parse-async-zarplata.svg`](diagrams/trace-parse-async-zarplata.svg) |
| `parse-error` — Ошибка разбора: неподдерживаемый сайт | `http post /api/vacancies/parse` | `46a676512324303db4f46536956e0f65` | 2 | 2 | 8.07 мс | да (1) | [`diagrams/trace-parse-error.svg`](diagrams/trace-parse-error.svg) |
| `answer-filter` — Запрос /answer с фильтром по городу и сортировкой по зарплате | `http get /answer` | `f023da2d1b56543fdbdebb5a1a159df3` | 2 | 2 | 5.33 мс | нет | [`diagrams/trace-answer-filter.svg`](diagrams/trace-answer-filter.svg) |
| `answer-unfiltered` — Запрос /answer без фильтров | `http get /answer` | `448c41f2f43193062b39518a01d7f94c` | 2 | 2 | 56.3 мс | нет | [`diagrams/trace-answer-unfiltered.svg`](diagrams/trace-answer-unfiltered.svg) |
| `scheduled-retry` — Фоновая задача планировщика retryFailedJobs | `task parseJobService.retryFailedJobs` | `ab6459bd232cde289e4f2e53e913342e` | 1 | 1 | 1.03 мс | нет | [`diagrams/trace-scheduled-retry.svg`](diagrams/trace-scheduled-retry.svg) |
| `scheduled-retry-error` — Повтор неудачной задачи планировщиком: ошибка в дочернем спане | `task parseJobService.retryFailedJobs` | `cc9af09e2cf343179ea30fe905152f7d` | 2 | 2 | 12.8 мс | да (1) | [`diagrams/trace-scheduled-retry-error.svg`](diagrams/trace-scheduled-retry-error.svg) |
| `scheduled-cleanup` — Фоновая задача планировщика cleanupFinishedJobs | `task parseJobService.cleanupFinishedJobs` | `4d929d586413b28f56aa4fcca4b4e077` | 1 | 1 | 0.85 мс | нет | [`diagrams/trace-scheduled-cleanup.svg`](diagrams/trace-scheduled-cleanup.svg) |

## Диаграммы

### Синхронный разбор Habr Career (первый запрос) (`parse-habr`)

Trace ID: `e794c2b1131ca3e68ad4dcab8de05509` · длительность 2.25 с · спанов: 6

![Синхронный разбор Habr Career (первый запрос)](diagrams/trace-parse-habr.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | SERVER | Parser | 0.00 | 2247.71 | 100.0% | exception=none, http.url=/api/vacancies/parse, method=POST, outcome=SUCCESS, status=200, uri=/api/vacancies/parse |
| &nbsp;&nbsp;└─ `vacancy.parse` | INTERNAL | Parser | 62.36 | 2166.68 | 96.4% | vacancy.html.size=87318, vacancy.id=1, vacancy.parser=habr, vacancy.result=success, vacancy.url=https://career.habr.com/vacancies/1000168362 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.fetch` | INTERNAL | Parser | 62.89 | 1740.67 | 77.4% | vacancy.html.size=87318, vacancy.parser=habr, vacancy.stage=fetch, vacancy.url=https://career.habr.com/vacancies/1000168362 |
| &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;└─ `http get` | CLIENT | Parser | 92.38 | 1658.63 | 73.8% | client.name=career.habr.com, exception=none, http.url=https://career.habr.com/vacancies/1000168362, method=GET, outcome=SUCCESS, status=200, uri=/vacancies/1000168362 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.html` | INTERNAL | Parser | 1803.61 | 89.47 | 4.0% | vacancy.html.size=87318, vacancy.parser=habr, vacancy.stage=html, vacancy.title=Automation QA (Java) |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.persist` | INTERNAL | Parser | 1893.14 | 335.19 | 14.9% | vacancy.id=1, vacancy.parser=habr, vacancy.stage=persist |

Сырой JSON: [`traces/parse-habr.json`](traces/parse-habr.json)

### Синхронный разбор Habr Career (повторный запрос) (`parse-habr-warm`)

Trace ID: `029823c5dc4b8f47c8ea3c38775a1945` · длительность 602.6 мс · спанов: 6

![Синхронный разбор Habr Career (повторный запрос)](diagrams/trace-parse-habr-warm.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | SERVER | Parser | 0.00 | 602.57 | 100.0% | exception=none, http.url=/api/vacancies/parse, method=POST, outcome=SUCCESS, status=200, uri=/api/vacancies/parse |
| &nbsp;&nbsp;└─ `vacancy.parse` | INTERNAL | Parser | 1.49 | 600.11 | 99.6% | vacancy.html.size=87859, vacancy.id=3, vacancy.parser=habr, vacancy.result=success, vacancy.url=https://career.habr.com/vacancies/1000170300 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.fetch` | INTERNAL | Parser | 1.54 | 588.33 | 97.6% | vacancy.html.size=87859, vacancy.parser=habr, vacancy.stage=fetch, vacancy.url=https://career.habr.com/vacancies/1000170300 |
| &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;└─ `http get` | CLIENT | Parser | 1.83 | 536.11 | 89.0% | client.name=career.habr.com, exception=none, http.url=https://career.habr.com/vacancies/1000170300, method=GET, outcome=SUCCESS, status=200, uri=/vacancies/1000170300 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.html` | INTERNAL | Parser | 589.93 | 8.57 | 1.4% | vacancy.html.size=87859, vacancy.parser=habr, vacancy.stage=html, vacancy.title=Инженер по автоматизированному тестированию (Ja… |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.persist` | INTERNAL | Parser | 598.54 | 2.76 | 0.5% | vacancy.id=3, vacancy.parser=habr, vacancy.stage=persist |

Сырой JSON: [`traces/parse-habr-warm.json`](traces/parse-habr-warm.json)

### Синхронный разбор Zarplata.ru (`parse-zarplata`)

Trace ID: `a3f80f78acb1f998f451fca4d0f4702b` · длительность 760.7 мс · спанов: 6

![Синхронный разбор Zarplata.ru](diagrams/trace-parse-zarplata.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | SERVER | Parser | 0.00 | 760.74 | 100.0% | exception=none, http.url=/api/vacancies/parse, method=POST, outcome=SUCCESS, status=200, uri=/api/vacancies/parse |
| &nbsp;&nbsp;└─ `vacancy.parse` | INTERNAL | Parser | 1.35 | 757.42 | 99.6% | vacancy.html.size=599182, vacancy.id=2, vacancy.parser=zarplata, vacancy.result=success, vacancy.url=https://zarplata.ru/vacancy/138963182 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.fetch` | INTERNAL | Parser | 1.49 | 728.61 | 95.8% | vacancy.html.size=599182, vacancy.parser=zarplata, vacancy.stage=fetch, vacancy.url=https://zarplata.ru/vacancy/138963182 |
| &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;└─ `http get` | CLIENT | Parser | 1.85 | 562.61 | 74.0% | client.name=zarplata.ru, exception=none, http.url=https://zarplata.ru/vacancy/138963182, method=GET, outcome=SUCCESS, status=200, uri=/vacancy/138963182 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.html` | INTERNAL | Parser | 730.15 | 24.70 | 3.2% | vacancy.html.size=599182, vacancy.parser=zarplata, vacancy.stage=html, vacancy.title=Бухгалтер В архиве с 28 ноября 2026 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.persist` | INTERNAL | Parser | 754.90 | 3.57 | 0.5% | vacancy.id=2, vacancy.parser=zarplata, vacancy.stage=persist |

Сырой JSON: [`traces/parse-zarplata.json`](traces/parse-zarplata.json)

### Асинхронный разбор Zarplata.ru (`parse-async-zarplata`)

Trace ID: `78683d50d76fa3eac0fd39b69359ed91` · длительность 510.1 мс · спанов: 6

![Асинхронный разбор Zarplata.ru](diagrams/trace-parse-async-zarplata.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http post /api/vacancies/parse/async` | SERVER | Parser | 0.00 | 4.77 | 0.9% | exception=none, http.url=/api/vacancies/parse/async, method=POST, outcome=SUCCESS, status=202, uri=/api/vacancies/parse/async |
| &nbsp;&nbsp;└─ `vacancy.parse` | INTERNAL | Parser | 1.34 | 508.80 | 99.7% | vacancy.html.size=599182, vacancy.id=2, vacancy.parser=zarplata, vacancy.result=success, vacancy.url=https://zarplata.ru/vacancy/138963182 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.fetch` | INTERNAL | Parser | 1.41 | 492.29 | 96.5% | vacancy.html.size=599182, vacancy.parser=zarplata, vacancy.stage=fetch, vacancy.url=https://zarplata.ru/vacancy/138963182 |
| &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;└─ `http get` | CLIENT | Parser | 1.72 | 419.79 | 82.3% | client.name=zarplata.ru, exception=none, http.url=https://zarplata.ru/vacancy/138963182, method=GET, outcome=SUCCESS, status=200, uri=/vacancy/138963182 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.html` | INTERNAL | Parser | 493.77 | 13.73 | 2.7% | vacancy.html.size=599182, vacancy.parser=zarplata, vacancy.stage=html, vacancy.title=Бухгалтер В архиве с 28 ноября 2026 |
| &nbsp;&nbsp;&nbsp;&nbsp;└─ `vacancy.persist` | INTERNAL | Parser | 507.54 | 2.30 | 0.5% | vacancy.id=2, vacancy.parser=zarplata, vacancy.stage=persist |

Сырой JSON: [`traces/parse-async-zarplata.json`](traces/parse-async-zarplata.json)

### Ошибка разбора: неподдерживаемый сайт (`parse-error`)

Trace ID: `46a676512324303db4f46536956e0f65` · длительность 8.07 мс · спанов: 2

![Ошибка разбора: неподдерживаемый сайт](diagrams/trace-parse-error.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http post /api/vacancies/parse` | SERVER | Parser | 0.00 | 8.07 | 100.0% | exception=none, http.url=/api/vacancies/parse, method=POST, outcome=CLIENT_ERROR, status=400, uri=/api/vacancies/parse |
| &nbsp;&nbsp;└─ `vacancy.parse` | INTERNAL | Parser | 0.89 | 1.84 | 22.8% | vacancy.parser=unknown, vacancy.result=error, vacancy.url=https://example.com/vacancy/1; status=Неподдерживаемый сайт: https://example.com/vacancy/1. Поддерживаются career.habr.com и zarplata.ru; ERROR |

Сырой JSON: [`traces/parse-error.json`](traces/parse-error.json)

### Запрос /answer с фильтром по городу и сортировкой по зарплате (`answer-filter`)

Trace ID: `f023da2d1b56543fdbdebb5a1a159df3` · длительность 5.33 мс · спанов: 2

![Запрос /answer с фильтром по городу и сортировкой по зарплате](diagrams/trace-answer-filter.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http get /answer` | SERVER | Parser | 0.00 | 5.33 | 100.0% | exception=none, http.url=/answer, method=GET, outcome=SUCCESS, status=200, uri=/answer |
| &nbsp;&nbsp;└─ `vacancy.answer` | INTERNAL | Parser | 0.82 | 2.78 | 52.1% | vacancy.answer.direction=desc, vacancy.answer.filter.city=Москва, vacancy.answer.page=0, vacancy.answer.returned=1, vacancy.answer.size=10, vacancy.answer.sort_by=salary, vacancy.answer.total=1 |

Сырой JSON: [`traces/answer-filter.json`](traces/answer-filter.json)

### Запрос /answer без фильтров (`answer-unfiltered`)

Trace ID: `448c41f2f43193062b39518a01d7f94c` · длительность 56.3 мс · спанов: 2

![Запрос /answer без фильтров](diagrams/trace-answer-unfiltered.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `http get /answer` | SERVER | Parser | 0.00 | 56.26 | 100.0% | exception=none, http.url=/answer, method=GET, outcome=SUCCESS, status=200, uri=/answer |
| &nbsp;&nbsp;└─ `vacancy.answer` | INTERNAL | Parser | 4.73 | 41.27 | 73.4% | vacancy.answer.direction=desc, vacancy.answer.page=0, vacancy.answer.returned=3, vacancy.answer.size=10, vacancy.answer.sort_by=publicationDate, vacancy.answer.total=3 |

Сырой JSON: [`traces/answer-unfiltered.json`](traces/answer-unfiltered.json)

### Фоновая задача планировщика retryFailedJobs (`scheduled-retry`)

Trace ID: `ab6459bd232cde289e4f2e53e913342e` · длительность 1.03 мс · спанов: 1

![Фоновая задача планировщика retryFailedJobs](diagrams/trace-scheduled-retry.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `task parseJobService.retryFailedJobs` | INTERNAL | Parser | 0.00 | 1.03 | 100.0% | code.function=retryFailedJobs, code.namespace=com.example.Parser.service.ParseJobService, exception=none, outcome=SUCCESS |

Сырой JSON: [`traces/scheduled-retry.json`](traces/scheduled-retry.json)

### Повтор неудачной задачи планировщиком: ошибка в дочернем спане (`scheduled-retry-error`)

Trace ID: `cc9af09e2cf343179ea30fe905152f7d` · длительность 12.8 мс · спанов: 2

![Повтор неудачной задачи планировщиком: ошибка в дочернем спане](diagrams/trace-scheduled-retry-error.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `task parseJobService.retryFailedJobs` | INTERNAL | Parser | 0.00 | 12.29 | 96.1% | code.function=retryFailedJobs, code.namespace=com.example.Parser.service.ParseJobService, exception=none, outcome=SUCCESS |
| &nbsp;&nbsp;└─ `vacancy.parse` | INTERNAL | Parser | 12.26 | 0.53 | 4.1% | vacancy.parser=unknown, vacancy.result=error, vacancy.url=https://example.com/vacancy/1, @jaeger@warnings=[clock skew adjustment disabled; not applying c…; status=Неподдерживаемый сайт: https://example.com/vacancy/1. Поддерживаются career.habr.com и zarplata.ru; ERROR |

Сырой JSON: [`traces/scheduled-retry-error.json`](traces/scheduled-retry-error.json)

### Фоновая задача планировщика cleanupFinishedJobs (`scheduled-cleanup`)

Trace ID: `4d929d586413b28f56aa4fcca4b4e077` · длительность 0.85 мс · спанов: 1

![Фоновая задача планировщика cleanupFinishedJobs](diagrams/trace-scheduled-cleanup.svg)

| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |
|---|---|---|---:|---:|---:|---|
| `task parseJobService.cleanupFinishedJobs` | INTERNAL | Parser | 0.00 | 0.85 | 100.0% | code.function=cleanupFinishedJobs, code.namespace=com.example.Parser.service.ParseJobService, exception=none, outcome=SUCCESS |

Сырой JSON: [`traces/scheduled-cleanup.json`](traces/scheduled-cleanup.json)

