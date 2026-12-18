#!/usr/bin/env python3
"""Draw an SVG timeline of heap usage and Step 4 scenarios.

The chart uses only the standard library.  Raw jstat samples stay in
``diagnostics/step4``; the rendered SVG is committed to ``docs/step4`` so the
report stays reproducible without any plotting dependencies.
"""

from __future__ import annotations

import csv
import math
import sys
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parents[1]
JSTAT = ROOT / "diagnostics" / "step4" / "jstat-gc.log"
TIMELINE = ROOT / "docs" / "step4" / "scenario-timeline.csv"
CHECKPOINTS = ROOT / "docs" / "step4" / "heap-growth.csv"
OUTPUT = ROOT / "docs" / "step4" / "memory-timeline.svg"

WIDTH = 1200
HEIGHT = 520
MARGIN_LEFT = 72
MARGIN_RIGHT = 32
MARGIN_TOP = 56
MARGIN_BOTTOM = 92

COLORS = {
    "idle": "#e8eaed",
    "parse-burst": "#ffe0b2",
    "read-before-growth": "#bbdefb",
    "parse-load": "#ffccbc",
    "read-after-growth": "#d1c4e9",
    "outside": "#f5f5f5",
}


def load_jstat(path: Path) -> list[tuple[float, float]]:
    if not path.exists():
        raise SystemExit(f"jstat log not found: {path}")

    samples: list[tuple[float, float]] = []
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()

    for line in lines[1:]:
        parts = line.split()
        if len(parts) < 10:
            continue
        try:
            timestamp = float(parts[0].replace(",", "."))
            survivor = float(parts[3].replace(",", "."))
            survivor2 = float(parts[4].replace(",", "."))
            eden = float(parts[6].replace(",", "."))
            old = float(parts[8].replace(",", "."))
        except ValueError:
            continue
        samples.append((timestamp, (survivor + survivor2 + eden + old) / 1024.0))

    if not samples:
        raise SystemExit(f"no jstat samples parsed from {path}")
    return samples


def load_timeline(path: Path) -> list[dict[str, str]]:
    if not path.exists():
        return []
    with open(path, encoding="utf-8", newline="") as csv_file:
        return list(csv.DictReader(csv_file))


def load_checkpoints(path: Path) -> list[dict[str, str]]:
    if not path.exists():
        return []
    with open(path, encoding="utf-8", newline="") as csv_file:
        return list(csv.DictReader(csv_file))


def nice_ceiling(value: float) -> float:
    if value <= 0:
        return 32.0
    for step in (16, 32, 64, 96, 128, 192, 256, 384, 512):
        if value <= step:
            return float(step)
    return float(math.ceil(value / 128.0) * 128)


def build_svg(samples, scenarios, checkpoints) -> str:
    max_time = max(samples[-1][0], max((float(item["end"]) for item in scenarios), default=0))
    max_time = math.ceil(max_time / 15.0) * 15.0
    max_heap = max([heap for _, heap in samples] + [
        float(item["heap_used_mb"]) for item in checkpoints
    ])
    max_heap = nice_ceiling(max_heap)
    max_heap = max(max_heap, 64.0)

    plot_width = WIDTH - MARGIN_LEFT - MARGIN_RIGHT
    plot_height = HEIGHT - MARGIN_TOP - MARGIN_BOTTOM

    def x(value: float) -> float:
        return MARGIN_LEFT + plot_width * value / max_time

    def y(value: float) -> float:
        return MARGIN_TOP + plot_height * (1.0 - value / max_heap)

    parts = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH}" height="{HEIGHT}" '
        f'viewBox="0 0 {WIDTH} {HEIGHT}" role="img" '
        'aria-label="Heap usage timeline for the vacancy parser, Step 4">',
        '<rect width="100%" height="100%" fill="#ffffff"/>',
        '<style>text { font-family: "Segoe UI", Arial, sans-serif; fill: #263238; }'
        '.small { font-size: 11px; fill: #546e7a; }'
        '.label { font-size: 12px; font-weight: 600; }'
        '.axis { stroke: #90a4ae; stroke-width: 1; }'
        '.grid { stroke: #e0e0e0; stroke-width: 1; }</style>',
        f'<text x="{MARGIN_LEFT}" y="26" font-size="17" font-weight="600">'
        'Heap и сценарии Шага 4 (G1, -Xms256m -Xmx256m, оптимизированная сборка)</text>',
        f'<text x="{MARGIN_LEFT}" y="44" class="small">'
        'синяя линия — used heap по jstat (1 с); красные точки — live set после jcmd GC.run</text>',
    ]

    # Scenario bands.
    for index, item in enumerate(scenarios):
        start = float(item["start"])
        end = float(item["end"])
        color = COLORS.get(item["name"], "#eeeeee")
        parts.append(
            f'<rect x="{x(start):.1f}" y="{y(max_heap):.1f}" '
            f'width="{max(x(end) - x(start), 1):.1f}" height="{plot_height:.1f}" '
            f'fill="{color}" opacity="0.85"/>'
        )
        parts.append(
            f'<line x1="{x(start):.1f}" y1="{y(max_heap):.1f}" '
            f'x2="{x(start):.1f}" y2="{y(0):.1f}" stroke="#b0bec5" '
            'stroke-width="1" stroke-dasharray="4 3"/>'
        )

    # Horizontal grid and heap labels.
    tick_step = 32.0 if max_heap <= 384 else 64.0
    tick = 0.0
    while tick <= max_heap + 0.01:
        parts.append(
            f'<line x1="{MARGIN_LEFT}" y1="{y(tick):.1f}" x2="{WIDTH - MARGIN_RIGHT}" '
            f'y2="{y(tick):.1f}" class="grid"/>'
        )
        parts.append(
            f'<text x="{MARGIN_LEFT - 10}" y="{y(tick) + 4:.1f}" text-anchor="end" '
            f'class="small">{tick:.0f}</text>'
        )
        tick += tick_step

    # Vertical time grid.
    time_step = 30.0
    moment = 0.0
    while moment <= max_time + 0.01:
        parts.append(
            f'<line x1="{x(moment):.1f}" y1="{y(max_heap):.1f}" '
            f'x2="{x(moment):.1f}" y2="{y(0):.1f}" class="grid"/>'
        )
        parts.append(
            f'<text x="{x(moment):.1f}" y="{y(0) + 18:.1f}" text-anchor="middle" '
            f'class="small">{moment:.0f}</text>'
        )
        moment += time_step

    # Axes.
    parts.append(
        f'<line x1="{MARGIN_LEFT}" y1="{y(0):.1f}" x2="{WIDTH - MARGIN_RIGHT}" '
        f'y2="{y(0):.1f}" class="axis"/>'
    )
    parts.append(
        f'<line x1="{MARGIN_LEFT}" y1="{y(max_heap):.1f}" x2="{MARGIN_LEFT}" '
        f'y2="{y(0):.1f}" class="axis"/>'
    )
    parts.append(
        f'<text x="{MARGIN_LEFT - 52}" y="{MARGIN_TOP + plot_height / 2:.0f}" '
        'transform="rotate(-90 ' + f'{MARGIN_LEFT - 52} {MARGIN_TOP + plot_height / 2:.0f}' + ')" '
        'text-anchor="middle" class="small">used heap, МБ</text>'
    )
    parts.append(
        f'<text x="{MARGIN_LEFT + plot_width / 2:.0f}" y="{HEIGHT - 24}" '
        'text-anchor="middle" class="small">uptime JVM, с</text>'
    )

    # Heap line.
    points = " ".join(f"{x(ts):.1f},{y(heap):.1f}" for ts, heap in samples)
    parts.append(
        f'<polyline points="{points}" fill="none" stroke="#1565c0" '
        'stroke-width="2" stroke-linejoin="round"/>'
    )

    # Live-set checkpoints.
    for item in checkpoints:
        uptime = float(item["uptime_seconds"])
        heap = float(item["heap_used_mb"])
        vacancies = item["vacancies"]
        parts.append(
            f'<circle cx="{x(uptime):.1f}" cy="{y(heap):.1f}" r="4.5" '
            'fill="#d32f2f" stroke="#ffffff" stroke-width="1.5">'
            f'<title>{escape(item["checkpoint"])}: {heap:.1f} МБ, вакансий {vacancies}</title>'
            '</circle>'
        )

    # Legend.
    legend_y = HEIGHT - 58
    legend_x = MARGIN_LEFT
    for item in scenarios:
        name = item["name"]
        color = COLORS.get(name, "#eeeeee")
        parts.append(
            f'<rect x="{legend_x}" y="{legend_y - 10}" width="12" height="12" '
            f'fill="{color}" stroke="#b0bec5"/>'
        )
        parts.append(
            f'<text x="{legend_x + 18}" y="{legend_y}" class="small">{escape(name)}</text>'
        )
        legend_x += 170

    parts.append("</svg>")
    return "\n".join(parts)


def main() -> int:
    samples = load_jstat(JSTAT)
    scenarios = load_timeline(TIMELINE)
    checkpoints = load_checkpoints(CHECKPOINTS)
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(build_svg(samples, scenarios, checkpoints), encoding="utf-8")
    print(f"Saved {OUTPUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
