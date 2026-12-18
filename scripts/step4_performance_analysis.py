#!/usr/bin/env python3
"""Step 4: repeatable performance verification for the vacancy parser.

The script runs the same five scenarios as Step 3 (idle, parse-burst,
read-before-growth, read-after-growth and the same JMeter plans) against the
optimized build, captures GC logs, JFR recordings and heap checkpoints, and
writes compact summaries to docs/step4.  It also regenerates the JFR
allocation tables (``jfr-alloc-stacks.md``) and the heap SVG
(``memory-timeline.svg``).  Raw JFR/HPROF/GC files stay in diagnostics/step4.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import os
import re
import shutil
import socket
import statistics
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path
from urllib import error, request

ROOT = Path(__file__).resolve().parents[1]
DIAG = ROOT / "diagnostics" / "step4"
DOCS = ROOT / "docs" / "step4"
JAR = ROOT / "target" / "Parser-0.0.1-SNAPSHOT.jar"
STUB = ROOT / "load-tests" / "stub_server.py"
JMETER = ROOT / "tools" / "jmeter" / "bin" / "jmeter.bat"
# The same JMX plans as Step 3 keep the before/after load identical.
READ_PLAN = ROOT / "load-tests" / "step3-read.jmx"
PARSE_PLAN = ROOT / "load-tests" / "step3-parse.jmx"
PARSE_CLIENT = ROOT / "scripts" / "parse_vacancies.py"

GC_UPTIME = re.compile(r"\[(\d+(?:[.,]\d+)?)s\]")
GC_ID = re.compile(r"GC\((\d+)\)")
GC_PAUSE = re.compile(r"Pause (Young|Full)(?P<causes>(?: \([^)]*\))*)")
GC_HEAP = re.compile(r"(\d+)M->(\d+)M\((\d+)M\)")
GC_DURATION = re.compile(r"(\d+(?:[.,]\d+)?)ms")


def main() -> int:
    args = parse_args()
    ensure_directories()

    if not args.skip_build:
        build_jar()

    if not JAR.exists():
        raise RuntimeError(f"JAR not found: {JAR}. Build it or remove --skip-build.")

    if not JMETER.exists():
        raise RuntimeError(f"JMeter not found: {JMETER}. Run scripts/setup-step2-tools.ps1.")

    ensure_port_free(args.app_port, "application")
    ensure_port_free(args.stub_port, "stub")

    stub_process = None
    app_process = None
    jstat_process = None
    jstat_file = None
    jstat_error = None
    stopped = False

    try:
        stub_process = start_stub(args.stub_port)
        app_process = start_application(args)
        pid = app_process.pid
        (DIAG / "app.pid").write_text(str(pid), encoding="utf-8")
        wait_for_health(args.base_url, app_process, timeout=90)
        write_metadata(pid, args)
        jstat_process, jstat_file, jstat_error = start_jstat(pid)

        segments = []
        checkpoints = []
        load_runs = []

        if args.warmup_count > 0:
            warmup_started = time.perf_counter()
            warmup = run_parse_batch(args, 0, args.warmup_count)
            warmup["wall_seconds"] = round(time.perf_counter() - warmup_started, 3)
            load_runs.append(
                {
                    "name": "warmup",
                    "kind": "python",
                    "samples": warmup["count"],
                    "errors": warmup["errors"],
                    "avg_ms": warmup["latency_ms"]["avg"],
                    "p95_ms": warmup["latency_ms"]["p95"],
                    "p99_ms": warmup["latency_ms"]["p99"],
                    "throughput": warmup["throughput_per_second"],
                }
            )
            time.sleep(2)

        checkpoint(pid, args.base_url, checkpoints, "baseline")

        run_scenario(
            pid,
            "idle",
            lambda: time.sleep(args.idle_seconds),
            segments,
            jfr_enabled=not args.no_jfr,
        )
        checkpoint(pid, args.base_url, checkpoints, "after-idle")

        def parse_batches():
            for batch_index in range(args.parse_batches):
                offset = args.warmup_count + batch_index * args.batch_size
                started = time.perf_counter()
                summary = run_parse_batch(args, offset, args.batch_size)
                elapsed = time.perf_counter() - started
                summary["wall_seconds"] = round(elapsed, 3)
                summary["batch_offset"] = offset
                load_runs.append(
                    {
                        "name": f"parse-burst-{offset + args.batch_size}",
                        "kind": "python",
                        "samples": summary["count"],
                        "errors": summary["errors"],
                        "avg_ms": summary["latency_ms"]["avg"],
                        "p95_ms": summary["latency_ms"]["p95"],
                        "p99_ms": summary["latency_ms"]["p99"],
                        "throughput": summary["throughput_per_second"],
                    }
                )
                checkpoint(
                    pid,
                    args.base_url,
                    checkpoints,
                    f"after-parse-{offset + args.batch_size}",
                )

        run_scenario(pid, "parse-burst", parse_batches, segments, jfr_enabled=not args.no_jfr)
        checkpoint(pid, args.base_url, checkpoints, "after-parse-burst")

        read_before_growth = lambda: run_jmeter(
            args,
            READ_PLAN,
            DIAG / "step4-read-before-growth.jtl",
            DIAG / "step4-read-before-growth.log",
            {
                "threads": args.read_threads,
                "ramp": args.read_ramp,
                "duration": args.read_duration,
            },
        )
        run_scenario(
            pid,
            "read-before-growth",
            read_before_growth,
            segments,
            jfr_enabled=not args.no_jfr,
        )
        load_runs.append(last_jmeter_summary("read-before-growth"))
        checkpoint(pid, args.base_url, checkpoints, "after-read-before-growth")

        parse_load = lambda: run_jmeter(
            args,
            PARSE_PLAN,
            DIAG / "step4-parse-load.jtl",
            DIAG / "step4-parse-load.log",
            {
                "threads": args.parse_load_threads,
                "ramp": args.parse_load_ramp,
                "duration": args.parse_load_duration,
                "stubPort": args.stub_port,
            },
        )
        run_scenario(pid, "parse-load", parse_load, segments, jfr_enabled=not args.no_jfr)
        load_runs.append(last_jmeter_summary("parse-load"))
        checkpoint(pid, args.base_url, checkpoints, "after-parse-load")

        read_after = lambda: run_jmeter(
            args,
            READ_PLAN,
            DIAG / "step4-read-after-growth.jtl",
            DIAG / "step4-read-after-growth.log",
            {
                "threads": args.read_threads,
                "ramp": args.read_ramp,
                "duration": args.read_after_duration,
            },
        )
        run_scenario(pid, "read-after-growth", read_after, segments, jfr_enabled=not args.no_jfr)
        load_runs.append(last_jmeter_summary("read-after-growth"))
        checkpoint(pid, args.base_url, checkpoints, "after-read-after-growth")

        capture_prometheus(args.base_url)
        capture_heap_artifacts(pid)
        stop_jstat(jstat_process, jstat_file, jstat_error)
        jstat_process = None

        write_segments(segments)
        write_checkpoints(checkpoints)
        write_load_summary(load_runs)
        write_heap_growth(checkpoints)
        parse_gc_log(DIAG / "gc.log", segments, args.heap)
        analyze_all_jfr(args.no_jfr)

        if not args.no_jfr:
            run_doc_generator(
                "JFR allocation stacks",
                [
                    sys.executable,
                    str(ROOT / "scripts" / "jfr_alloc_stacks.py"),
                    "--jfr-dir",
                    str(DIAG),
                    "--step-label",
                    "Шага 4",
                    "--output",
                    str(DOCS / "jfr-alloc-stacks.md"),
                ],
            )

        run_doc_generator(
            "heap timeline",
            [sys.executable, str(ROOT / "scripts" / "plot_step4_memory.py")],
        )
        copy_class_histogram()

        print("")
        print("Step 4 raw artifacts: " + str(DIAG))
        print("Step 4 summaries:     " + str(DOCS))

        if args.keep_running:
            stopped = True
            print(f"Application left running: PID {pid}")
            print(f"Stub left running: PID {stub_process.pid}")
            print("Stop them manually when done.")
    finally:
        if not stopped:
            stop_jstat(jstat_process, jstat_file, jstat_error)

            if app_process is not None:
                stop_process(app_process, "application")

            if stub_process is not None:
                stop_process(stub_process, "stub")

    return 0


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app-port", type=int, default=8080)
    parser.add_argument("--stub-port", type=int, default=8081)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--heap", default="256m")
    parser.add_argument("--warmup-count", type=int, default=50)
    parser.add_argument("--idle-seconds", type=int, default=15)
    parser.add_argument("--parse-batches", type=int, default=6)
    parser.add_argument("--batch-size", type=int, default=250)
    parser.add_argument("--parse-concurrency", type=int, default=8)
    parser.add_argument("--read-duration", type=int, default=30)
    parser.add_argument("--read-threads", type=int, default=20)
    parser.add_argument("--read-ramp", type=int, default=5)
    parser.add_argument("--parse-load-duration", type=int, default=15)
    parser.add_argument("--parse-load-threads", type=int, default=4)
    parser.add_argument("--parse-load-ramp", type=int, default=1)
    parser.add_argument("--read-after-duration", type=int, default=30)
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--no-jfr", action="store_true")
    parser.add_argument("--keep-running", action="store_true")
    return parser.parse_args()


def ensure_directories():
    DIAG.mkdir(parents=True, exist_ok=True)
    DOCS.mkdir(parents=True, exist_ok=True)

    for name in ("gc.log", "jstat-gc.log", "heap-info.log"):
        path = DIAG / name
        if path.exists():
            path.unlink()


def build_jar():
    print("Building application JAR...")
    completed = subprocess.run(
        ["cmd", "/c", str(ROOT / "mvnw.cmd"), "-q", "-DskipTests", "package"],
        cwd=ROOT,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )

    if completed.returncode != 0:
        raise RuntimeError(
            "Maven build failed:\n" + completed.stdout[-4000:] + completed.stderr[-4000:]
        )


def ensure_port_free(port: int, name: str):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as client:
        client.settimeout(0.5)
        if client.connect_ex(("127.0.0.1", port)) == 0:
            raise RuntimeError(
                f"Port {port} ({name}) is already in use. Stop the process before the run."
            )


def start_stub(port: int):
    print(f"Starting stub server on port {port}...")
    stdout = open(DIAG / "stub.out.log", "w", encoding="utf-8")
    stderr = open(DIAG / "stub.err.log", "w", encoding="utf-8")
    process = subprocess.Popen(
        [sys.executable, str(STUB), "--port", str(port)],
        cwd=ROOT,
        stdout=stdout,
        stderr=stderr,
        creationflags=creation_flags(),
    )

    for _ in range(50):
        if port_open("127.0.0.1", port):
            return process
        if process.poll() is not None:
            raise RuntimeError("Stub server exited. See diagnostics/step4/stub.err.log")
        time.sleep(0.2)

    raise RuntimeError("Stub server did not start in time")


def start_application(args: argparse.Namespace):
    print(f"Starting application with -Xms{args.heap} -Xmx{args.heap}...")
    gc_log = DIAG / "gc.log"
    app_out = open(DIAG / "app.out.log", "w", encoding="utf-8")
    app_err = open(DIAG / "app.err.log", "w", encoding="utf-8")
    command = [
        "java",
        f"-Xms{args.heap}",
        f"-Xmx{args.heap}",
        "-XX:+UseG1GC",
        f"-Xlog:gc*:file={gc_log}:time,uptime,level,tags",
        "-Dcom.sun.management.jmxremote",
        "-Dcom.sun.management.jmxremote.port=9010",
        "-Dcom.sun.management.jmxremote.authenticate=false",
        "-Dcom.sun.management.jmxremote.ssl=false",
        "-Dcom.sun.management.jmxremote.local.only=true",
        "-jar",
        str(JAR),
    ]
    return subprocess.Popen(
        command,
        cwd=ROOT,
        stdout=app_out,
        stderr=app_err,
        creationflags=creation_flags(),
    )


def wait_for_health(base_url: str, process, timeout: int = 90):
    deadline = time.time() + timeout

    while time.time() < deadline:
        if process.poll() is not None:
            raise RuntimeError(
                "Application exited during startup. See diagnostics/step4/app.out.log"
            )

        try:
            data = http_json(base_url.rstrip("/") + "/actuator/health", timeout=2)
            if data.get("status") == "UP":
                print("Application is UP")
                return
        except Exception:  # noqa: BLE001 - startup polling
            pass

        time.sleep(1)

    raise RuntimeError("Application did not become UP in time")


def start_jstat(pid: int):
    print("Starting jstat sampling (1 s)...")
    stdout = open(DIAG / "jstat-gc.log", "w", encoding="utf-8")
    stderr = open(DIAG / "jstat-gc.err.log", "w", encoding="utf-8")
    process = subprocess.Popen(
        ["jstat", "-gc", "-t", str(pid), "1000"],
        stdout=stdout,
        stderr=stderr,
        creationflags=creation_flags(),
    )
    time.sleep(2)

    if process.poll() is not None:
        print("jstat is not available; GC log remains the primary source.")
        return None, stdout, stderr

    return process, stdout, stderr


def stop_jstat(process, stdout, stderr):
    if process is not None and process.poll() is None:
        stop_process(process, "jstat")

    for stream in (stdout, stderr):
        try:
            if stream:
                stream.close()
        except Exception:  # noqa: BLE001 - best effort
            pass


def stop_process(process, name: str):
    if process is None or process.poll() is not None:
        return

    try:
        process.terminate()
        process.wait(timeout=10)
    except Exception:  # noqa: BLE001 - best effort
        try:
            process.kill()
        except Exception:  # noqa: BLE001 - best effort
            pass
        print(f"Stopped {name} forcefully")


def run_scenario(pid: int, name: str, action, segments, jfr_enabled: bool):
    safe_name = re.sub(r"[^a-zA-Z0-9_.-]+", "-", name)
    jfr_path = DIAG / f"jfr-{safe_name}.jfr"

    if jfr_enabled:
        start_jfr(pid, safe_name, jfr_path)

    started_wall = time.time()
    started_uptime = vm_uptime(pid)
    print(f"")
    print(f"=== Scenario: {name} (uptime {started_uptime:.1f}s) ===")

    try:
        action()
    finally:
        ended_uptime = vm_uptime(pid)
        ended_wall = time.time()

        if jfr_enabled:
            stop_jfr(pid, safe_name)

        segments.append(
            {
                "name": name,
                "start": round(started_uptime, 3),
                "end": round(ended_uptime, 3),
                "wall_seconds": round(ended_wall - started_wall, 3),
            }
        )
        print(
            f"=== Scenario done: {name}, {segments[-1]['wall_seconds']:.1f}s wall, "
            f"uptime {started_uptime:.1f}..{ended_uptime:.1f}s ==="
        )


def checkpoint(pid: int, base_url: str, rows, label: str):
    count = vacancy_count(base_url)
    jcmd(pid, "GC.run")
    time.sleep(1.0)
    heap_mb = heap_used_mb(pid)
    uptime = vm_uptime(pid)
    row = {
        "checkpoint": label,
        "uptime_seconds": round(uptime, 3),
        "vacancies": count,
        "heap_used_mb": round(heap_mb, 2),
    }
    rows.append(row)

    with open(DIAG / "heap-info.log", "a", encoding="utf-8") as output:
        output.write(
            f"\n===== {label} | uptime={uptime:.3f}s | vacancies={count} =====\n"
        )
        output.write(jcmd(pid, "GC.heap_info"))

    print(
        f"Checkpoint {label}: vacancies={count}, live heap={heap_mb:.1f} MB"
    )


def run_parse_batch(args: argparse.Namespace, offset: int, count: int):
    output = DIAG / f"parse-batch-{offset + count}.json"
    command = [
        sys.executable,
        str(PARSE_CLIENT),
        "--base-url",
        args.base_url,
        "--stub-url",
        f"http://localhost:{args.stub_port}",
        "--count",
        str(count),
        "--offset",
        str(offset),
        "--concurrency",
        str(args.parse_concurrency),
        "--prefix",
        "step4",
        "--output",
        str(output),
    ]
    completed = subprocess.run(
        command,
        cwd=ROOT,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=900,
    )

    if completed.returncode != 0:
        raise RuntimeError(
            f"Parse batch failed ({completed.returncode}):\n"
            + completed.stdout[-2000:]
            + completed.stderr[-2000:]
        )

    return json.loads(output.read_text(encoding="utf-8"))


_last_jmeter = {}


def run_jmeter(args: argparse.Namespace, plan: Path, jtl: Path, log: Path, properties):
    print(f"Running JMeter plan {plan.name}...")
    jtl.parent.mkdir(parents=True, exist_ok=True)

    if jtl.exists():
        jtl.unlink()

    command = [
        "cmd",
        "/c",
        str(JMETER),
        "-n",
        "-t",
        str(plan),
        "-l",
        str(jtl),
        "-j",
        str(log),
        f"-Jhost=localhost",
        f"-Jport={args.app_port}",
    ]

    for key, value in properties.items():
        command.append(f"-J{key}={value}")

    completed = subprocess.run(
        command,
        cwd=ROOT,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=max(120, int(properties.get("duration", 60)) + 120),
    )

    if completed.returncode != 0:
        raise RuntimeError(
            f"JMeter failed ({completed.returncode}):\n"
            + completed.stdout[-3000:]
            + completed.stderr[-3000:]
        )

    summary = parse_jtl(jtl)
    _last_jmeter["summary"] = summary
    print(
        f"JMeter: {summary['samples']} samples, {summary['errors']} errors, "
        f"{summary['throughput']} req/s"
    )
    return summary


def last_jmeter_summary(name: str):
    summary = dict(_last_jmeter.get("summary", {}))
    summary["name"] = name
    summary["kind"] = "jmeter"
    return summary


def parse_jtl(path: Path):
    with open(path, "r", encoding="utf-8-sig", newline="") as csv_file:
        rows = list(csv.DictReader(csv_file))

    if not rows:
        return {
            "label": "",
            "samples": 0,
            "errors": 0,
            "error_pct": 0,
            "avg_ms": 0,
            "p50_ms": 0,
            "p95_ms": 0,
            "p99_ms": 0,
            "max_ms": 0,
            "throughput": 0,
        }

    latencies = [float(row["elapsed"]) for row in rows]
    errors = sum(1 for row in rows if row.get("success", "true").lower() != "true")
    first = min(float(row["timeStamp"]) for row in rows)
    last = max(float(row["timeStamp"]) + float(row["elapsed"]) for row in rows)
    duration = max((last - first) / 1000.0, 0.001)

    return {
        "label": rows[0].get("label", ""),
        "samples": len(rows),
        "errors": errors,
        "error_pct": round(100.0 * errors / len(rows), 2),
        "avg_ms": round(statistics.fmean(latencies), 2),
        "p50_ms": round(percentile(latencies, 50), 2),
        "p95_ms": round(percentile(latencies, 95), 2),
        "p99_ms": round(percentile(latencies, 99), 2),
        "max_ms": round(max(latencies), 2),
        "throughput": round(len(rows) / duration, 2),
    }


def start_jfr(pid: int, name: str, path: Path):
    if path.exists():
        path.unlink()

    result = run_command(
        [
            "jcmd",
            str(pid),
            "JFR.start",
            f"name={name}",
            "settings=profile",
            f"filename={path.as_posix()}",
        ],
        timeout=60,
    )

    if result.returncode != 0:
        raise RuntimeError(f"JFR.start failed: {result.stdout}{result.stderr}")

    time.sleep(1)


def stop_jfr(pid: int, name: str):
    result = run_command(
        ["jcmd", str(pid), "JFR.stop", f"name={name}"],
        timeout=120,
    )

    if result.returncode != 0:
        print(f"JFR.stop warning: {result.stdout}{result.stderr}")

    time.sleep(1)


def capture_prometheus(base_url: str):
    url = base_url.rstrip("/") + "/actuator/prometheus"

    try:
        with request.urlopen(url, timeout=30) as response:
            text = response.read().decode("utf-8", "replace")
    except Exception as exception:  # noqa: BLE001 - diagnostic evidence is best effort
        print(f"Prometheus scrape failed: {exception}")
        return

    (DIAG / "prometheus-final.txt").write_text(text, encoding="utf-8")
    prefixes = (
        "vacancy_",
        "http_server_requests_seconds_count",
        "jvm_gc_pause_seconds_count",
        "jvm_memory_used_bytes",
        "process_uptime_seconds",
    )
    selected = []

    for line in text.splitlines():
        if not line.strip() or line.startswith("#"):
            continue

        name = line.split("{", 1)[0].split(" ", 1)[0]
        if name.startswith(prefixes):
            selected.append(line)

    (DOCS / "prometheus-metrics.txt").write_text(
        "\n".join(selected) + "\n",
        encoding="utf-8",
    )
    print(f"Prometheus metrics captured: {len(selected)} series")


def capture_heap_artifacts(pid: int):
    heap_dump = DIAG / "heapdump.hprof"
    print("Capturing heap dump and class histogram...")

    result = run_command(
        ["jcmd", str(pid), "GC.heap_dump", str(heap_dump)],
        timeout=300,
    )
    if result.returncode != 0:
        raise RuntimeError(f"Heap dump failed: {result.stdout}{result.stderr}")

    histogram = jcmd(pid, "GC.class_histogram")
    (DIAG / "class-histogram.txt").write_text(histogram, encoding="utf-8")
    (DIAG / "heap-info-final.txt").write_text(jcmd(pid, "GC.heap_info"), encoding="utf-8")


def run_doc_generator(name: str, command):
    print(f"Generating {name}...")
    completed = run_command(command, timeout=600)

    if completed.returncode != 0:
        raise RuntimeError(
            f"Failed to generate {name} ({completed.returncode}):\n"
            + (completed.stdout or "")[-2000:]
            + (completed.stderr or "")[-2000:]
        )

    if completed.stdout and completed.stdout.strip():
        print(completed.stdout.strip().replace("\n", " | "))


def copy_class_histogram():
    source = DIAG / "class-histogram.txt"
    if not source.exists():
        return

    lines = source.read_text(encoding="utf-8", errors="replace").splitlines()
    selected = lines[:35]
    text = "\n".join(selected)
    text += (
        "\n\nПримечание: снимок jcmd GC.class_histogram после нагрузочных сценариев "
        "Шага 4 (parse-burst + parse-load, heap 256 MB, оптимизированная сборка).\n"
    )
    (DOCS / "class-histogram-summary.txt").write_text(text, encoding="utf-8")


def write_metadata(pid: int, args: argparse.Namespace):
    java_version = run_command(["java", "-version"], timeout=30)
    vm_version = run_command(["jcmd", str(pid), "VM.version"], timeout=30)
    heap_config = run_command(["jcmd", str(pid), "GC.heap_info"], timeout=30)
    lines = [
        "Step 4 performance verification run (same scenarios as Step 3)",
        f"date: {datetime.now().isoformat(timespec='seconds')}",
        f"root: {ROOT}",
        f"java: {(java_version.stdout + java_version.stderr).strip().splitlines()[0]}",
        f"heap: -Xms{args.heap} -Xmx{args.heap}, G1 GC",
        f"app pid: {pid}",
        f"scenarios: idle {args.idle_seconds}s, parse-burst {args.parse_batches}x{args.batch_size}, "
        f"read {args.read_duration}s/{args.read_threads} threads, "
        f"parse-load {args.parse_load_duration}s/{args.parse_load_threads} threads, "
        f"read-after {args.read_after_duration}s",
        "",
        "VM.version:",
        vm_version.stdout.strip(),
        "",
        "GC.heap_info at start:",
        heap_config.stdout.strip(),
        "",
    ]
    (DIAG / "run-metadata.txt").write_text("\n".join(lines), encoding="utf-8")
    (DOCS / "run-metadata.txt").write_text("\n".join(lines), encoding="utf-8")


def write_segments(segments):
    path = DOCS / "scenario-timeline.csv"
    with open(path, "w", encoding="utf-8", newline="") as csv_file:
        writer = csv.DictWriter(
            csv_file, fieldnames=["name", "start", "end", "wall_seconds"]
        )
        writer.writeheader()
        writer.writerows(segments)

    with open(DIAG / "scenario-timeline.csv", "w", encoding="utf-8", newline="") as csv_file:
        writer = csv.DictWriter(
            csv_file, fieldnames=["name", "start", "end", "wall_seconds"]
        )
        writer.writeheader()
        writer.writerows(segments)


def write_checkpoints(checkpoints):
    if not checkpoints:
        return

    path = DOCS / "heap-growth.csv"
    with open(path, "w", encoding="utf-8", newline="") as csv_file:
        writer = csv.DictWriter(
            csv_file,
            fieldnames=["checkpoint", "uptime_seconds", "vacancies", "heap_used_mb"],
        )
        writer.writeheader()
        writer.writerows(checkpoints)


def write_load_summary(load_runs):
    lines = [
        "# Нагрузочные сценарии Шага 4",
        "",
        "| Сценарий | Samples | Errors | Avg, ms | p95, ms | p99, ms | Throughput, req/s |",
        "|----------|--------:|-------:|--------:|--------:|--------:|------------------:|",
    ]

    for run in load_runs:
        lines.append(
            f"| {run.get('name', '')} | {run.get('samples', 0)} | {run.get('errors', 0)} | "
            f"{run.get('avg_ms', 0)} | {run.get('p95_ms', 0)} | {run.get('p99_ms', 0)} | "
            f"{run.get('throughput', 0)} |"
        )

    lines += [
        "",
        "Сценарий `parse-burst` состоит из последовательных батчей; в таблице "
        "каждый батч показан отдельной строкой, поэтому throughput отражает "
        "скорость одного батча, а не суммарную скорость серии.",
        "",
    ]
    (DOCS / "load-summary.md").write_text("\n".join(lines), encoding="utf-8")


def write_heap_growth(checkpoints):
    if not checkpoints:
        return

    baseline = checkpoints[0]
    lines = [
        "# Рост live heap после разбора",
        "",
        "Перед каждым измерением выполнялся `jcmd GC.run`, поэтому значения — "
        "это live set после Full GC, а не текущий занятый heap.",
        "",
        "| Чекпоинт | Uptime, с | Вакансий | Live heap, МБ | Δ heap, МБ | Δ вакансий | Байт на вакансию |",
        "|----------|----------:|---------:|--------------:|-----------:|-----------:|-----------------:|",
    ]

    for row in checkpoints:
        delta_heap = row["heap_used_mb"] - baseline["heap_used_mb"]
        delta_vacancies = row["vacancies"] - baseline["vacancies"]
        bytes_per_vacancy = (
            delta_heap * 1024 * 1024 / delta_vacancies if delta_vacancies > 0 else 0
        )
        lines.append(
            f"| {row['checkpoint']} | {row['uptime_seconds']} | {row['vacancies']} | "
            f"{row['heap_used_mb']} | {delta_heap:+.2f} | {delta_vacancies:+d} | "
            f"{bytes_per_vacancy:.0f} |"
        )

    lines += [
        "",
        "Байты на вакансию включают не только объект `Vacancy`, но и строки, "
        "индексы H2, persistence context и прочие структуры, выжившие после GC.",
        "",
    ]
    (DOCS / "heap-growth.md").write_text("\n".join(lines), encoding="utf-8")


def parse_gc_log(gc_log: Path, segments, heap: str):
    if not gc_log.exists():
        print("GC log not found, skipping GC analysis")
        return

    events = []

    for line in gc_log.read_text(encoding="utf-8", errors="replace").splitlines():
        if "Pause Young" not in line and "Pause Full" not in line:
            continue

        uptime_match = GC_UPTIME.search(line)
        pause_match = GC_PAUSE.search(line)
        heap_match = GC_HEAP.search(line)
        duration_match = GC_DURATION.search(line)

        if not (uptime_match and pause_match and heap_match and duration_match):
            continue

        uptime = to_float(uptime_match.group(1))
        pause_type = pause_match.group(1)
        causes = pause_match.group("causes").strip()
        before = int(heap_match.group(1))
        after = int(heap_match.group(2))
        capacity = int(heap_match.group(3))
        pause_ms = to_float(duration_match.group(1))
        segment = "outside"

        for item in segments:
            if item["start"] <= uptime < item["end"]:
                segment = item["name"]
                break

        events.append(
            {
                "uptime_seconds": round(uptime, 3),
                "gc_id": int(GC_ID.search(line).group(1)) if GC_ID.search(line) else 0,
                "type": pause_type,
                "causes": causes,
                "heap_before_mb": before,
                "heap_after_mb": after,
                "heap_capacity_mb": capacity,
                "pause_ms": round(pause_ms, 2),
                "reclaimed_mb": max(0, before - after),
                "diagnostic": is_diagnostic(causes),
                "segment": segment,
            }
        )

    events_path = DOCS / "gc-events.csv"
    with open(events_path, "w", encoding="utf-8", newline="") as csv_file:
        writer = csv.DictWriter(csv_file, fieldnames=list(events[0].keys()) if events else [])
        if events:
            writer.writeheader()
            writer.writerows(events)

    lines = [
        "# Частота и паузы GC",
        "",
        f"Источник: `diagnostics/step4/gc.log` (G1, `-Xms{heap} -Xmx{heap}`). "
        "Сценарии выделены по uptime JVM. `GC.run` в чекпоинтах порождает "
        "диагностические Full GC — они не входят в колонки `Full` и `Все паузы` "
        "и показаны отдельной таблицей.",
        "",
        "| Сценарий | Длит., с | Young GC | Young GC/мин | Young avg, мс | Young p95, мс | Young max, мс | Сумма Young, мс | Full (реальные) | Full avg, мс | Сумма Full, мс | Все паузы, с | Доля пауз, % | Освобождено Young, ГБ | Live после Young avg, МБ | Live max, МБ |",
        "|----------|---------:|---------:|-------------:|--------------:|--------------:|--------------:|----------------:|----------------:|-------------:|--------------:|--------------:|-------------:|----------------------:|-----------------------:|-------------:|",
    ]

    for item in segments:
        item_events = [event for event in events if event["segment"] == item["name"]]
        lines.append(format_gc_row(item, item_events))

    lines += [
        "",
        "## Диагностические Full GC",
        "",
        "| Сценарий | Количество |",
        "|----------|-----------:|",
    ]

    diagnostic_rows = []
    for item in segments:
        count = sum(
            1
            for event in events
            if event["segment"] == item["name"]
            and event["type"] == "Full"
            and event["diagnostic"]
        )
        diagnostic_rows.append((item["name"], count))

    for name, count in diagnostic_rows:
        lines.append(f"| {name} | {count} |")

    outside_diagnostics = sum(
        1
        for event in events
        if event["segment"] == "outside"
        and event["type"] == "Full"
        and event["diagnostic"]
    )
    if outside_diagnostics:
        lines.append(
            f"| вне сценариев (baseline и межсценарные чекпоинты) "
            f"| {outside_diagnostics} |"
        )

    lines += [
        "",
        "## Full GC причины",
        "",
        "| Причина | Количество |",
        "|---------|-----------:|",
    ]

    cause_counts = {}
    for event in events:
        if event["type"] == "Full" and not event["diagnostic"]:
            cause_counts[event["causes"] or "(без причины)"] = (
                cause_counts.get(event["causes"] or "(без причины)", 0) + 1
            )

    if cause_counts:
        for cause, count in sorted(cause_counts.items(), key=lambda pair: -pair[1]):
            lines.append(f"| {cause} | {count} |")
    else:
        lines.append("| — | 0 |")

    lines += [
        "",
        "## Как читать",
        "",
        "- `Young GC/мин` — частота young-сборок внутри сценария; именно она "
        "показывает темп аллокаций.",
        "- `Сумма Young` и `Сумма Full` — время пауз соответствующего типа. "
        "`Все паузы` — их сумма, `Доля пауз` — эта сумма к длительности сценария.",
        "- `Освобождено Young` — сумма `heap before - heap after` по young GC; "
        "это нижняя оценка объёма мусора, потому что выжившие объекты не "
        "считаются освобождёнными.",
        "- `Live после Young avg` — средний heap после young GC; рост от сценария "
        "к сценарию показывает накопление данных в H2 и кэшах. Прочерк — "
        "в сценарии не было young GC; live set для таких точек измерен "
        "чекпоинтами и приведён в `heap-growth.md`.",
        "- `Full (реальные)` — не диагностические Full GC: heap упирается в лимит "
        "`-Xmx` при высоком темпе аллокаций или удержании большого числа объектов. "
        "Их количество и доля пауз — главный индикатор деградации.",
        "- Диагностические Full GC вызваны `jcmd GC.run` перед снятием live set, "
        "а не нагрузкой.",
        "",
    ]
    (DOCS / "gc-summary.md").write_text("\n".join(lines), encoding="utf-8")


def format_gc_row(item, item_events):
    duration = max(item["end"] - item["start"], 0.001)
    young = [event for event in item_events if event["type"] == "Young"]
    full = [event for event in item_events if event["type"] == "Full"]
    other_full = [event for event in full if not event["diagnostic"]]
    young_pauses = [event["pause_ms"] for event in young]
    other_full_pauses = [event["pause_ms"] for event in other_full]
    young_after = [event["heap_after_mb"] for event in young]
    reclaimed = sum(event["reclaimed_mb"] for event in young)
    young_sum = sum(young_pauses)
    full_sum = sum(other_full_pauses)
    all_pause_sum = young_sum + full_sum
    live_average = f"{average(young_after):.1f}" if young_after else "—"
    live_max = f"{max_or_zero(young_after):.1f}" if young_after else "—"

    return (
        f"| {item['name']} | {duration:.1f} | {len(young)} | "
        f"{len(young) / duration * 60:.1f} | {average(young_pauses):.2f} | "
        f"{percentile(young_pauses, 95):.2f} | {max_or_zero(young_pauses):.2f} | "
        f"{young_sum:.1f} | {len(other_full)} | {average(other_full_pauses):.2f} | "
        f"{full_sum:.1f} | {all_pause_sum / 1000:.2f} | "
        f"{all_pause_sum / (duration * 1000) * 100:.2f} | "
        f"{reclaimed / 1024:.1f} | {live_average} | {live_max} |"
    )


def analyze_all_jfr(no_jfr: bool):
    if no_jfr:
        return

    for jfr_path in sorted(DIAG.glob("jfr-*.jfr")):
        name = jfr_path.stem.removeprefix("jfr-")
        print(f"Analyzing JFR {jfr_path.name}...")
        analyze_jfr(jfr_path, name)


def analyze_jfr(jfr_path: Path, name: str):
    views = [
        ("SUMMARY", ["summary"]),
        ("GC", ["view", "--width", "220", "gc"]),
        ("GC PAUSES", ["view", "--width", "220", "gc-pauses"]),
        ("ALLOCATION BY CLASS", ["view", "--width", "220", "allocation-by-class"]),
        ("ALLOCATION BY SITE", ["view", "--width", "240", "allocation-by-site"]),
        ("ALLOCATION BY THREAD", ["view", "--width", "220", "allocation-by-thread"]),
        ("MEMORY LEAKS BY CLASS", ["view", "--width", "220", "memory-leaks-by-class"]),
        ("MEMORY LEAKS BY SITE", ["view", "--width", "240", "memory-leaks-by-site"]),
        ("HOT METHODS", ["view", "--width", "220", "hot-methods"]),
        ("CPU LOAD", ["view", "--width", "160", "cpu-load"]),
        ("CONTENTION BY SITE", ["view", "--width", "220", "contention-by-site"]),
        ("THREAD ALLOCATION", ["view", "--width", "220", "thread-allocation"]),
    ]
    output_path = DOCS / f"jfr-{name}-analysis.txt"

    with open(output_path, "w", encoding="utf-8") as output:
        output.write(f"JFR: {jfr_path.name}\n")
        output.write(f"Scenario: {name}\n")

        for title, arguments in views:
            output.write(f"\n===== {title} =====\n\n")
            command = ["jfr", *arguments, str(jfr_path)]
            completed = run_command(command, timeout=240)
            text = (completed.stdout or "") + (completed.stderr or "")
            output.write(text)
            if completed.returncode != 0:
                output.write(f"\n[command exit code {completed.returncode}]\n")

        output.write("\n===== ALLOCATION SAMPLES BY COUNT =====\n\n")
        output.write(allocation_sample_counts(jfr_path))


def allocation_sample_counts(jfr_path: Path) -> str:
    """Count allocation samples per class.

    ``jfr view allocation-by-class`` weights every sample by an estimated
    number of bytes; a handful of samples can therefore dominate the output.
    The raw event count is a more robust view of how often a class is
    allocated and complements the weighted view.
    """

    command = [
        "jfr",
        "print",
        "--json",
        "--events",
        "jdk.ObjectAllocationSample",
        "--stack-depth",
        "0",
        str(jfr_path),
    ]
    completed = run_command(command, timeout=240)

    if completed.returncode != 0:
        return (completed.stdout or "") + (completed.stderr or "")

    try:
        document = json.loads(completed.stdout.lstrip("\ufeff"))
        events = document.get("recording", {}).get("events", [])
    except (TypeError, ValueError) as exception:
        return f"failed to parse allocation samples: {exception}\n"

    counts = {}
    for event in events:
        values = event.get("values") or {}
        object_class = values.get("objectClass") or {}
        name = object_class.get("name") if isinstance(object_class, dict) else None
        if name:
            counts[name] = counts.get(name, 0) + 1

    total = sum(counts.values())
    lines = [f"samples: {total}", ""]
    if not total:
        lines.append("no allocation samples")
        return "\n".join(lines) + "\n"

    lines.append("Object Type                                                  Samples   Share")
    lines.append("-" * 80)
    for name, count in sorted(counts.items(), key=lambda pair: -pair[1])[:20]:
        lines.append(f"{name:60s} {count:8d} {100.0 * count / total:6.2f}%")

    return "\n".join(lines) + "\n"


def is_diagnostic(causes: str) -> bool:
    text = causes.lower()
    return (
        "system.gc" in text
        or "diagnostic command" in text
        or "heap inspection" in text
        or "heap dump" in text
        or "gc.run" in text
    )


def jcmd(pid: int, *arguments) -> str:
    result = run_command(["jcmd", str(pid), *arguments], timeout=300)
    if result.returncode != 0:
        raise RuntimeError(
            f"jcmd {' '.join(arguments)} failed: {result.stdout}{result.stderr}"
        )
    return result.stdout


def vm_uptime(pid: int) -> float:
    output = jcmd(pid, "VM.uptime")
    match = re.search(r"(\d+(?:[.,]\d+)?)\s*s", output)
    if not match:
        raise RuntimeError(f"Could not parse VM.uptime: {output}")
    return to_float(match.group(1))


def heap_used_mb(pid: int) -> float:
    output = jcmd(pid, "GC.heap_info")
    match = re.search(r"garbage-first heap.*?used\s+(\d+)K", output, re.S)
    if not match:
        match = re.search(r"used\s+(\d+)K", output)
    if not match:
        raise RuntimeError(f"Could not parse GC.heap_info: {output}")
    return int(match.group(1)) / 1024.0


def vacancy_count(base_url: str) -> int:
    data = http_json(base_url.rstrip("/") + "/answer?page=0&size=1", timeout=30)
    return int(data.get("totalElements", 0))


def http_json(url: str, timeout: float):
    with request.urlopen(url, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def run_command(command, timeout=None):
    return subprocess.run(
        command,
        cwd=ROOT,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
    )


def port_open(host: str, port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as client:
        client.settimeout(0.5)
        return client.connect_ex((host, port)) == 0


def creation_flags():
    return getattr(subprocess, "CREATE_NO_WINDOW", 0)


def to_float(value: str) -> float:
    return float(value.replace(",", "."))


def average(values) -> float:
    values = list(values)
    return statistics.fmean(values) if values else 0.0


def max_or_zero(values) -> float:
    values = list(values)
    return float(max(values)) if values else 0.0


def percentile(values, percent) -> float:
    values = list(values)
    if not values:
        return 0.0
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, int(math.ceil(percent / 100.0 * len(ordered))) - 1))
    return float(ordered[index])


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("Interrupted")
        sys.exit(130)
