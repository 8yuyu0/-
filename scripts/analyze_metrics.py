"""
Summarize raw per-frame CSV logs exported by FaceAI OS Lab (N, Mean, P50, P95).
Usage:
    python scripts/analyze_metrics.py captures/metrics
"""

import csv
import sys
from pathlib import Path
import numpy as np


def summarize_csv(path: Path):
    rows = []
    with path.open("r", encoding="utf-8") as f:
        reader = csv.DictReader(f)
        for r in reader:
            rows.append(r)
    if not rows:
        print(f"[EMPTY] {path.name}")
        return

    cols = [
        ("e2e_ms", "E2E(ms)"),
        ("preprocess_ms", "Preproc(ms)"),
        ("queue_wait_ms", "QueueWait(ms)"),
        ("ipc_rtt_ms", "IPC_RTT(ms)"),
        ("ipc_overhead_ms", "IPC_Ov(ms)"),
        ("detect_ms", "SCRFD(ms)"),
        ("align_ms", "Align(ms)"),
        ("liveness_ms", "MiniFAS(ms)"),
        ("recog_ms", "EdgeFace(ms)"),
    ]

    first = rows[0]
    print(f"\n### File: {path.name}")
    print(
        f"- Samples (N): **{len(rows)}** | Mode: `{first.get('process_mode')}` | "
        f"Queue: `{first.get('queue_policy')}` | ClientPID: `{first.get('client_pid')}` | ServicePID: `{first.get('service_pid')}`"
    )
    print("\n| Metric | Mean | P50 | P95 | Min | Max |")
    print("|---|---:|---:|---:|---:|---:|")
    for key, label in cols:
        vals = np.array([float(r[key]) for r in rows if r.get(key)], dtype=np.float64)
        if vals.size == 0:
            continue
        print(
            f"| {label} | {vals.mean():.2f} | {np.percentile(vals, 50):.2f} | "
            f"{np.percentile(vals, 95):.2f} | {vals.min():.2f} | {vals.max():.2f} |"
        )


def main():
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("captures/metrics")
    if target.is_file():
        summarize_csv(target)
    elif target.is_dir():
        files = sorted(target.glob("*.csv"))
        if not files:
            print(f"No CSV files found in {target}")
            return
        for p in files:
            summarize_csv(p)
    else:
        print(f"Path not found: {target}")


if __name__ == "__main__":
    main()
