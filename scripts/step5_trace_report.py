#!/usr/bin/env python3
"""Экспорт трейсов Jaeger v2 и построение диаграмм выполнения запросов.

Скрипт работает в двух режимах:

1. Загрузка трейсов из Jaeger (OTLP HTTP API v3) и сохранение сырых ответов:
       python scripts/step5_trace_report.py --fetch \
           --trace parse-habr=<traceId> --trace answer-filter=<traceId> ...

2. Генерация сводной таблицы и SVG-диаграмм из уже сохранённых файлов
   docs/step5/traces/*.json (Jaeger для этого не нужен):
       python scripts/step5_trace_report.py

Скрипт использует только стандартную библиотеку Python 3.
"""

from __future__ import annotations

import argparse
import html
import json
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path


KIND_NAMES = {
    0: "UNSPECIFIED",
    1: "INTERNAL",
    2: "SERVER",
    3: "CLIENT",
    4: "PRODUCER",
    5: "CONSUMER",
}

KIND_COLORS = {
    "SERVER": "#2563eb",
    "INTERNAL": "#0d9488",
    "CLIENT": "#7c3aed",
    "PRODUCER": "#d97706",
    "CONSUMER": "#db2777",
    "UNSPECIFIED": "#64748b",
    "ERROR": "#dc2626",
}

TRACE_TITLES = {
    "parse-habr": "Синхронный разбор Habr Career (первый запрос)",
    "parse-habr-warm": "Синхронный разбор Habr Career (повторный запрос)",
    "parse-zarplata": "Синхронный разбор Zarplata.ru",
    "parse-async-zarplata": "Асинхронный разбор Zarplata.ru",
    "parse-error": "Ошибка разбора: неподдерживаемый сайт",
    "answer-filter": "Запрос /answer с фильтром по городу и сортировкой по зарплате",
    "answer-unfiltered": "Запрос /answer без фильтров",
    "scheduled-retry": "Фоновая задача планировщика retryFailedJobs",
    "scheduled-retry-error": "Повтор неудачной задачи планировщиком: ошибка в дочернем спане",
    "scheduled-cleanup": "Фоновая задача планировщика cleanupFinishedJobs",
}


@dataclass
class Span:
    trace_id: str
    span_id: str
    parent_id: str | None
    name: str
    kind: str
    service: str
    start_ns: int
    end_ns: int
    attributes: dict[str, str]
    status_code: int
    status_message: str
    children: list["Span"] = field(default_factory=list)
    depth: int = 0

    @property
    def duration_ms(self) -> float:
        return max(self.end_ns - self.start_ns, 0) / 1_000_000.0

    @property
    def is_error(self) -> bool:
        return self.status_code == 2

    @property
    def bar_color(self) -> str:
        if self.is_error:
            return KIND_COLORS["ERROR"]
        return KIND_COLORS.get(self.kind, KIND_COLORS["UNSPECIFIED"])

    def tag_summary(self, keys: list[str] | None = None) -> str:
        if not self.attributes:
            return ""
        if keys is None:
            items = list(self.attributes.items())
        else:
            items = [(key, self.attributes[key]) for key in keys if key in self.attributes]
        return ", ".join(f"{key}={shorten(str(value), 48)}" for key, value in items)


def shorten(value: str, limit: int) -> str:
    return value if len(value) <= limit else value[: limit - 1] + "…"


def stringify_value(value: object) -> str:
    if isinstance(value, dict):
        if "stringValue" in value:
            return str(value["stringValue"])
        if "intValue" in value:
            return str(value["intValue"])
        if "doubleValue" in value:
            return str(value["doubleValue"])
        if "boolValue" in value:
            return "true" if value["boolValue"] else "false"
        if "arrayValue" in value:
            values = value["arrayValue"].get("values", [])
            return "[" + ", ".join(stringify_value(item) for item in values) + "]"
        return json.dumps(value, ensure_ascii=False)
    return str(value)


def load_spans(path: Path) -> list[Span]:
    data = json.loads(path.read_text(encoding="utf-8"))
    spans: list[Span] = []

    for resource_spans in data.get("result", {}).get("resourceSpans", []):
        service = "unknown"
        for attribute in resource_spans.get("resource", {}).get("attributes", []):
            if attribute.get("key") == "service.name":
                service = stringify_value(attribute.get("value", {}))

        for scope_spans in resource_spans.get("scopeSpans", []):
            for raw in scope_spans.get("spans", []):
                attributes = {
                    attribute["key"]: stringify_value(attribute.get("value", {}))
                    for attribute in raw.get("attributes", []) or []
                }
                status = raw.get("status") or {}
                spans.append(
                    Span(
                        trace_id=raw.get("traceId", ""),
                        span_id=raw.get("spanId", ""),
                        parent_id=raw.get("parentSpanId") or None,
                        name=raw.get("name", "unknown"),
                        kind=KIND_NAMES.get(raw.get("kind", 0), str(raw.get("kind"))),
                        service=service,
                        start_ns=int(raw.get("startTimeUnixNano", 0)),
                        end_ns=int(raw.get("endTimeUnixNano", 0)),
                        attributes=attributes,
                        status_code=int(status.get("code", 0) or 0),
                        status_message=str(status.get("message", "") or ""),
                    )
                )

    spans.sort(key=lambda span: (span.start_ns, -span.end_ns, span.name))
    return spans


def build_tree(spans: list[Span]) -> list[Span]:
    # Функция вызывается несколько раз для одних и тех же объектов Span
    # (сводка, SVG, markdown), поэтому список детей нужно очищать.
    for span in spans:
        span.children = []
        span.depth = 0

    by_id = {span.span_id: span for span in spans}
    roots: list[Span] = []

    for span in spans:
        parent = by_id.get(span.parent_id) if span.parent_id else None
        if parent is None:
            roots.append(span)
        else:
            parent.children.append(span)

    def assign_depth(span: Span, depth: int) -> None:
        span.depth = depth
        span.children.sort(key=lambda child: (child.start_ns, child.name))
        for child in span.children:
            assign_depth(child, depth + 1)

    roots.sort(key=lambda span: (span.start_ns, span.name))
    for root in roots:
        assign_depth(root, 0)

    return roots


def walk_tree(roots: list[Span]) -> list[Span]:
    result: list[Span] = []

    def visit(span: Span) -> None:
        result.append(span)
        for child in span.children:
            visit(child)

    for root in roots:
        visit(root)
    return result


def trace_bounds(spans: list[Span]) -> tuple[int, int]:
    start = min(span.start_ns for span in spans)
    end = max(span.end_ns for span in spans)
    return start, end


def fetch_trace(jaeger_url: str, trace_id: str) -> dict:
    url = f"{jaeger_url.rstrip('/')}/api/v3/traces/{trace_id}"
    with urllib.request.urlopen(url, timeout=20) as response:
        return json.load(response)


def format_ms(value: float) -> str:
    if value >= 1000:
        return f"{value / 1000:.2f} с"
    if value >= 10:
        return f"{value:.1f} мс"
    return f"{value:.2f} мс"


def escape(value: object) -> str:
    return html.escape(str(value), quote=True)


def render_svg(name: str, spans: list[Span]) -> str:
    roots = build_tree(spans)
    ordered = walk_tree(roots)
    trace_start, trace_end = trace_bounds(spans)
    total_ms = max((trace_end - trace_start) / 1_000_000.0, 0.001)
    max_depth = max(span.depth for span in ordered)
    has_error = any(span.is_error for span in ordered)

    width = 1360
    left_width = 500
    right_padding = 150
    timeline_width = width - left_width - right_padding
    row_height = 46
    header_height = 92
    footer_height = 54
    height = header_height + row_height * len(ordered) + footer_height + 16

    title = TRACE_TITLES.get(name, name)
    trace_id = spans[0].trace_id if spans else ""
    subtitle = (
        f"traceId={trace_id} · {format_ms(total_ms)} · спанов: {len(ordered)} · "
        f"глубина: {max_depth + 1}"
    )

    parts: list[str] = [
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
        f'viewBox="0 0 {width} {height}" role="img" aria-label="{escape(title)}">',
        "<defs>",
        "<style>",
        "text { font-family: 'Segoe UI', Arial, sans-serif; }",
        ".title { font-size: 20px; font-weight: 600; fill: #0f172a; }",
        ".subtitle { font-size: 12px; fill: #64748b; }",
        ".span-name { font-size: 13px; font-weight: 600; fill: #0f172a; }",
        ".span-tags { font-size: 10.5px; fill: #64748b; }",
        ".span-meta { font-size: 11px; fill: #475569; }",
        ".axis { font-size: 11px; fill: #64748b; }",
        ".bar-label { font-size: 11px; font-weight: 600; fill: #334155; }",
        ".footer { font-size: 11px; fill: #64748b; }",
        "</style>",
        "</defs>",
        '<rect width="100%" height="100%" fill="#f8fafc"/>',
        f'<text x="24" y="34" class="title">{escape(title)}</text>',
        f'<text x="24" y="56" class="subtitle">{escape(subtitle)}</text>',
    ]

    # Легенда
    legend_x = width - 430
    legend_items = [("SERVER", "SERVER"), ("INTERNAL", "INTERNAL"), ("CLIENT", "CLIENT")]
    if has_error:
        legend_items.append(("ERROR", "ERROR"))
    for index, (kind, label) in enumerate(legend_items):
        x = legend_x + index * 102
        parts.append(
            f'<rect x="{x}" y="24" width="14" height="10" rx="2" '
            f'fill="{KIND_COLORS[kind]}"/>'
        )
        parts.append(f'<text x="{x + 19}" y="33" class="axis">{label}</text>')

    # Границы областей
    parts.append(
        f'<line x1="24" y1="{header_height - 6}" x2="{width - 24}" '
        f'y2="{header_height - 6}" stroke="#cbd5e1" stroke-width="1"/>'
    )
    parts.append(
        f'<line x1="{left_width}" y1="{header_height - 6}" x2="{left_width}" '
        f'y2="{height - footer_height}" stroke="#cbd5e1" stroke-width="1"/>'
    )

    # Сетка и подписи оси времени
    tick_count = 5
    for tick in range(tick_count + 1):
        ratio = tick / tick_count
        x = left_width + ratio * timeline_width
        value = total_ms * ratio
        label = format_ms(value)
        parts.append(
            f'<line x1="{x:.1f}" y1="{header_height}" x2="{x:.1f}" '
            f'y2="{height - footer_height}" stroke="#e2e8f0" stroke-width="1"/>'
        )
        anchor = "start" if tick == 0 else ("end" if tick == tick_count else "middle")
        parts.append(
            f'<text x="{x:.1f}" y="{header_height - 12}" text-anchor="{anchor}" '
            f'class="axis">{escape(label)}</text>'
        )

    # Строки спанов
    for index, span in enumerate(ordered):
        row_y = header_height + index * row_height
        if index % 2 == 1:
            parts.append(
                f'<rect x="24" y="{row_y}" width="{width - 48}" height="{row_height}" '
                f'fill="#f1f5f9"/>'
            )

        indent = 16 + span.depth * 18
        parts.append(
            f'<circle cx="{indent - 5}" cy="{row_y + 15}" r="3" '
            f'fill="{span.bar_color}"/>'
        )
        name_text = shorten(span.name, 42)
        parts.append(
            f'<text x="{indent + 6}" y="{row_y + 19}" class="span-name">'
            f'{escape(name_text)}</text>'
        )

        tags_text = span.tag_summary()
        if span.status_message:
            tags_text = "error: " + span.status_message
        parts.append(
            f'<text x="{indent + 6}" y="{row_y + 35}" class="span-tags">'
            f'{escape(shorten(tags_text, 86))}</text>'
        )

        offset_ms = (span.start_ns - trace_start) / 1_000_000.0
        bar_x = left_width + (offset_ms / total_ms) * timeline_width
        bar_width = max((span.duration_ms / total_ms) * timeline_width, 2.0)
        bar_width = min(bar_width, max(width - right_padding - bar_x, 2.0))
        is_short = bar_width < 70

        parts.append(
            f'<rect x="{bar_x:.2f}" y="{row_y + 9}" width="{bar_width:.2f}" height="20" '
            f'rx="4" fill="{span.bar_color}" opacity="0.92"/>'
        )

        duration_label = format_ms(span.duration_ms)
        kind_label = "ОШИБКА" if span.is_error else span.kind
        kind_x = width - 118
        if is_short:
            label_width = len(duration_label) * 6.4 + 4
            if bar_x + bar_width + 6 + label_width <= kind_x - 8:
                parts.append(
                    f'<text x="{bar_x + bar_width + 6:.2f}" y="{row_y + 23}" '
                    f'class="bar-label">{escape(duration_label)}</text>'
                )
            else:
                parts.append(
                    f'<text x="{bar_x - 6:.2f}" y="{row_y + 23}" text-anchor="end" '
                    f'class="bar-label">{escape(duration_label)}</text>'
                )
        else:
            parts.append(
                f'<text x="{bar_x + 8:.2f}" y="{row_y + 23}" '
                f'class="bar-label" fill="#ffffff" style="fill:#ffffff">'
                f'{escape(duration_label)}</text>'
            )

        parts.append(
            f'<text x="{kind_x}" y="{row_y + 23}" class="span-meta">'
            f'{escape(kind_label)}</text>'
        )

    # Подвал
    footer_y = height - 28
    parts.append(
        f'<text x="24" y="{footer_y}" class="footer">'
        f'Источник: Jaeger v2 (OTLP HTTP), сервис {escape(spans[0].service if spans else "")}. '
        f'Длительности и вложенность спанов взяты из экспортированного JSON.</text>'
    )
    parts.append("</svg>")
    return "\n".join(parts)


def render_markdown(traces: dict[str, list[Span]]) -> str:
    lines: list[str] = [
        "# Трейсы Jaeger: диаграммы выполнения запросов",
        "",
        "Артефакты получены из Jaeger v2 (`jaegertracing/jaeger:2.23.0`), куда приложение",
        "экспортирует спаны OpenTelemetry по OTLP HTTP (`http://localhost:4318/v1/traces`).",
        "Сырые ответы Jaeger API v3 лежат в `docs/step5/traces/`, SVG-диаграммы — в",
        "`docs/step5/diagrams/`. Диаграммы и таблицы пересобираются командой",
        "`python scripts/step5_trace_report.py`.",
        "",
        "## Сводка",
        "",
        "| Трейс | Операция | Trace ID | Спанов | Глубина | Длительность | Ошибка | Диаграмма |",
        "|---|---|---|---:|---:|---:|---|---|",
    ]

    for name, spans in traces.items():
        roots = build_tree(spans)
        ordered = walk_tree(roots)
        start, end = trace_bounds(spans)
        title = TRACE_TITLES.get(name, name)
        root_names = ", ".join(span.name for span in roots) or "—"
        errors = sum(1 for span in spans if span.is_error)
        error_label = f"да ({errors})" if errors else "нет"
        max_depth = max(span.depth for span in ordered) + 1
        lines.append(
            f"| `{name}` — {title} | `{root_names}` | `{spans[0].trace_id}` | "
            f"{len(spans)} | {max_depth} | {format_ms((end - start) / 1_000_000.0)} | "
            f"{error_label} | [`diagrams/trace-{name}.svg`](diagrams/trace-{name}.svg) |"
        )

    lines.extend(["", "## Диаграммы", ""])

    for name, spans in traces.items():
        roots = build_tree(spans)
        ordered = walk_tree(roots)
        start, end = trace_bounds(spans)
        title = TRACE_TITLES.get(name, name)
        lines.extend(
            [
                f"### {title} (`{name}`)",
                "",
                f"Trace ID: `{spans[0].trace_id}` · длительность "
                f"{format_ms((end - start) / 1_000_000.0)} · спанов: {len(ordered)}",
                "",
                f"![{title}](diagrams/trace-{name}.svg)",
                "",
                "| Спан | Вид | Сервис | Смещение, мс | Длительность, мс | Доля | Теги / статус |",
                "|---|---|---|---:|---:|---:|---|",
            ]
        )

        for span in ordered:
            prefix = "&nbsp;&nbsp;" * span.depth + ("└─ " if span.depth else "")
            tags = span.tag_summary()
            if span.status_message:
                tags = (tags + "; " if tags else "") + "status=" + span.status_message
            if span.is_error:
                tags = (tags + "; " if tags else "") + "ERROR"
            offset = (span.start_ns - start) / 1_000_000.0
            share = span.duration_ms / max((end - start) / 1_000_000.0, 0.001) * 100
            lines.append(
                f"| {prefix}`{span.name}` | {span.kind} | {span.service} | "
                f"{offset:.2f} | {span.duration_ms:.2f} | {share:.1f}% | {tags or '—'} |"
            )

        lines.extend(
            [
                "",
                f"Сырой JSON: [`traces/{name}.json`](traces/{name}.json)",
                "",
            ]
        )

    return "\n".join(lines) + "\n"


def parse_trace_args(values: list[str]) -> dict[str, str]:
    result: dict[str, str] = {}
    for value in values:
        if "=" not in value:
            raise SystemExit(f"Ожидается NAME=TRACE_ID, получено: {value}")
        name, trace_id = value.split("=", 1)
        if not name or not trace_id:
            raise SystemExit(f"Пустое имя или traceId: {value}")
        result[name.strip()] = trace_id.strip()
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jaeger-url", default="http://localhost:16686")
    parser.add_argument("--out-dir", default="docs/step5")
    parser.add_argument("--fetch", action="store_true", help="Загрузить трейсы из Jaeger")
    parser.add_argument(
        "--trace",
        action="append",
        default=[],
        metavar="NAME=TRACE_ID",
        help="Имя трейса и его traceId (можно указывать несколько раз)",
    )
    args = parser.parse_args()

    out_dir = Path(args.out_dir)
    traces_dir = out_dir / "traces"
    diagrams_dir = out_dir / "diagrams"
    traces_dir.mkdir(parents=True, exist_ok=True)
    diagrams_dir.mkdir(parents=True, exist_ok=True)

    if args.fetch:
        requested = parse_trace_args(args.trace)
        if not requested:
            raise SystemExit("Для --fetch нужен хотя бы один --trace NAME=TRACE_ID")
        for name, trace_id in requested.items():
            data = fetch_trace(args.jaeger_url, trace_id)
            path = traces_dir / f"{name}.json"
            path.write_text(
                json.dumps(data, ensure_ascii=False, indent=2) + "\n",
                encoding="utf-8",
            )
            print(f"Сохранён {path} ({trace_id})")

    trace_paths = sorted(traces_dir.glob("*.json"))
    if not trace_paths:
        raise SystemExit(f"В {traces_dir} нет сохранённых трейсов")

    preferred_order = list(TRACE_TITLES.keys())
    loaded: dict[str, list[Span]] = {}
    for path in trace_paths:
        loaded[path.stem] = load_spans(path)

    ordered_names = [name for name in preferred_order if name in loaded]
    ordered_names += sorted(name for name in loaded if name not in ordered_names)
    traces = {name: loaded[name] for name in ordered_names}

    for name, spans in traces.items():
        svg = render_svg(name, spans)
        svg_path = diagrams_dir / f"trace-{name}.svg"
        svg_path.write_text(svg + "\n", encoding="utf-8")
        print(f"Построена диаграмма {svg_path}")

    markdown_path = out_dir / "trace-spans.md"
    markdown_path.write_text(render_markdown(traces), encoding="utf-8")
    print(f"Обновлена сводка {markdown_path}")


if __name__ == "__main__":
    main()
