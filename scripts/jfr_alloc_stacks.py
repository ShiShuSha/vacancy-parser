#!/usr/bin/env python3
"""Aggregate JFR allocation samples by class and by allocation stack.

``jfr view allocation-by-class`` reports *sample weights*, which JFR derives
from TLAB sizes.  One unlucky object can therefore be credited with tens of
megabytes and dominate the percentage while being almost invisible by sample
count.  For Step 3 we report both views and use sample counts for conclusions.

The script runs ``jfr print`` itself, so it does not depend on a particular
PowerShell output encoding.  Raw JFR files stay in ``diagnostics/``; the
Markdown summary is written to ``docs/step3/``.
"""

from __future__ import annotations

import argparse
import collections
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_OUTPUT = ROOT / "docs" / "step3" / "jfr-alloc-stacks.md"

SCENARIOS = [
    ("parse-burst", "jfr-parse-burst.jfr"),
    ("parse-load", "jfr-parse-load.jfr"),
    ("read-before-growth", "jfr-read-before-growth.jfr"),
    ("read-after-growth", "jfr-read-after-growth.jfr"),
]

BYTE_CLASSES = {"[B", "byte[]"}


def run_jfr(path: Path) -> dict:
    command = [
        "jfr",
        "print",
        "--json",
        "--events",
        "jdk.ObjectAllocationSample",
        "--stack-depth",
        "1",
        str(path),
    ]
    result = subprocess.run(command, check=True, capture_output=True)
    return json.loads(result.stdout.decode("utf-8", "replace"))


def class_name(event: dict) -> str:
    return event["values"]["objectClass"]["name"].replace("/", ".")


def top_frame(event: dict) -> str:
    stack_trace = event["values"].get("stackTrace") or {}
    frames = stack_trace.get("frames") or []
    if not frames:
        return "(без стека)"
    method = frames[0]["method"]
    type_name = method["type"]["name"].replace("/", ".")
    line = frames[0].get("lineNumber")
    suffix = f":{line}" if line else ""
    return f"{type_name}.{method['name']}{suffix}"


def share(value: float, total: float) -> str:
    return f"{value / total * 100:.2f}%" if total else "—"


def format_gb(value: float) -> str:
    return f"{value / 1024 / 1024 / 1024:.2f}"


def render_scenario(name: str, path: Path) -> list[str]:
    data = run_jfr(path)
    events = data["recording"]["events"]

    class_counts = collections.Counter()
    class_weights = collections.Counter()
    byte_stacks = collections.Counter()
    byte_stack_weights = collections.Counter()
    total_weight = 0.0

    for event in events:
        values = event["values"]
        object_class = class_name(event)
        weight = float(values.get("weight", 0))
        class_counts[object_class] += 1
        class_weights[object_class] += weight
        total_weight += weight
        if object_class in BYTE_CLASSES:
            frame = top_frame(event)
            byte_stacks[frame] += 1
            byte_stack_weights[frame] += weight

    lines = [
        f"## {name}",
        "",
        f"JFR: `{path.name}`, событий `jdk.ObjectAllocationSample`: "
        f"**{len(events)}**, сумма весов сэмплов: "
        f"**{format_gb(total_weight)} ГБ**. Это не объём аллокаций: JFR "
        "приписывает сэмплу вес TLAB, поэтому сумма весов и доли по весу "
        "могут быть завышены в десятки раз. Для объёма используйте GC-лог, "
        "для структуры — количество сэмплов.",
        "",
        "### Классы: выборка и вес",
        "",
        "| Класс | Сэмплов | Доля сэмплов | Доля веса |",
        "|---|---:|---:|---:|",
    ]

    for object_class, count in class_counts.most_common(10):
        lines.append(
            f"| `{object_class}` | {count} | {share(count, len(events))} | "
            f"{share(class_weights[object_class], total_weight)} |"
        )

    bytes_total = sum(byte_stacks.values())
    if bytes_total:
        lines += [
            "",
            f"### Где аллоцируется `byte[]` ({bytes_total} сэмплов)",
            "",
            "| Стек (верхний кадр) | Сэмплов | Доля `byte[]` |",
            "|---|---:|---:|",
        ]
        for frame, count in byte_stacks.most_common(10):
            lines.append(
                f"| `{frame}` | {count} | {share(count, bytes_total)} |"
            )

    lines.append("")
    return lines


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--jfr-dir", type=Path, default=ROOT / "diagnostics" / "step3")
    parser.add_argument("--step-label", default="Шага 3")
    args = parser.parse_args()

    missing = [name for _, name in SCENARIOS if not (args.jfr_dir / name).exists()]
    if missing:
        print(f"JFR files not found: {', '.join(missing)}", file=sys.stderr)
        return 1

    lines = [
        "# JFR: аллокации по классам и стекам",
        "",
        "Источник — события `jdk.ObjectAllocationSample` из JFR-записей "
        f"{args.step_label}. "
        "Сэмплы считаются по количеству событий; вес — по полю `weight`, "
        "которое JFR оценивает через TLAB. Если редкий класс получает "
        "огромный вес, это обычно значит, что он попал на границу TLAB, "
        "а не что он действительно съел столько памяти.",
        "",
    ]

    for name, jfr_name in SCENARIOS:
        lines += render_scenario(name, args.jfr_dir / jfr_name)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Saved {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
