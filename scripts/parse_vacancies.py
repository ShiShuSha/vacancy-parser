#!/usr/bin/env python3
"""Generate synchronous parse requests against a running vacancy-parser app.

The script is intentionally small and uses only the Python standard library.
It posts unique URLs to /api/vacancies/parse and prints a JSON summary.
"""

import argparse
import json
import math
import statistics
import sys
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from urllib import error, request


def post_parse(base_url: str, url: str, timeout: float):
    payload = json.dumps({"url": url}).encode("utf-8")
    http_request = request.Request(
        base_url.rstrip("/") + "/api/vacancies/parse",
        data=payload,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()

    try:
        with request.urlopen(http_request, timeout=timeout) as response:
            body = response.read().decode("utf-8", "replace")
            return {
                "status": response.status,
                "seconds": time.perf_counter() - started,
                "url": url,
                "error": None,
                "body": body[:300],
            }
    except error.HTTPError as exception:
        body = exception.read().decode("utf-8", "replace")
        return {
            "status": exception.code,
            "seconds": time.perf_counter() - started,
            "url": url,
            "error": None,
            "body": body[:300],
        }
    except Exception as exception:  # noqa: BLE001 - report every transport error
        return {
            "status": 0,
            "seconds": time.perf_counter() - started,
            "url": url,
            "error": str(exception),
            "body": "",
        }


def percentile(values, percent):
    if not values:
        return 0.0
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, int(math.ceil(percent / 100.0 * len(ordered))) - 1))
    return ordered[index]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--stub-url", default="http://localhost:8081")
    parser.add_argument("--count", type=int, default=250)
    parser.add_argument("--offset", type=int, default=0)
    parser.add_argument("--concurrency", type=int, default=8)
    parser.add_argument("--timeout", type=float, default=60.0)
    parser.add_argument("--prefix", default="step3")
    parser.add_argument("--output", default="")
    args = parser.parse_args()

    if args.count < 1:
        parser.error("--count must be positive")

    urls = [
        f"{args.stub_url.rstrip('/')}/career.habr.com/vacancies/"
        f"{args.prefix}-{args.offset + index}"
        for index in range(args.count)
    ]
    started = time.perf_counter()
    results = []
    progress_step = max(1, args.count // 10)

    with ThreadPoolExecutor(max_workers=max(1, args.concurrency)) as executor:
        futures = [
            executor.submit(post_parse, args.base_url, url, args.timeout)
            for url in urls
        ]
        for completed, future in enumerate(as_completed(futures), 1):
            results.append(future.result())
            if completed % progress_step == 0 or completed == args.count:
                print(f"parsed {completed}/{args.count}", flush=True)

    elapsed = time.perf_counter() - started
    success = sum(1 for result in results if 200 <= result["status"] < 300)
    errors = len(results) - success
    latencies = [result["seconds"] * 1000.0 for result in results]
    error_samples = [
        {
            "status": result["status"],
            "url": result["url"],
            "error": result["error"],
            "body": result["body"],
        }
        for result in results
        if not 200 <= result["status"] < 300
    ][:10]

    summary = {
        "count": len(results),
        "success": success,
        "errors": errors,
        "concurrency": args.concurrency,
        "offset": args.offset,
        "elapsed_seconds": round(elapsed, 3),
        "throughput_per_second": round(len(results) / elapsed, 2) if elapsed else 0.0,
        "latency_ms": {
            "avg": round(statistics.fmean(latencies), 2) if latencies else 0.0,
            "p50": round(percentile(latencies, 50), 2),
            "p95": round(percentile(latencies, 95), 2),
            "p99": round(percentile(latencies, 99), 2),
            "max": round(max(latencies), 2) if latencies else 0.0,
        },
        "error_samples": error_samples,
    }

    print(json.dumps(summary, ensure_ascii=False, indent=2))

    if args.output:
        with open(args.output, "w", encoding="utf-8") as output_file:
            json.dump(summary, output_file, ensure_ascii=False, indent=2)
            output_file.write("\n")

    return 0 if errors == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
