# Результаты JMeter

Тест: `load-tests/vacancy-parser.jmx`, длительность: 20.2 с.

| Запрос | Samples | Errors | Error % | Avg, ms | p50, ms | p95, ms | p99, ms | Max, ms | Throughput, req/s |
|--------|---------|--------|---------|---------|---------|---------|---------|---------|-------------------|
| POST /api/vacancies/parse (seed) | 50 | 0 | 0 | 5.64 | 5 | 7 | 42 | 42 | 165.02 |
| GET /answer | 50000 | 0 | 0 | 0.25 | 0 | 1 | 1 | 13 | 2508.91 |
| GET /api/vacancies/jobs | 100 | 0 | 0 | 1.64 | 2 | 3 | 3 | 4 | 24.81 |
| POST /api/vacancies/parse | 100 | 0 | 0 | 5.6 | 5 | 17 | 17 | 19 | 21.97 |

HTML-отчёт: `load-tests/report/index.html`.
