#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Build the Word version of the 健康管理 PRD from the Markdown source.

Usage:
    python build_prd.py

Reads ../健康管理App_PRD_v1.3.md and writes ../健康管理App_PRD_v1.3.docx.
Requires python-docx and Pillow (for image dimensions, optional).
"""

from __future__ import annotations

import math
import re
import sys
import unicodedata
from datetime import datetime
from pathlib import Path

from docx import Document
from docx.enum.table import WD_ALIGN_VERTICAL, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor

SRC_DIR = Path(__file__).resolve().parent
DOCS_DIR = SRC_DIR.parent
MD_PATH = DOCS_DIR / "健康管理App_PRD_v1.3.md"
OUT_DOCX = DOCS_DIR / "健康管理App_PRD_v1.3.docx"

# ---------------------------------------------------------------------------
# Theme
# ---------------------------------------------------------------------------
C_PRIMARY = "0F8F7D"
C_PRIMARY_DARK = "0B6F61"
C_PRIMARY_SOFT = "E8F5F2"
C_INK = "18312D"
C_INK2 = "334C47"
C_MUTED = "6B7D78"
C_FAINT = "93A29E"
C_LINE = "DCE8E4"
C_LINE_SOFT = "E7F0ED"
C_BG_SOFT = "F3F7F6"
C_CALLOUT_BG = "F3FAF8"
C_CODE_BG = "F7FAF9"
C_CORAL = "E4775E"
C_BLUE = "3F84C5"
C_DANGER = "D9534F"
C_WHITE = "FFFFFF"

RGB = lambda h: RGBColor.from_string(h)

FONT_CN = "Microsoft YaHei"
FONT_MONO = "Consolas"

CONTENT_WIDTH_CM = 17.4


# ---------------------------------------------------------------------------
# Low-level XML helpers
# ---------------------------------------------------------------------------
TBLPR_ORDER = [
    "tblStyle", "tblpPr", "tblOverlap", "bidiVisual", "tblStyleRowBandSize",
    "tblStyleColBandSize", "tblW", "jc", "tblCellSpacing", "tblInd",
    "tblBorders", "shd", "tblLayout", "tblCellMar", "tblLook", "tblCaption",
    "tblDescription",
]
TRPR_ORDER = [
    "cnfStyle", "divId", "gridBefore", "gridAfter", "wBefore", "wAfter",
    "cantSplit", "trHeight", "tblHeader", "tblCellSpacing", "jc", "hidden",
]
TCPR_ORDER = [
    "cnfStyle", "tcW", "gridSpan", "hMerge", "vMerge", "tcBorders", "shd",
    "noWrap", "tcMar", "textDirection", "tcFitText", "vAlign", "hideMark",
]
PPR_ORDER = [
    "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr",
    "widowControl", "numPr", "suppressLineNumbers", "pBdr", "shd", "tabs",
    "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct",
    "topLinePunct", "autoSpaceDE", "autoSpaceDN", "bidi", "adjustRightInd",
    "snapToGrid", "spacing", "ind", "contextualSpacing", "mirrorIndents",
    "suppressOverlap", "jc", "textDirection", "textAlignment",
    "textboxTightWrap", "outlineLvl", "divId", "cnfStyle", "rPr", "sectPr",
    "pPrChange",
]


def _tag(el) -> str:
    return el.tag.split("}")[-1]


def insert_ordered(parent, child, order):
    """Insert child into parent according to the OOXML child order list."""
    tag = _tag(child)
    try:
        idx = order.index(tag)
    except ValueError:
        parent.append(child)
        return child
    for i, existing in enumerate(list(parent)):
        etag = _tag(existing)
        if etag in order and order.index(etag) > idx:
            parent.insert(i, child)
            return child
    parent.append(child)
    return child


def cm_to_twips(cm: float) -> int:
    return int(round(cm * 567))


def set_run_font(run, size=10, bold=False, italic=False, color=None,
                 mono=False, font_cn=FONT_CN):
    """Apply fonts consistently, including East Asian text."""
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.italic = italic
    if color is not None:
        run.font.color.rgb = RGB(color)
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.rFonts
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.insert(0, rfonts)
    latin = FONT_MONO if mono else font_cn
    rfonts.set(qn("w:ascii"), latin)
    rfonts.set(qn("w:hAnsi"), latin)
    rfonts.set(qn("w:eastAsia"), font_cn)
    rfonts.set(qn("w:cs"), latin)


def set_style_font(style, size=10, bold=False, color=None, font_cn=FONT_CN):
    style.font.name = font_cn
    style.font.size = Pt(size)
    style.font.bold = bold
    if color is not None:
        style.font.color.rgb = RGB(color)
    rpr = style.element.get_or_add_rPr()
    rfonts = rpr.rFonts
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.insert(0, rfonts)
    rfonts.set(qn("w:ascii"), font_cn)
    rfonts.set(qn("w:hAnsi"), font_cn)
    rfonts.set(qn("w:eastAsia"), font_cn)
    rfonts.set(qn("w:cs"), font_cn)


def apply_pPr_child(paragraph, child):
    insert_ordered(paragraph._p.get_or_add_pPr(), child, PPR_ORDER)


def add_paragraph_border(paragraph, edge="bottom", color=C_PRIMARY, sz=8,
                         space=4):
    pPr = paragraph._p.get_or_add_pPr()
    pBdr = pPr.find(qn("w:pBdr"))
    if pBdr is None:
        pBdr = OxmlElement("w:pBdr")
        insert_ordered(pPr, pBdr, PPR_ORDER)
    el = OxmlElement(f"w:{edge}")
    el.set(qn("w:val"), "single")
    el.set(qn("w:sz"), str(sz))
    el.set(qn("w:space"), str(space))
    el.set(qn("w:color"), color)
    pBdr.append(el)


def set_cell_shading(cell, fill):
    tcPr = cell._tc.get_or_add_tcPr()
    shd = tcPr.find(qn("w:shd"))
    if shd is None:
        shd = OxmlElement("w:shd")
        insert_ordered(tcPr, shd, TCPR_ORDER)
    shd.set(qn("w:val"), "clear")
    shd.set(qn("w:color"), "auto")
    shd.set(qn("w:fill"), fill)


def set_table_borders(table, *, top=(C_LINE, 4), left=None, bottom=(C_LINE, 4),
                      right=None, inside_h=(C_LINE_SOFT, 4), inside_v=None,
                      left_color=None):
    tblPr = table._tbl.tblPr
    old = tblPr.find(qn("w:tblBorders"))
    if old is not None:
        tblPr.remove(old)
    borders = OxmlElement("w:tblBorders")
    specs = [
        ("top", top), ("left", left), ("bottom", bottom), ("right", right),
        ("insideH", inside_h), ("insideV", inside_v),
    ]
    for edge, spec in specs:
        el = OxmlElement(f"w:{edge}")
        if spec is None:
            el.set(qn("w:val"), "nil")
        else:
            color, sz = spec
            el.set(qn("w:val"), "single")
            el.set(qn("w:sz"), str(sz))
            el.set(qn("w:space"), "0")
            el.set(qn("w:color"), color)
        borders.append(el)
    insert_ordered(tblPr, borders, TBLPR_ORDER)


def set_table_layout(table, width_cm=CONTENT_WIDTH_CM, margins=None):
    """Fixed layout, explicit width, optional cell margins in cm."""
    tblPr = table._tbl.tblPr
    # width
    tblW = tblPr.find(qn("w:tblW"))
    if tblW is None:
        tblW = OxmlElement("w:tblW")
        insert_ordered(tblPr, tblW, TBLPR_ORDER)
    tblW.set(qn("w:type"), "dxa")
    tblW.set(qn("w:w"), str(cm_to_twips(width_cm)))
    # layout
    layout = OxmlElement("w:tblLayout")
    layout.set(qn("w:type"), "fixed")
    old = tblPr.find(qn("w:tblLayout"))
    if old is not None:
        tblPr.remove(old)
    insert_ordered(tblPr, layout, TBLPR_ORDER)
    # cell margins
    if margins is not None:
        top, left, bottom, right = margins
        old = tblPr.find(qn("w:tblCellMar"))
        if old is not None:
            tblPr.remove(old)
        mar = OxmlElement("w:tblCellMar")
        for name, val in (("top", top), ("left", left), ("bottom", bottom),
                          ("right", right)):
            el = OxmlElement(f"w:{name}")
            el.set(qn("w:w"), str(cm_to_twips(val)))
            el.set(qn("w:type"), "dxa")
            mar.append(el)
        insert_ordered(tblPr, mar, TBLPR_ORDER)


def set_row_props(row, *, cant_split=True, header=False, min_height_cm=None):
    trPr = row._tr.get_or_add_trPr()
    if cant_split and trPr.find(qn("w:cantSplit")) is None:
        insert_ordered(trPr, OxmlElement("w:cantSplit"), TRPR_ORDER)
    if header and trPr.find(qn("w:tblHeader")) is None:
        insert_ordered(trPr, OxmlElement("w:tblHeader"), TRPR_ORDER)
    if min_height_cm is not None:
        old = trPr.find(qn("w:trHeight"))
        if old is not None:
            trPr.remove(old)
        h = OxmlElement("w:trHeight")
        h.set(qn("w:val"), str(cm_to_twips(min_height_cm)))
        h.set(qn("w:hRule"), "atLeast")
        insert_ordered(trPr, h, TRPR_ORDER)


def set_cell_width(cell, cm):
    cell.width = Cm(cm)


def clear_cell(cell):
    """Remove all paragraphs but keep one empty paragraph."""
    for p in list(cell.paragraphs)[1:]:
        p._element.getparent().remove(p._element)
    p = cell.paragraphs[0]
    for child in list(p._p):
        if _tag(child) not in ("pPr",):
            p._p.remove(child)
    return p


# ---------------------------------------------------------------------------
# Markdown parsing
# ---------------------------------------------------------------------------
def parse_front_matter(text: str):
    if not text.startswith("---"):
        raise ValueError("Missing front matter")
    end = text.find("\n---", 4)
    if end < 0:
        raise ValueError("Unterminated front matter")
    fm = text[4:end]
    meta = {}
    for line in fm.splitlines():
        if ":" in line:
            k, v = line.split(":", 1)
            meta[k.strip()] = v.strip().strip('"')
    rest = text[end + 4:]
    if rest.startswith("\n"):
        rest = rest[1:]
    return meta, rest


def parse_inline(text: str):
    """Return list of (text, bold, code). Handles **bold** and `code`."""
    segments = []
    i = 0
    n = len(text)
    buf = []

    def flush():
        if buf:
            segments.append(("".join(buf), False, False))
            buf.clear()

    while i < n:
        if text.startswith("**", i):
            end = text.find("**", i + 2)
            if end > i + 2:
                flush()
                inner = text[i + 2:end]
                # support code inside bold
                pos = 0
                while pos < len(inner):
                    if inner[pos] == "`":
                        close = inner.find("`", pos + 1)
                        if close > pos:
                            if pos > 0:
                                segments.append((inner[:pos], True, False))
                            segments.append((inner[pos + 1:close], True, True))
                            inner = inner[close + 1:]
                            pos = 0
                            continue
                    pos += 1
                if inner:
                    segments.append((inner, True, False))
                i = end + 2
                continue
        if text[i] == "`":
            end = text.find("`", i + 1)
            if end > i + 1:
                flush()
                segments.append((text[i + 1:end], False, True))
                i = end + 1
                continue
        buf.append(text[i])
        i += 1
    flush()
    return segments


def split_table_row(row: str):
    s = row.strip()
    if s.startswith("|"):
        s = s[1:]
    if s.endswith("|"):
        s = s[:-1]
    cells = []
    cur = []
    esc = False
    for ch in s:
        if esc:
            cur.append(ch)
            esc = False
        elif ch == "\\":
            esc = True
        elif ch == "|":
            cells.append("".join(cur).strip())
            cur = []
        else:
            cur.append(ch)
    cells.append("".join(cur).strip())
    return cells


def is_separator_row(cells):
    return all(re.fullmatch(r":?-{2,}:?", c.strip()) for c in cells if c.strip() != "") and any(c.strip() for c in cells)


def parse_table(lines, line_no):
    rows = [split_table_row(l) for l in lines]
    if len(rows) < 2 or not is_separator_row(rows[1]):
        raise ValueError(f"Table at line {line_no}: missing separator row")
    header = rows[0]
    body = rows[2:]
    n = len(header)
    for idx, r in enumerate(body):
        if len(r) != n:
            raise ValueError(
                f"Table at line {line_no + idx + 2}: expected {n} cells, got {len(r)}: {r}"
            )
    return {"header": header, "rows": body, "line": line_no}


LIST_RE = re.compile(r"^(\s*)([-*]|\d+\.)\s+(.*)$")


def parse_blocks(lines):
    blocks = []
    i = 0
    n = len(lines)
    while i < n:
        line = lines[i]
        if not line.strip():
            i += 1
            continue
        if line.strip() == "---":
            blocks.append({"type": "hr"})
            i += 1
            continue
        if line.startswith("```"):
            lang = line[3:].strip()
            start = i
            i += 1
            buf = []
            while i < n and not lines[i].startswith("```"):
                buf.append(lines[i])
                i += 1
            if i >= n:
                raise ValueError(f"Unterminated code block at line {start + 1}")
            i += 1
            blocks.append({"type": "code", "lang": lang, "text": "\n".join(buf)})
            continue
        m = re.match(r"^(#{1,3})\s+(.*)$", line)
        if m:
            blocks.append({"type": "heading", "level": len(m.group(1)),
                           "text": m.group(2).strip()})
            i += 1
            continue
        m = re.match(r"^!\[([^\]]*)\]\(([^)]+)\)\s*$", line)
        if m:
            blocks.append({"type": "image", "alt": m.group(1), "src": m.group(2)})
            i += 1
            continue
        if line.startswith("|"):
            start = i
            tbl_lines = []
            while i < n and lines[i].startswith("|"):
                tbl_lines.append(lines[i])
                i += 1
            blocks.append({"type": "table",
                           "table": parse_table(tbl_lines, start + 1)})
            continue
        if line.startswith(">"):
            start = i
            buf = []
            while i < n and lines[i].startswith(">"):
                buf.append(re.sub(r"^>\s?", "", lines[i]))
                i += 1
            blocks.append({"type": "callout", "text": " ".join(x.strip() for x in buf)})
            continue
        m = LIST_RE.match(line)
        if m:
            items = []
            while i < n:
                mm = LIST_RE.match(lines[i])
                if not mm:
                    break
                indent = len(mm.group(1).replace("\t", "  "))
                if indent <= 1:
                    level = 0
                elif indent <= 3:
                    level = 1
                elif indent <= 5:
                    level = 2
                else:
                    level = 3
                marker = mm.group(2)
                items.append({
                    "level": level,
                    "ordered": marker[0].isdigit(),
                    "marker": marker,
                    "text": mm.group(3),
                })
                i += 1
            blocks.append({"type": "list", "items": items})
            continue
        # paragraph
        start = i
        buf = [line.strip()]
        i += 1
        while i < n and lines[i].strip():
            nxt = lines[i]
            if (nxt.startswith("```") or nxt.startswith("|")
                    or nxt.startswith(">") or nxt.startswith("![")
                    or re.match(r"^#{1,3}\s+", nxt) or LIST_RE.match(nxt)):
                break
            buf.append(nxt.strip())
            i += 1
        blocks.append({"type": "paragraph", "text": " ".join(buf)})
    return blocks


def strip_md(text: str) -> str:
    t = re.sub(r"\*\*(.*?)\*\*", r"\1", text)
    t = re.sub(r"`([^`]*)`", r"\1", t)
    return t


def visual_len(text: str) -> int:
    t = strip_md(text)
    total = 0
    for ch in t:
        if ch == "\n":
            continue
        total += 2 if unicodedata.east_asian_width(ch) in ("W", "F") else 1
    return total


def compute_col_widths(header, rows, total=CONTENT_WIDTH_CM):
    n = len(header)
    min_w = 2.0 if n <= 2 else (1.6 if n <= 4 else 1.2)
    mins = [min_w] * n
    weights = []
    for c in range(n):
        lens = [visual_len(header[c])]
        for r in rows:
            lens.append(visual_len(r[c]) if c < len(r) else 0)
        w = max(5, min(50, max(lens)))
        weights.append(w)
    rem = total - sum(mins)
    if rem < 0:
        mins = [total / n] * n
        rem = 0.0
    s = sum(weights) or 1
    widths = [mins[i] + rem * weights[i] / s for i in range(n)]
    widths = [round(w, 3) for w in widths]
    widths[-1] = round(total - sum(widths[:-1]), 3)
    return widths


# ---------------------------------------------------------------------------
# Document styles
# ---------------------------------------------------------------------------
def setup_document():
    doc = Document()
    sec = doc.sections[0]
    sec.page_width = Cm(21.0)
    sec.page_height = Cm(29.7)
    sec.left_margin = Cm(1.8)
    sec.right_margin = Cm(1.8)
    sec.top_margin = Cm(2.1)
    sec.bottom_margin = Cm(1.8)
    sec.header_distance = Cm(1.0)
    sec.footer_distance = Cm(0.9)
    sec.different_first_page_header_footer = True

    normal = doc.styles["Normal"]
    set_style_font(normal, size=9.5, color=C_INK)
    pf = normal.paragraph_format
    pf.line_spacing = 1.36
    pf.space_before = Pt(0)
    pf.space_after = Pt(4)
    pf.widow_control = True

    heading_specs = [
        ("Heading 1", 19, C_PRIMARY_DARK, 0, 9),
        ("Heading 2", 13.5, C_INK, 13, 5),
        ("Heading 3", 11, C_PRIMARY_DARK, 9, 3),
    ]
    for name, size, color, before, after in heading_specs:
        st = doc.styles[name]
        set_style_font(st, size=size, bold=True, color=color)
        st.paragraph_format.space_before = Pt(before)
        st.paragraph_format.space_after = Pt(after)
        st.paragraph_format.keep_with_next = True
        st.paragraph_format.line_spacing = 1.25

    # Core properties
    cp = doc.core_properties
    cp.title = "健康管理 Android App 产品需求文档（PRD）"
    cp.subject = "健康管理 Android App V1.1.0 产品需求文档（PRD v1.3 增补与修订稿）"
    cp.author = "产品与研发"
    cp.last_modified_by = "产品与研发"
    cp.keywords = "健康管理, Android, PRD, 扩展类型, 项目, 记录, 提醒, 备份"
    cp.comments = "PRD v1.3 · 待确认 · 2026-12-26"
    cp.category = "产品需求文档"
    cp.created = datetime(2026, 12, 26, 10, 0, 0)
    cp.modified = datetime(2026, 12, 26, 10, 0, 0)

    return doc


# ---------------------------------------------------------------------------
# Header / footer
# ---------------------------------------------------------------------------
def add_page_field(paragraph, instr, placeholder="1", size=8, color=C_MUTED):
    def add_fld_char(kind):
        r = paragraph.add_run()
        el = OxmlElement("w:fldChar")
        el.set(qn("w:fldCharType"), kind)
        r._r.append(el)
        set_run_font(r, size=size, color=color)

    def add_instr(text):
        r = paragraph.add_run()
        el = OxmlElement("w:instrText")
        el.set(qn("xml:space"), "preserve")
        el.text = f" {text} "
        r._r.append(el)
        set_run_font(r, size=size, color=color)

    add_fld_char("begin")
    add_instr(instr)
    add_fld_char("separate")
    r = paragraph.add_run(placeholder)
    set_run_font(r, size=size, color=color)
    add_fld_char("end")


def setup_header_footer(doc, meta=None):
    meta = meta or {}
    sec = doc.sections[0]
    # First page: empty
    fp = sec.first_page_header.paragraphs[0]
    fp.text = ""
    ffp = sec.first_page_footer.paragraphs[0]
    ffp.text = ""

    header = sec.header
    hp = header.paragraphs[0]
    hp.text = ""
    hp.paragraph_format.space_after = Pt(0)
    hp.paragraph_format.tab_stops.add_tab_stop(Cm(CONTENT_WIDTH_CM))
    header_label = meta.get("header_label", "健康管理 Android App · 产品需求文档（PRD）")
    r = hp.add_run(header_label)
    set_run_font(r, size=8, color=C_MUTED)
    r2 = hp.add_run()
    r2.add_tab()
    set_run_font(r2, size=8, color=C_MUTED)
    r3 = hp.add_run(f"{meta.get('version', 'v1.3')} · {meta.get('status', '待确认')}")
    set_run_font(r3, size=8, color=C_MUTED)
    add_paragraph_border(hp, "bottom", C_LINE, sz=4, space=4)

    footer = sec.footer
    fp = footer.paragraphs[0]
    fp.text = ""
    fp.paragraph_format.space_before = Pt(0)
    fp.paragraph_format.space_after = Pt(0)
    fp.paragraph_format.tab_stops.add_tab_stop(Cm(CONTENT_WIDTH_CM))
    r = fp.add_run(meta.get("footer_left", "内部资料 · 待确认"))
    set_run_font(r, size=8, color=C_MUTED)
    r2 = fp.add_run()
    r2.add_tab()
    set_run_font(r2, size=8, color=C_MUTED)
    r3 = fp.add_run("第 ")
    set_run_font(r3, size=8, color=C_MUTED)
    add_page_field(fp, "PAGE", "1")
    r4 = fp.add_run(" 页 / 共 ")
    set_run_font(r4, size=8, color=C_MUTED)
    add_page_field(fp, "NUMPAGES", "1")
    r5 = fp.add_run(" 页")
    set_run_font(r5, size=8, color=C_MUTED)
    add_paragraph_border(fp, "top", C_LINE, sz=4, space=4)


# ---------------------------------------------------------------------------
# Cover
# ---------------------------------------------------------------------------
def add_accent_bar(doc):
    table = doc.add_table(rows=1, cols=1)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_layout(table, CONTENT_WIDTH_CM, margins=(0.0, 0.0, 0.0, 0.0))
    set_table_borders(table, top=None, left=None, bottom=None, right=None,
                      inside_h=None, inside_v=None)
    cell = table.cell(0, 0)
    set_cell_width(cell, CONTENT_WIDTH_CM)
    set_cell_shading(cell, C_PRIMARY)
    set_row_props(table.rows[0], cant_split=True, min_height_cm=0.18)
    p = clear_cell(cell)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing = Pt(1)
    r = p.add_run(" ")
    set_run_font(r, size=1)
    table.rows[0].height = Cm(0.18)


def add_centered_para(doc, text, size=10, bold=False, color=C_INK,
                      before=0, after=0, font_cn=FONT_CN):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(before)
    p.paragraph_format.space_after = Pt(after)
    p.paragraph_format.line_spacing = 1.3
    r = p.add_run(text)
    set_run_font(r, size=size, bold=bold, color=color, font_cn=font_cn)
    return p


def add_cover_meta(doc, rows):
    table = doc.add_table(rows=len(rows), cols=2)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    widths = [3.4, 8.6]
    set_table_layout(table, sum(widths), margins=(0.18, 0.30, 0.18, 0.30))
    set_table_borders(table, top=None, left=None, bottom=None, right=None,
                      inside_h=None, inside_v=None)
    for i, w in enumerate(widths):
        table.columns[i].width = Cm(w)
    for ri, (label, value) in enumerate(rows):
        row = table.rows[ri]
        set_row_props(row, cant_split=True, min_height_cm=0.72)
        for ci, val in enumerate((label, value)):
            cell = row.cells[ci]
            set_cell_width(cell, widths[ci])
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            set_cell_shading(cell, "F7FAF9")
            p = clear_cell(cell)
            p.paragraph_format.space_before = Pt(0)
            p.paragraph_format.space_after = Pt(0)
            p.paragraph_format.line_spacing = 1.15
            r = p.add_run(val)
            set_run_font(r, size=9.5, bold=(ci == 0), color=(C_MUTED if ci == 0 else C_INK))
    return table


def add_cover_status(doc, text):
    table = doc.add_table(rows=1, cols=1)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_layout(table, 8.6, margins=(0.20, 0.35, 0.20, 0.35))
    set_table_borders(table, top=None, left=None, bottom=None, right=None,
                      inside_h=None, inside_v=None)
    cell = table.cell(0, 0)
    set_cell_width(cell, 8.6)
    set_cell_shading(cell, C_PRIMARY)
    set_row_props(table.rows[0], cant_split=True, min_height_cm=0.72)
    p = clear_cell(cell)
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing = 1.0
    r = p.add_run(text)
    set_run_font(r, size=10.5, bold=True, color=C_WHITE)


def build_cover(doc, meta):
    add_accent_bar(doc)

    # icon
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(34)
    p.paragraph_format.space_after = Pt(4)
    icon_path = DOCS_DIR / "assets" / "app-icon.png"
    run = p.add_run()
    run.add_picture(str(icon_path), width=Cm(2.55))

    add_centered_para(doc, meta.get("eyebrow", "PRODUCT REQUIREMENTS DOCUMENT"), size=8.5, bold=True,
                      color=C_PRIMARY, before=18, after=4)
    add_centered_para(doc, "健康管理", size=36, bold=True, color=C_INK,
                      before=4, after=2)
    cover_subtitle = meta.get("cover_subtitle", "Android App · 产品需求文档（PRD）")
    add_centered_para(doc, cover_subtitle, size=17,
                      bold=False, color=C_PRIMARY_DARK, before=2, after=8)
    add_centered_para(doc, meta.get("tagline", ""), size=10.5,
                      color=C_MUTED, before=2, after=22)
    add_cover_status(doc, f"{meta.get('version', 'v1.3')} · {meta.get('status', '待确认')} · {meta.get('date', '2026-12-26')}")

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(28)
    p.paragraph_format.space_after = Pt(4)

    rows = [
        ("适用平台", meta.get("platform", "Android 8.0 及以上")),
        ("技术方向", meta.get("tech", "Kotlin · Jetpack Compose · Room")),
        ("运行方式", "单机离线 · 无需账号 · 不申请联网权限"),
        ("文档用途", meta.get("purpose", "App 1.1.0 开发前需求增补与验收依据")),
        ("编制日期", meta.get("date", "2026-12-26")),
        ("文档状态", meta.get("status", "待确认")),
    ]
    add_cover_meta(doc, rows)

    cover_note = meta.get("cover_note", "本文件为 v1.2 的增补与修订稿，重点说明新增能力、数据兼容与验收口径。")
    add_centered_para(doc, cover_note,
                      size=9, color=C_MUTED, before=30, after=2)
    cover_footer = meta.get("cover_footer", "内部资料 · 待确认｜本次仅交付 PRD，不改代码；确认后与扩展类型、术语改造一并实施。")
    add_centered_para(doc, cover_footer,
                      size=8.5, color=C_FAINT, before=2, after=0)


# ---------------------------------------------------------------------------
# Generic content renderers
# ---------------------------------------------------------------------------
def add_inline_runs(paragraph, text, *, size=10, color=C_INK, bold=False,
                    mono_size=None, header_white=False):
    segs = parse_inline(text)
    if mono_size is None:
        mono_size = size - 0.8
    for seg, seg_bold, seg_code in segs:
        r = paragraph.add_run(seg)
        if seg_code:
            set_run_font(r, size=mono_size, bold=(bold or seg_bold),
                         color=(C_WHITE if header_white else C_PRIMARY_DARK),
                         mono=True)
        else:
            set_run_font(r, size=size, bold=(bold or seg_bold),
                         color=(C_WHITE if header_white else color))


PAGE_BREAK_H1 = {
    "文档信息", "新增内容总览（重点）", "1. 文档说明",
    "4. 扩展类型设计器与类型库【新增】", "6. 记录时新增选项与条目【新增】",
    "11. JSON 备份 v2 与导入兼容【新增/修订】", "15. 验收标准【新增/修订】",
    "17. 附录", "18. 确认与签署",
}


def add_heading(doc, level, text, force_all_h1_breaks=False):
    p = doc.add_paragraph(style=f"Heading {level}")
    if level == 1:
        pb = force_all_h1_breaks or (text.strip() in PAGE_BREAK_H1)
        p.paragraph_format.page_break_before = pb
        p.paragraph_format.space_before = Pt(0 if pb else 18)
        p.paragraph_format.space_after = Pt(9)
        add_paragraph_border(p, "bottom", "B9D9D2", sz=8, space=6)
    elif level == 2:
        p.paragraph_format.space_before = Pt(13)
        p.paragraph_format.space_after = Pt(5)
    else:
        p.paragraph_format.space_before = Pt(9)
        p.paragraph_format.space_after = Pt(3)
    # Render heading inline; mostly plain text.
    add_inline_runs(p, text, size={1: 19, 2: 13.5, 3: 11}[level],
                    color={1: C_PRIMARY_DARK, 2: C_INK, 3: C_PRIMARY_DARK}[level],
                    bold=True)
    return p


def add_paragraph(doc, text):
    p = doc.add_paragraph()
    p.paragraph_format.space_after = Pt(4)
    p.paragraph_format.line_spacing = 1.36
    add_inline_runs(p, text, size=9.5)
    return p


BULLET_CHARS = {0: "•", 1: "–", 2: "·", 3: "·"}
LIST_INDENTS = {
    0: (0.50, 0.35),
    1: (1.08, 0.32),
    2: (1.66, 0.28),
    3: (2.22, 0.26),
}


def add_list(doc, items):
    for it in items:
        level = it["level"]
        left, hanging = LIST_INDENTS.get(level, LIST_INDENTS[3])
        p = doc.add_paragraph()
        pf = p.paragraph_format
        pf.left_indent = Cm(left)
        pf.first_line_indent = Cm(-hanging)
        pf.space_before = Pt(0)
        pf.space_after = Pt(2)
        pf.line_spacing = 1.35
        if it["ordered"]:
            prefix = it["marker"] + " "
            r = p.add_run(prefix)
            set_run_font(r, size=9.5, bold=True, color=C_PRIMARY_DARK)
        else:
            r = p.add_run(BULLET_CHARS.get(level, "•") + "  ")
            set_run_font(r, size=9.5, bold=True,
                         color=(C_PRIMARY if level == 0 else C_MUTED))
        add_inline_runs(p, it["text"], size=9.5)


def add_callout(doc, text):
    table = doc.add_table(rows=1, cols=1)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_layout(table, CONTENT_WIDTH_CM, margins=(0.20, 0.30, 0.20, 0.30))
    set_table_borders(table, top=None, left=(C_PRIMARY, 18), bottom=None,
                      right=None, inside_h=None, inside_v=None)
    cell = table.cell(0, 0)
    set_cell_width(cell, CONTENT_WIDTH_CM)
    set_cell_shading(cell, C_CALLOUT_BG)
    set_row_props(table.rows[0], cant_split=True)
    p = clear_cell(cell)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing = 1.36
    add_inline_runs(p, text, size=9.2)
    add_spacer(doc, 3)


def add_code_block(doc, text):
    lines = text.split("\n")
    table = doc.add_table(rows=1, cols=1)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_layout(table, CONTENT_WIDTH_CM, margins=(0.18, 0.26, 0.18, 0.26))
    set_table_borders(table, top=(C_LINE, 4), left=(C_LINE, 4),
                      bottom=(C_LINE, 4), right=(C_LINE, 4),
                      inside_h=None, inside_v=None)
    cell = table.cell(0, 0)
    set_cell_width(cell, CONTENT_WIDTH_CM)
    set_cell_shading(cell, C_CODE_BG)
    # allow the code table row to split over pages
    p0 = clear_cell(cell)
    for idx, line in enumerate(lines):
        p = p0 if idx == 0 else cell.add_paragraph()
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(0)
        p.paragraph_format.line_spacing = 1.02
        p.paragraph_format.left_indent = Cm(0)
        p.paragraph_format.first_line_indent = Cm(0)
        txt = line if line else " "
        r = p.add_run(txt)
        set_run_font(r, size=7.8, color=C_INK2, mono=True)
        for t in r._r.findall(qn("w:t")):
            t.set(qn("xml:space"), "preserve")
    add_spacer(doc, 4)


def add_spacer(doc, pts=6):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing = 1
    r = p.add_run("")
    set_run_font(r, size=max(1, pts / 2))
    p.paragraph_format.line_spacing = Pt(max(1, pts))


def add_hr(doc):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(8)
    p.paragraph_format.space_after = Pt(8)
    p.paragraph_format.line_spacing = 1
    add_paragraph_border(p, "bottom", C_LINE, sz=6, space=1)
    r = p.add_run("")
    set_run_font(r, size=2)


CENTER_HEADERS = {"编号", "顺序", "必填", "单位", "类型", "图号", "确认（□）", "序号"}


def render_table(doc, tbl):
    header = tbl["header"]
    rows = tbl["rows"]
    n = len(header)
    widths = compute_col_widths(header, rows, CONTENT_WIDTH_CM)
    font_size = 8.8 if n <= 3 else (8.3 if n == 4 else 7.8)
    mono_size = font_size - 0.8

    table = doc.add_table(rows=1 + len(rows), cols=n)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.autofit = False
    set_table_layout(table, CONTENT_WIDTH_CM, margins=(0.08, 0.14, 0.08, 0.14))
    set_table_borders(table, top=(C_LINE, 4), left=None, bottom=(C_LINE, 4),
                      right=None, inside_h=(C_LINE_SOFT, 4), inside_v=None)

    # widths
    for i, w in enumerate(widths):
        table.columns[i].width = Cm(w)

    center_cols = {i for i, h in enumerate(header) if strip_md(h).strip() in CENTER_HEADERS}

    # Header row
    hrow = table.rows[0]
    set_row_props(hrow, cant_split=True, header=True, min_height_cm=0.62)
    for ci, cell_text in enumerate(header):
        cell = hrow.cells[ci]
        set_cell_width(cell, widths[ci])
        set_cell_shading(cell, C_PRIMARY)
        cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
        p = clear_cell(cell)
        p.alignment = (WD_ALIGN_PARAGRAPH.CENTER if ci in center_cols
                       else WD_ALIGN_PARAGRAPH.LEFT)
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(0)
        p.paragraph_format.line_spacing = 1.12
        add_inline_runs(p, cell_text, size=font_size, bold=True,
                        header_white=True, mono_size=mono_size)

    # Body rows
    for ri, row_vals in enumerate(rows):
        row = table.rows[ri + 1]
        set_row_props(row, cant_split=True, min_height_cm=0.46)
        fill = "F7FAF9" if ri % 2 == 1 else C_WHITE
        for ci, cell_text in enumerate(row_vals):
            cell = row.cells[ci]
            set_cell_width(cell, widths[ci])
            set_cell_shading(cell, fill)
            cell.vertical_alignment = WD_ALIGN_VERTICAL.TOP
            p = clear_cell(cell)
            p.alignment = (WD_ALIGN_PARAGRAPH.CENTER if ci in center_cols
                           else WD_ALIGN_PARAGRAPH.LEFT)
            p.paragraph_format.space_before = Pt(0)
            p.paragraph_format.space_after = Pt(0)
            p.paragraph_format.line_spacing = 1.18
            add_inline_runs(p, cell_text, size=font_size,
                            bold=(ci == 0), mono_size=mono_size)
    add_spacer(doc, 5)


# ---------------------------------------------------------------------------
# Image galleries
# ---------------------------------------------------------------------------
def _set_pic_alt(run, alt):
    try:
        inline = run._r.inline_shapes[0] if hasattr(run._r, "inline_shapes") else None
    except Exception:
        inline = None
    # python-docx's run does not expose inline_shapes; find docPr in XML
    for docPr in run._r.iter(qn("wp:docPr")):
        docPr.set("descr", alt)
        docPr.set("title", alt)


def add_picture_run(paragraph, path, alt, width_cm):
    run = paragraph.add_run()
    run.add_picture(str(path), width=Cm(width_cm))
    for docPr in run._r.iter(qn("wp:docPr")):
        docPr.set("descr", alt)
        docPr.set("title", alt)
    return run


def add_single_image(doc, img):
    path = DOCS_DIR / img["src"]
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(6)
    p.paragraph_format.space_after = Pt(2)
    add_picture_run(p, path, img["alt"], 4.2)
    cap = doc.add_paragraph()
    cap.alignment = WD_ALIGN_PARAGRAPH.CENTER
    cap.paragraph_format.space_before = Pt(0)
    cap.paragraph_format.space_after = Pt(8)
    r = cap.add_run(img["alt"])
    set_run_font(r, size=8.5, color=C_MUTED)


def add_gallery(doc, images):
    if len(images) == 1:
        add_single_image(doc, images[0])
        return
    n = len(images)
    cols = 2
    rows_n = math.ceil(n / cols)
    table = doc.add_table(rows=rows_n, cols=cols)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.autofit = False
    set_table_layout(table, CONTENT_WIDTH_CM, margins=(0.10, 0.14, 0.18, 0.14))
    set_table_borders(table, top=None, left=None, bottom=None, right=None,
                      inside_h=None, inside_v=None)
    col_w = CONTENT_WIDTH_CM / cols
    for i in range(cols):
        table.columns[i].width = Cm(col_w)
    for idx, img in enumerate(images):
        ri, ci = divmod(idx, cols)
        row = table.rows[ri]
        set_row_props(row, cant_split=True)
        cell = row.cells[ci]
        set_cell_width(cell, col_w)
        cell.vertical_alignment = WD_ALIGN_VERTICAL.TOP
        p = clear_cell(cell)
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        p.paragraph_format.space_before = Pt(4)
        p.paragraph_format.space_after = Pt(2)
        path = DOCS_DIR / img["src"]
        add_picture_run(p, path, img["alt"], 7.25)
        cap = cell.add_paragraph()
        cap.alignment = WD_ALIGN_PARAGRAPH.CENTER
        cap.paragraph_format.space_before = Pt(0)
        cap.paragraph_format.space_after = Pt(2)
        cap.paragraph_format.line_spacing = 1.15
        r = cap.add_run(img["alt"])
        set_run_font(r, size=8.5, color=C_MUTED)
    # fill empty cells if any
    if n % cols:
        cell = table.rows[-1].cells[-1]
        clear_cell(cell)
    add_spacer(doc, 6)


# ---------------------------------------------------------------------------
# Main render
# ---------------------------------------------------------------------------
def render_body(doc, blocks, force_all_h1_breaks=False):
    pending_images = []

    def flush_images():
        nonlocal pending_images
        if pending_images:
            add_gallery(doc, pending_images)
            pending_images = []

    for blk in blocks:
        typ = blk["type"]
        if typ == "image":
            pending_images.append(blk)
            continue
        flush_images()
        if typ == "heading":
            add_heading(doc, blk["level"], blk["text"], force_all_h1_breaks)
        elif typ == "paragraph":
            add_paragraph(doc, blk["text"])
        elif typ == "list":
            add_list(doc, blk["items"])
        elif typ == "callout":
            add_callout(doc, blk["text"])
        elif typ == "table":
            render_table(doc, blk["table"])
        elif typ == "code":
            add_code_block(doc, blk["text"])
        elif typ == "hr":
            add_hr(doc)
        else:
            raise ValueError(f"Unknown block: {typ}")
    flush_images()


def build_document(source_path=MD_PATH, out_path=OUT_DOCX, force_all_h1_breaks=False, verbose=True):
    text = Path(source_path).read_text(encoding="utf-8")
    meta, rest = parse_front_matter(text)
    marker = "<!-- docx:body-start -->"
    if marker not in rest:
        raise ValueError("Missing docx:body-start marker")
    body_md = rest.split(marker, 1)[1].lstrip("\n")
    lines = body_md.splitlines()
    blocks = parse_blocks(lines)

    # sanity: all images exist
    for blk in blocks:
        if blk["type"] == "image":
            path = DOCS_DIR / blk["src"]
            if not path.exists():
                raise FileNotFoundError(f"Missing image: {path}")

    doc = setup_document()
    setup_header_footer(doc, meta)
    build_cover(doc, meta)
    render_body(doc, blocks, force_all_h1_breaks)

    # Ensure there is no leftover empty first paragraph from the default document.
    out_path = Path(out_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    doc.save(str(out_path))
    if verbose:
        print(f"Saved: {out_path}")
        print(f"Blocks: {len(blocks)} | Headings: {sum(1 for b in blocks if b['type']=='heading')} | "
              f"Tables: {sum(1 for b in blocks if b['type']=='table')} | "
              f"Images: {sum(1 for b in blocks if b['type']=='image')}")
    return out_path


def main():
    build_document(MD_PATH, OUT_DOCX, force_all_h1_breaks=False, verbose=True)


if __name__ == "__main__":
    main()
