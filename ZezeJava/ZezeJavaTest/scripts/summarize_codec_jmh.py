#!/usr/bin/env python3
"""Summarize cross-framework codec JMH JSON outputs with wire-size & alloc amplification.

Usage:
    python scripts/summarize_codec_jmh.py \
        --wire-sizes bench-results/codec-wire-sizes.json \
        bench-results/jmh-codec-move.json \
        bench-results/jmh-codec-send-fixed.json \
        bench-results/jmh-codec-send-mixed.json \
        bench-results/jmh-codec-playerdata.json
"""

from __future__ import annotations

import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path
from typing import Any


def detect_framework(method: str) -> str | None:
    lower = method.lower()
    if "zeze" in lower:
        return "zeze"
    if "protobuf" in lower:
        return "protobuf"
    if "flatbuffers" in lower or "flatbuffer" in lower:
        return "flatbuffers"
    return None


def wire_bytes_for(
    wire_sizes: dict[str, Any],
    bench_class: str,
    params: dict[str, str],
    method: str,
) -> float | None:
    fw = detect_framework(method)
    if fw is None:
        return None
    short = bench_class.rsplit(".", 1)[-1]
    if short == "MoveCodecBench":
        key = "Move"
    elif short == "SendBinaryCodecBench":
        size = params.get("size")
        if size is None:
            return None
        key = f"Send:{size}"
    elif short == "SendMixedCodecBench":
        dist = params.get("distribution")
        if dist is None:
            return None
        key = f"SendMixed:{dist}"
    elif short == "PlayerDataCodecBench":
        scale = params.get("scale")
        if scale is None:
            return None
        key = f"PlayerData:{scale}"
    else:
        return None
    entry = wire_sizes.get(key)
    if not isinstance(entry, dict):
        return None
    val = entry.get(fw)
    return float(val) if isinstance(val, (int, float)) else None


def fmt_num(val: float | None, digits: int = 2) -> str:
    if val is None:
        return "-"
    if val >= 100_000:
        return f"{val:,.0f}"
    if val >= 100:
        return f"{val:,.{min(digits, 1)}f}"
    return f"{val:,.{digits}f}"


def fmt_ops(mode: str, score: float, unit: str) -> float:
    if mode == "thrpt":
        return score
    if mode == "avgt":
        u = unit.strip().lower()
        if u == "ns/op":
            return 1e9 / score if score > 0 else 0.0
        if u in ("us/op", "µs/op"):
            return 1e6 / score if score > 0 else 0.0
        if u == "ms/op":
            return 1e3 / score if score > 0 else 0.0
        if u == "s/op":
            return 1.0 / score if score > 0 else 0.0
    return 0.0


def fmt_ns(mode: str, score: float, score_err: float | None, unit: str) -> tuple[float, float | None]:
    if mode == "avgt":
        u = unit.strip().lower()
        mul = 1.0
        if u in ("us/op", "µs/op"):
            mul = 1e3
        elif u == "ms/op":
            mul = 1e6
        elif u == "s/op":
            mul = 1e9
        return score * mul, (score_err * mul if score_err is not None else None)
    if mode == "thrpt" and score > 0:
        ns = 1e9 / score
        return ns, None
    return score, score_err


def main() -> int:
    parser = argparse.ArgumentParser(description="Summarize cross-framework codec JMH JSON files.")
    parser.add_argument("--wire-sizes", type=Path, help="Path to codec-wire-sizes.json")
    parser.add_argument("--output", type=Path, help="Optional Markdown output file")
    parser.add_argument("inputs", nargs="+", type=Path, help="JMH JSON files")
    args = parser.parse_args()

    wire_sizes: dict[str, Any] = {}
    if args.wire_sizes and args.wire_sizes.is_file():
        wire_sizes = json.loads(args.wire_sizes.read_text(encoding="utf-8"))

    groups: dict[tuple[str, tuple[tuple[str, str], ...]], list[dict[str, Any]]] = defaultdict(list)
    meta_lines: list[str] = []
    seen_meta = set()

    for path in args.inputs:
        data = json.loads(path.read_text(encoding="utf-8-sig"))
        for row in data:
            bench = row["benchmark"]
            bench_class, method = bench.rsplit(".", 1)
            params = row.get("params", {}) or {}
            param_key = tuple(sorted((str(k), str(v)) for k, v in params.items()))
            meta = (
                row.get("jdkVersion"),
                row.get("vmName"),
                row.get("forks"),
                row.get("warmupIterations"),
                row.get("warmupTime"),
                row.get("measurementIterations"),
                row.get("measurementTime"),
                " ".join(row.get("jvmArgs", [])),
            )
            if meta not in seen_meta:
                seen_meta.add(meta)
                meta_lines.append(
                    f"- JDK {meta[0]} ({meta[1]}), forks={meta[2]}, "
                    f"warmup={meta[3]}×{meta[4]}, measure={meta[5]}×{meta[6]}, jvmArgs=`{meta[7]}`"
                )
            groups[(bench_class, param_key)].append({**row, "_method": method, "_class": bench_class, "_params": params})

    out: list[str] = ["# 跨框架序列化 JMH 基准汇总", ""]
    if meta_lines:
        out.append("## 运行环境")
        out.extend(meta_lines)
        out.append("")

    for (bench_class, param_key), rows in groups.items():
        short_class = bench_class.rsplit(".", 1)[-1]
        param_str = ", ".join(f"{k}={v}" for k, v in param_key) if param_key else "default"
        out.append(f"## {short_class} (`{param_str}`)")
        out.append("")
        out.append("| 方法 | ns/op | ±99.9% CI | ops/s | B/op | Wire B | 分配放大倍数 |")
        out.append("|---|---:|---:|---:|---:|---:|---:|")

        rows_sorted = sorted(rows, key=lambda r: r["_method"])
        for row in rows_sorted:
            method = row["_method"]
            mode = row.get("mode", "avgt")
            pm = row.get("primaryMetric", {})
            score = float(pm.get("score", 0.0))
            raw_err = pm.get("scoreError")
            score_err = float(raw_err) if isinstance(raw_err, (int, float)) and raw_err == raw_err else None
            unit = pm.get("scoreUnit", "ns/op")
            ns, ns_err = fmt_ns(mode, score, score_err, unit)
            ops = fmt_ops(mode, score, unit)

            sm = row.get("secondaryMetrics", {}) or {}
            alloc_metric = sm.get("gc.alloc.rate.norm")
            b_op: float | None = None
            if isinstance(alloc_metric, dict):
                raw_b = alloc_metric.get("score")
                if isinstance(raw_b, (int, float)) and raw_b == raw_b:
                    b_op = float(raw_b)

            wb = wire_bytes_for(wire_sizes, bench_class, row["_params"], method)
            amp: float | None = None
            if b_op is not None and wb is not None and wb > 0 and not method.startswith("decode"):
                amp = b_op / wb

            err_str = f"±{fmt_num(ns_err)}" if ns_err is not None else "-"
            wb_str = fmt_num(wb, 1) if (wb is not None and wb != int(wb)) else (f"{int(wb)}" if wb is not None else "-")
            amp_str = f"{amp:.2f}×" if amp is not None else "-"
            out.append(
                f"| `{method}` | {fmt_num(ns)} | {err_str} | {fmt_num(ops, 0)} | "
                f"{fmt_num(b_op, 1)} | {wb_str} | {amp_str} |"
            )
        out.append("")

    text = "\n".join(out)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(text + "\n", encoding="utf-8")
        print(f"Wrote summary to {args.output}")
    else:
        print(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
