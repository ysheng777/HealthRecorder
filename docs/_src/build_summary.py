#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate the concise review summary (阅读版) from the full PRD.

The summary is extracted from the full Markdown source so its key decision
table, scope table and confirmation checklist stay in sync. The output is a
standalone Markdown file and a Word document; PDF conversion is done with the
Office tools.
"""

from __future__ import annotations

import re
from pathlib import Path

import build_prd as bp

DOCS_DIR = Path(__file__).resolve().parent.parent
FULL_MD = DOCS_DIR / "健康管理App_PRD_v1.2.md"
SUMMARY_MD = DOCS_DIR / "健康管理App_PRD_评审摘要_v1.2.md"
SUMMARY_DOCX = DOCS_DIR / "健康管理App_PRD_评审摘要_v1.2.docx"


def heading_index(lines):
    """Return list of (line_index, level, title) for headings outside code fences."""
    result = []
    in_code = False
    for i, line in enumerate(lines):
        if line.startswith("```"):
            in_code = not in_code
            continue
        if in_code:
            continue
        m = re.match(r"^(#{1,3})\s+(.*)$", line)
        if m:
            result.append((i, len(m.group(1)), m.group(2).strip()))
    return result


def extract(lines, headings, level, title_prefix, stop_level, include_heading=True):
    start = None
    for idx, lv, title in headings:
        if lv == level and title.startswith(title_prefix):
            start = idx
            break
    if start is None:
        raise ValueError(f"Heading not found: level={level}, title={title_prefix}")
    end = len(lines)
    for idx, lv, title in headings:
        if idx > start and lv <= stop_level:
            end = idx
            break
    chunk = lines[start if include_heading else start + 1:end]
    return "\n".join(chunk).strip()


def main():
    text = FULL_MD.read_text(encoding="utf-8")
    # Body only: drop front matter, title, blockquote and the docx marker.
    body = text.split("<!-- docx:body-start -->", 1)[1]
    lines = body.lstrip("\n").splitlines()
    headings = heading_index(lines)

    overview_bullets = extract(lines, headings, 2, "一页纸速览", stop_level=2, include_heading=False)
    decisions = extract(lines, headings, 1, "3. 关键决策摘要", stop_level=1, include_heading=False)
    # The long "确认提示" callout after the decision table repeats the checklist;
    # omit it from the summary so the table does not leave a near-empty page.
    decisions = decisions.split("\n> **确认提示**", 1)[0].rstrip()
    pages = extract(lines, headings, 1, "6. 关键页面示意", stop_level=2, include_heading=False)
    milestones = extract(lines, headings, 2, "10.6 里程碑与交付物", stop_level=2, include_heading=True)
    scope = extract(lines, headings, 2, "11.1 V1.0 范围清单", stop_level=2, include_heading=False)
    confirm = extract(lines, headings, 2, "13.1 确认清单", stop_level=2, include_heading=True)
    before_dev = extract(lines, headings, 2, "13.2 开发前需要确认或协助的事项", stop_level=2, include_heading=True)
    next_steps = extract(lines, headings, 2, "13.4 确认后的下一步", stop_level=2, include_heading=True)

    front_matter = """---
title: 健康管理 Android App
subtitle: PRD 评审摘要（阅读版）
version: v1.2
status: 待确认
date: 2026-12-26
platform: Android 8.0 及以上
tech: Kotlin · Jetpack Compose · Room
owner: 产品与研发
classification: 内部资料 · 待确认
tagline: 自定义表单 · 离线记录 · 本地提醒 · 数据可带走
eyebrow: PRODUCT REQUIREMENTS DOCUMENT · REVIEW SUMMARY
cover_subtitle: Android App · PRD 评审摘要（阅读版）
header_label: 健康管理 Android App · PRD 评审摘要（阅读版）
purpose: PRD v1.2 快速审阅与确认
cover_note: 本摘要用于快速确认关键决策、范围、界面方向与交付计划；完整规则、验收与格式说明以《健康管理App_PRD_v1.2》为准。
cover_footer: 内部资料 · 待确认｜确认完整版 PRD v1.2 请回复「确认 PRD」；如需修改，请指出编号或章节。
---
"""
    md = front_matter + """
# 健康管理 Android App · PRD 评审摘要（阅读版）

> v1.2 · 待确认 · 2026-12-26

<!-- docx:body-start -->

# 阅读说明

本文件是《健康管理 Android App 产品需求文档（PRD）v1.2》的评审摘要，用于快速确认关键决策、范围、界面方向与交付计划。v1.2 按反馈重构用药配置：每个表单独立维护「药品字典」与「快捷组合」，记录直接引用药品字典并可一键套用组合。完整规则、验收、技术方案与格式说明以完整版《健康管理App_PRD_v1.2》为准；本摘要的表格与结论均摘自完整版。

> **如何确认**：请重点阅读「3. 关键决策摘要」与「13. 确认清单与下一步」。如无异议，回复「确认 PRD」，即确认完整版 PRD v1.2；如需调整，请指出编号（D01–D14、C01–C14）或具体章节，我会先修订文档再确认。

| 本摘要内容 | 对应完整版 |
|---|---|
| 产品定位与核心能力 | 一页纸速览、2.2 产品定位 |
| 关键决策摘要（D01–D14） | 第 3 章 |
| 关键页面示意（图 1–图 6） | 第 6 章；页面交互说明见 6.1 |
| 里程碑与交付物 | 10.6 |
| V1.0 范围清单 | 11.1 |
| 确认清单与下一步 | 13.1–13.4 |
| 药品字典/组合、原始诉求、记录文档与后台（含 Excel 布局） | 5.3.4、7.4、附录 E、F |

完整版另包含：功能需求细则（第 5 章）、数据模型与业务规则（第 7 章）、非功能需求（第 8 章）、69 项验收标准（第 9 章）、技术方案与风险（第 10 章）、预置模板字段、JSON 备份格式（含药品字典与组合）、Excel 导出规则（含药品明细主表+明细表）、原始诉求对照与记录文档规范（第 12 章）。

## 产品定位与核心能力

""" + overview_bullets + """

# 3. 关键决策摘要（重点确认）

""" + decisions + """

# 6. 关键页面示意

""" + pages + """

各页面的详细说明（图 1–图 6 的交互要点）见完整版 6.1 节；示意图为低保真界面示意，非最终视觉稿，实际字号与间距应遵循完整版 8.4、8.5 节。

# 交付与验收要点

验收以完整版第 9 章为准，覆盖表单与预置模板、键与药品字典/组合、记录与筛选、趋势、提醒、导出与导入、隐私/性能/体验共 7 组、69 项验收标准，并包含第 7.8 节边界场景与第 12 章格式契约。以下为开发里程碑与最终交付物。

""" + milestones + """

# 11.1 V1.0 范围清单

V1.0 只做下列范围；未列出的能力默认不做，后续候选见完整版 11.2 节。

""" + scope + """

# 13. 确认清单与下一步

""" + confirm + """

""" + before_dev + """

""" + next_steps + """
"""
    SUMMARY_MD.write_text(md, encoding="utf-8")
    print(f"Wrote summary markdown: {SUMMARY_MD}")
    bp.build_document(SUMMARY_MD, SUMMARY_DOCX, force_all_h1_breaks=True, verbose=True)


if __name__ == "__main__":
    main()
