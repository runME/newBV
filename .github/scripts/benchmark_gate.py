#!/usr/bin/env python3
"""Macrobenchmark 回归门禁。

读取 :benchmark 模块在 Gradle Managed Device 上产出的 benchmarkData.json，逐个指标对照
.github/benchmark-baseline.json：

- 本次值 > 基线 × (1 + tolerance) 判为回归，退出码 1，并把对比表追加到 --summary 指向的文件
  （CI 里传 $GITHUB_STEP_SUMMARY）
- --update-baseline：把本次结果写成新基线（workflow_dispatch 的 update_baseline=true 走这里）
- 基线文件或其中的 metrics 为空：只打印结果并给 ::warning::，退出 0。
  首次要手动跑一次 update_baseline=true 生成基线，之后才有门禁

用法：
    benchmark_gate.py <结果目录或 json 文件> <基线 json> [--summary 文件] [--update-baseline]

结果 JSON 是 Macrobenchmark 的格式：每个文件一个 context + benchmarks[]，
指标在 metrics（取 median）或 sampledMetrics（取 P50）里。键名用「测试名/指标名」。

滚动基准例外：托管设备的 Perfetto 不产出帧数据，ScrollBenchmark 自己把每轮的 `dumpsys gfxinfo` 文本
存成 `<测试名>_iterNNN_gfxinfo.txt`，这里解析出卡顿率和 50/90/95 分位帧耗时（各轮取中位数），
指标名分别是 jankyFramePercent / frameP50Ms / frameP90Ms / frameP95Ms；总帧数 framesRendered 只做参考。
"""

from __future__ import annotations

import json
import re
import statistics
import sys
from pathlib import Path

# 只看带 Baseline Profile 的那组：对照组WithoutProfile 不代表用户拿到的编译结果
GATED_TEST_PREFIXES = ("coldStartupWithProfile", "homeFeedScroll")
# gfxinfo 文本里进门禁的指标；framesRendered 多少取决于动画多不多，不是回归信号
GFXINFO_GATED_METRICS = ("jankyFramePercent", "frameP50Ms", "frameP90Ms", "frameP95Ms")
GFXINFO_FILE = re.compile(r"^(?P<test>.+)_iter\d+_gfxinfo\.txt$")
GFXINFO_LINE = re.compile(r"^\s*(?P<key>Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile):\s*(?P<value>[\d.]+)")
DEFAULT_TOLERANCE = 0.25


def parse_gfxinfo(text: str) -> dict[str, float]:
    """从一份 `dumpsys gfxinfo <pkg>` 输出里取汇总指标。"""
    out: dict[str, float] = {}
    for line in text.splitlines():
        match = GFXINFO_LINE.match(line)
        if not match:
            continue
        key, value = match.group("key"), float(match.group("value"))
        if key == "Total frames rendered":
            out["framesRendered"] = value
        elif key == "Janky frames":
            # 行尾括号里是百分比：Janky frames: 6 (5.17%)
            percent = re.search(r"\(([\d.]+)%\)", line)
            out["jankyFramePercent"] = float(percent.group(1)) if percent else 0.0
        elif key == "50th percentile":
            out["frameP50Ms"] = value
        elif key == "90th percentile":
            out["frameP90Ms"] = value
        elif key == "95th percentile":
            out["frameP95Ms"] = value
        elif key == "99th percentile":
            out["frameP99Ms"] = value
    return out


def load_gfxinfo_results(path: Path) -> dict[str, list[dict[str, float]]]:
    """按测试名归并各轮的 gfxinfo 指标。"""
    files = sorted(path.rglob("*_gfxinfo.txt")) if path.is_dir() else []
    runs: dict[str, list[dict[str, float]]] = {}
    for file in files:
        match = GFXINFO_FILE.match(file.name)
        if not match:
            continue
        try:
            metrics = parse_gfxinfo(file.read_text(encoding="utf-8", errors="replace"))
        except OSError as error:
            print(f"::warning::跳过读不出来的 gfxinfo 文件 {file}: {error}")
            continue
        if metrics:
            runs.setdefault(match.group("test"), []).append(metrics)
    return runs


def load_results(path: Path) -> dict[str, float]:
    """汇总所有 json 里的指标，键 = 测试名/指标名，值 = median（采样指标用 P50）。"""
    files = sorted(path.rglob("*.json")) if path.is_dir() else [path]
    values: dict[str, float] = {}
    for file in files:
        try:
            data = json.loads(file.read_text(encoding="utf-8"))
        except (OSError, ValueError) as error:
            print(f"::warning::跳过读不出来的结果文件 {file}: {error}")
            continue
        for benchmark in data.get("benchmarks", []):
            name = benchmark.get("name") or benchmark.get("className", "?")
            metrics = benchmark.get("metrics", {}) or {}
            sampled = benchmark.get("sampledMetrics", {}) or {}
            for metric, stats in metrics.items():
                if isinstance(stats, dict) and "median" in stats:
                    values[f"{name}/{metric}"] = float(stats["median"])
            for metric, stats in sampled.items():
                if isinstance(stats, dict) and "P50" in stats:
                    values[f"{name}/{metric}"] = float(stats["P50"])
    # 滚动基准的帧指标在 gfxinfo 文本里：各轮取中位数
    for test, runs in load_gfxinfo_results(path).items():
        for metric in runs[0]:
            samples = [run[metric] for run in runs if metric in run]
            if samples:
                values[f"{test}/{metric}"] = statistics.median(samples)
    return values


def gated(values: dict[str, float]) -> dict[str, float]:
    """进门禁的指标：启动基准里带 profile 的那组，以及滚动基准里 gfxinfo 的几项。"""
    out = {}
    for key, value in values.items():
        if key.startswith("coldStartupWithProfile"):
            out[key] = value
        elif key.startswith("homeFeedScroll") and key.split("/", 1)[1] in GFXINFO_GATED_METRICS:
            out[key] = value
    return out


def main(argv: list[str]) -> int:
    args = list(argv[1:])
    update_baseline = "--update-baseline" in args
    args = [a for a in args if a != "--update-baseline"]
    summary: Path | None = None
    if "--summary" in args:
        index = args.index("--summary")
        summary = Path(args[index + 1])
        del args[index : index + 2]
    if len(args) != 2:
        print(__doc__)
        return 2
    result_path, baseline_path = Path(args[0]), Path(args[1])

    values = gated(load_results(result_path))
    if not values:
        print("::error::没找到任何 Macrobenchmark 指标：结果目录里没有 benchmarkData.json，或测试没跑完")
        return 1

    baseline: dict = {}
    if baseline_path.exists():
        try:
            baseline = json.loads(baseline_path.read_text(encoding="utf-8"))
        except ValueError as error:
            print(f"::error::基线文件 {baseline_path} 不是合法 JSON: {error}")
            return 1
    tolerance = float(baseline.get("tolerance", DEFAULT_TOLERANCE))
    base_metrics: dict[str, float] = baseline.get("metrics", {}) or {}

    if update_baseline or not base_metrics:
        new_baseline = {
            "_comment": (
                "Macrobenchmark 基线：Gradle Managed Device pixel2api34（aosp API 34 x86_64），"
                "由 benchmark_gate.py --update-baseline 生成。托管机噪声大，tolerance 不要低于 0.2；"
                "对照组 coldStartupWithoutProfile 不进门禁，只做参考"
            ),
            "tolerance": tolerance,
            "metrics": {k: round(v, 3) for k, v in sorted(values.items())},
            "reference": {
                k: round(v, 3)
                for k, v in sorted(load_results(result_path).items())
                if not k.startswith(GATED_TEST_PREFIXES)
            },
        }
        baseline_path.write_text(json.dumps(new_baseline, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        action = "已更新" if update_baseline else "首次生成"
        print(f"{action}基线 {baseline_path}（{len(values)} 个门禁指标）")
        return 0

    regressions: list[tuple[str, float, float, float]] = []
    rows: list[str] = []
    rows.append("| 指标 | 基线 | 本次 | 变化 |")
    rows.append("|---|---:|---:|---:|")
    for key in sorted(base_metrics):
        base = float(base_metrics[key])
        if key not in values:
            print(f"::error::本次结果里没有指标 {key}：基准测试是不是改名或没跑完？")
            return 1
        current = values[key]
        delta = (current - base) / base if base else 0.0
        marker = " ❌" if current > base * (1 + tolerance) else ""
        rows.append(f"| {key} | {base:.3f} | {current:.3f} | {delta:+.1%}{marker} |")
        if current > base * (1 + tolerance):
            regressions.append((key, base, current, delta))
    for key in sorted(set(values) - set(base_metrics)):
        rows.append(f"| {key} | – | {values[key]:.3f} | 新增，未入门禁 |")

    table = "\n".join(rows)
    print(table)
    if summary:
        with summary.open("a", encoding="utf-8") as handle:
            handle.write(f"## Macrobenchmark vs 基线（容差 {tolerance:.0%}）\n\n{table}\n")

    if regressions:
        for key, base, current, delta in regressions:
            print(f"::error::性能回归 {key}: 基线 {base:.3f} → 本次 {current:.3f}（{delta:+.1%}，超过 {tolerance:.0%} 容差）")
        return 1
    print(f"没有超过 {tolerance:.0%} 容差的回归")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
