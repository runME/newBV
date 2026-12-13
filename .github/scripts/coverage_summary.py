#!/usr/bin/env python3
"""按模块汇总 JaCoCo 聚合报告，并与 AGENTS.md §5.5.2 的覆盖率目标对比。

约定：低于目标只告警、不让构建失败（§5.5.3：覆盖率低于目标时标记警告，
不强制阻断，但需说明原因）；报告文件本身缺失才算失败。
没有目标的分组（收编的第三方源码等）只展示数字。

用法（CI 中由 ci.yml 调用，本地也可直接跑）：

    ./gradlew test jacocoAggregatedReport
    python3 .github/scripts/coverage_summary.py \\
        build/reports/jacoco/jacocoAggregatedReport/jacocoAggregatedReport.xml \\
        "$GITHUB_STEP_SUMMARY"

第二个参数是可选的 GitHub Step Summary 文件：给了就把同一份表格追加进去。
"""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass

# 按顺序匹配包名前缀，先命中的分组优先，所以 app ViewModel 要排在 app 其它之前
_TARGET_NOTE = "AGENTS.md §5.5.2"


@dataclass
class Group:
    name: str
    prefixes: tuple[str, ...]
    target: float | None  # None = 不计目标，只展示


@dataclass
class Totals:
    covered: int = 0
    missed: int = 0
    branch_covered: int = 0
    branch_missed: int = 0
    packages: int = 0


_GROUPS: list[Group] = [
    Group("bili-api", ("dev/frost819/newbv/biliapi/",), 90.0),
    Group("player", ("dev/frost819/newbv/player/",), 80.0),
    Group("danmaku", ("dev/frost819/newbv/danmaku/",), 80.0),
    Group("bili-subtitle", ("dev/frost819/newbv/bilisubtitle/",), 90.0),
    Group("data", ("dev/frost819/newbv/data/",), 85.0),
    Group("app ViewModel", ("dev/frost819/newbv/app/viewmodel/",), 80.0),
    Group("app 其它（UI 不在报告里）", ("dev/frost819/newbv/app/",), None),
    Group("core", ("dev/frost819/newbv/core/",), None),
    Group("danmaku-engine（收编源码）", ("com/kuaishou/akdanmaku/",), None),
]
_OTHER = Group("其它", (), None)


def _counter(package: ET.Element, kind: str) -> tuple[int, int]:
    for counter in package.findall("counter"):
        if counter.get("type") == kind:
            return int(counter.get("covered", "0")), int(counter.get("missed", "0"))
    return 0, 0


def _group_of(package_name: str) -> Group:
    for group in _GROUPS:
        if package_name.startswith(group.prefixes):
            return group
    return _OTHER


def summarize(report_path: str) -> list[tuple[Group, Totals]]:
    """按 [_GROUPS] 的定义顺序汇总，报告里没出现的分组不列出。"""
    root = ET.parse(report_path).getroot()
    rows: dict[str, tuple[Group, Totals]] = {}
    for package in root.findall("package"):
        group = _group_of(package.get("name", ""))
        if group.name not in rows:
            rows[group.name] = (group, Totals())
        totals = rows[group.name][1]
        totals.packages += 1
        covered, missed = _counter(package, "INSTRUCTION")
        branch_covered, branch_missed = _counter(package, "BRANCH")
        totals.covered += covered
        totals.missed += missed
        totals.branch_covered += branch_covered
        totals.branch_missed += branch_missed
    return [rows[group.name] for group in [*_GROUPS, _OTHER] if group.name in rows]


def _pct(covered: int, missed: int) -> str:
    total = covered + missed
    return "—" if total == 0 else f"{covered * 100 / total:.1f}%"


def render(rows: list[tuple[Group, Totals]]) -> tuple[str, list[str]]:
    lines = [
        "### 覆盖率（指令覆盖 / 分支覆盖）",
        "",
        "| 模块 | 指令覆盖 | 分支覆盖 | 目标 | 结果 |",
        "|---|---|---|---|---|",
    ]
    warnings: list[str] = []
    for group, totals in rows:
        instruction = _pct(totals.covered, totals.missed)
        branch = _pct(totals.branch_covered, totals.branch_missed)
        if group.target is None:
            verdict = "不计目标" if group is not _OTHER else "未归类"
        else:
            rate = totals.covered * 100 / max(1, totals.covered + totals.missed)
            ok = rate >= group.target
            verdict = "达标" if ok else f"⚠️ 低于目标 {group.target:.0f}%"
            if not ok:
                warnings.append(f"{group.name} 指令覆盖 {rate:.1f}%，低于 {group.target:.0f}%（{_TARGET_NOTE}）")
        lines.append(
            f"| {group.name} | {instruction} | {branch} | "
            f"{'—' if group.target is None else f'{group.target:.0f}%'} | {verdict} |"
        )
    return "\n".join(lines) + "\n", warnings


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print(__doc__, file=sys.stderr)
        return 2
    report_path = argv[1]
    summary_path = argv[2] if len(argv) > 2 else None
    try:
        rows = summarize(report_path)
    except (OSError, ET.ParseError) as error:
        print(f"读不到覆盖率报告 {report_path}：{error}", file=sys.stderr)
        return 2
    table, warnings = render(rows)
    print(table)
    for warning in warnings:
        print(f"::warning title=覆盖率低于目标::{warning}")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as summary:
            summary.write(table)
            for warning in warnings:
                summary.write(f"- ⚠️ {warning}\n")
            summary.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
