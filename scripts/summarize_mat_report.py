#!/usr/bin/env python3
"""Turn Eclipse MAT HTML report archives into a compact Markdown summary.

MAT is normally used through its GUI, but the headless ``ParseHeapDump``
application writes the same reports as ZIP archives.  This script extracts the
tables that matter for the Step 3 report:

* biggest objects by retained heap (dominator tree roots);
* biggest top-level dominator classes;
* a short description of every leak suspect.

The input files stay in ``diagnostics/``; the Markdown summary is written to
``docs/step3/``.
"""

from __future__ import annotations

import argparse
import re
import sys
import zipfile
from html import unescape
from pathlib import Path

SECTION_RE = re.compile(r"<h5[^>]*>(.*?)</h5>", re.S | re.I)
TABLE_RE = re.compile(r'<table class="result">(.*?)</table>', re.S | re.I)
ROW_RE = re.compile(r"<tr[^>]*>(.*?)</tr>", re.S | re.I)
CELL_RE = re.compile(r"<t[dh][^>]*>(.*?)</t[dh]>", re.S | re.I)
TAG_RE = re.compile(r"<[^>]+>")
SUSPECT_RE = re.compile(r"<h3[^>]*>.*?Problem Suspect (\d+).*?</h3>", re.S | re.I)
IMPORTANT_RE = re.compile(r'<div class="important">\s*<div>\s*(.*?)</div>', re.S | re.I)
PARAGRAPH_RE = re.compile(r"<p>(.*?)</p>", re.S | re.I)
HEADER_LABELS = {"Class Name", "Label", "Package"}
LABEL_SUFFIX_RE = re.compile(
    r"\s+(?:First \d+ of [\d\u202f\u00a0 ]+|All \d+|Only)\s+objects?$"
)
SPACE_CHARS = "\u202f\u00a0\u2009\u2007\u2060"


def strip_tags(value: str) -> str:
    text = unescape(TAG_RE.sub(" ", value))
    for char in SPACE_CHARS:
        text = text.replace(char, " ")
    return " ".join(text.split())


def to_int(value: str) -> int | None:
    digits = re.sub(r"[^0-9]", "", value)
    return int(digits) if digits else None


def read_sections(source: str) -> dict[str, str]:
    matches = list(SECTION_RE.finditer(source))
    sections: dict[str, str] = {}

    for index, match in enumerate(matches):
        title = strip_tags(match.group(1))
        start = match.end()
        end = matches[index + 1].start() if index + 1 < len(matches) else len(source)
        sections[title] = source[start:end]

    return sections


def table_rows(html: str) -> list[list[str]]:
    table_match = TABLE_RE.search(html)
    if not table_match:
        return []

    rows = []
    for row in ROW_RE.findall(table_match.group(1)):
        if "totals" in row:
            continue
        cells = [strip_tags(cell) for cell in CELL_RE.findall(row)]
        if not cells or cells[0].startswith("Total:") or cells[0] in HEADER_LABELS:
            continue
        rows.append(cells)
    return rows


def format_mb(value: int | None) -> str:
    if value is None:
        return "—"
    return f"{value / 1024 / 1024:.1f}"


def find_top_consumers_page(archive: zipfile.ZipFile) -> tuple[str, str]:
    best_name = ""
    best_source = ""
    best_retained = -1

    for name in archive.namelist():
        if not (name.endswith(".html") and name.startswith("pages/")):
            continue
        source = archive.read(name).decode("utf-8", "replace")
        sections = read_sections(source)
        rows = table_rows(sections.get("Biggest Objects", ""))
        if not rows or len(rows[0]) < 3:
            continue
        retained = to_int(rows[0][2]) or 0
        if retained > best_retained:
            best_name = name
            best_source = source
            best_retained = retained

    return best_name, best_source


def clean_class_label(value: str) -> str:
    label = LABEL_SUFFIX_RE.sub("", value)
    return label.replace(" »", "").strip()


def render_objects_table(rows: list[list[str]]) -> list[str]:
    lines = [
        "| Объект | Shallow, Б | Retained, МБ |",
        "|---|---:|---:|",
    ]

    for row in rows:
        if len(row) < 3:
            continue
        name = row[0].replace(" »", "").replace("|", "\\|")
        shallow = to_int(row[1])
        retained = to_int(row[2])
        lines.append(
            f"| {name} | {shallow if shallow is not None else '—'} | "
            f"{format_mb(retained)} |"
        )

    return lines


def render_dominators_table(rows: list[list[str]]) -> list[str]:
    lines = [
        "| Класс | Объектов | Retained, МБ | Доля |",
        "|---|---:|---:|---:|",
    ]

    for row in rows:
        if len(row) < 5:
            continue
        name = clean_class_label(row[0]).replace("|", "\\|")
        objects = to_int(row[1])
        retained = to_int(row[3])
        share = row[4]
        lines.append(
            f"| {name} | {objects if objects is not None else '—'} | "
            f"{format_mb(retained)} | {share} |"
        )

    return lines


def leak_suspects(path: Path) -> list[str]:
    if not path.exists():
        return []

    with zipfile.ZipFile(path) as archive:
        source = archive.read("index.html").decode("utf-8", "replace")

    blocks = []
    matches = list(SUSPECT_RE.finditer(source))
    for index, match in enumerate(matches):
        number = match.group(1)
        end = matches[index + 1].start() if index + 1 < len(matches) else len(source)
        important = IMPORTANT_RE.search(source, match.end(), end)
        if not important:
            continue
        paragraphs = PARAGRAPH_RE.findall(important.group(1))
        if not paragraphs:
            continue
        text = strip_tags(paragraphs[0])
        text = text.replace(" Details »", "").replace(" ,", ",")
        sentences = re.split(r"(?<=\.)\s+", text)
        text = " ".join(sentences[:2]).strip()
        blocks.append((number, text))

    if not blocks:
        return ["Подозреваемых в утечке не найдено."]

    lines = [
        "MAT строит эти подозрения эвристически: важен не вердикт «утечка», "
        "а то, какие объекты удерживают больше всего live heap.",
        "",
    ]

    for number, text in blocks:
        lines += [f"### Подозрение {number}", "", text, ""]

    return lines


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--top-components", required=True, type=Path)
    parser.add_argument("--leak-suspects", type=Path)
    parser.add_argument("--heap-dump", default="diagnostics/step3/heapdump.hprof")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    with zipfile.ZipFile(args.top_components) as archive:
        page_name, source = find_top_consumers_page(archive)

    if not page_name:
        print("Could not find a Top Consumers page in the report", file=sys.stderr)
        return 1

    sections = read_sections(source)
    objects = table_rows(sections.get("Biggest Objects (Overview)", ""))
    dominators = table_rows(
        sections.get("Biggest Top-Level Dominator Classes (Overview)", "")
    )

    if not objects:
        objects = table_rows(sections.get("Biggest Objects", ""))
    if not dominators:
        dominators = table_rows(
            sections.get("Biggest Top-Level Dominator Classes", "")
        )

    lines = [
        "# Eclipse MAT: тяжёлые объекты и доминаторы",
        "",
        f"Дамп: `{args.heap_dump}` (G1, heap 256 МБ). "
        f"Отчёт: `{args.top_components.name}`, страница `{page_name}`.",
        "",
        "Retained heap — сколько памяти освободится, если удалить объект "
        "вместе со всеми зависимостями. Shallow heap — размер самого объекта "
        "без ссылок. Доля — процент от всего retained heap дампа.",
        "",
        "## Biggest Objects (Overview)",
        "",
    ]
    lines += render_objects_table(objects)

    lines += [
        "",
        "## Biggest Top-Level Dominator Classes (Overview)",
        "",
    ]
    lines += render_dominators_table(dominators)

    suspects = leak_suspects(args.leak_suspects) if args.leak_suspects else []
    if suspects:
        lines += ["", "## Leak Suspects", ""]
        lines += suspects

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Saved {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
