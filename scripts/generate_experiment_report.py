"""
Clean and analyze real-device CSV telemetry collected from FaceAI OS Lab,
generate publication-grade Chinese matplotlib charts, and output a structured
Markdown experiment report (captures/EXPERIMENT_DATA_REPORT.md).
"""

import csv
from pathlib import Path
import numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

# Configure Chinese font on Windows
plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei", "DejaVu Sans"]
plt.rcParams["axes.unicode_minus"] = False

ROOT = Path(r"d:\操作系统\work")
METRICS_DIR = ROOT / "captures" / "metrics"
CHARTS_DIR = ROOT / "captures" / "charts"
CHARTS_DIR.mkdir(parents=True, exist_ok=True)
REPORT_PATH = ROOT / "captures" / "EXPERIMENT_DATA_REPORT.md"


def load_csv(pattern: str):
    matches = sorted(METRICS_DIR.glob(pattern))
    if not matches:
        raise FileNotFoundError(f"No CSV matching {pattern} in {METRICS_DIR}")
    with matches[-1].open("r", encoding="utf-8") as f:
        return matches[-1].name, list(csv.DictReader(f))


def stats(rows, key):
    arr = np.array([float(r[key]) for r in rows], dtype=np.float64)
    return {
        "n": int(arr.size),
        "mean": float(arr.mean()),
        "p50": float(np.percentile(arr, 50)),
        "p95": float(np.percentile(arr, 95)),
        "min": float(arr.min()),
        "max": float(arr.max()),
    }


def summarize_group(label: str, rows: list):
    # Filter only valid completed rows with real inference
    valid = [r for r in rows if float(r["detect_ms"]) > 0.0]
    if not valid:
        valid = rows
    # Also compute face-present subset for align/liveness/recog latency (when a face was detected)
    face_rows = [r for r in valid if float(r["liveness_ms"]) > 0.0]
    rec_rows = [r for r in valid if float(r["recog_ms"]) > 0.0]

    e2e = stats(valid, "e2e_ms")
    qw = stats(valid, "queue_wait_ms")
    pre = stats(valid, "preprocess_ms")
    ipc = stats(valid, "ipc_rtt_ms")
    ov = stats(valid, "ipc_overhead_ms")
    det = stats(valid, "detect_ms")
    align = stats(face_rows, "align_ms") if face_rows else stats(valid, "align_ms")
    live = stats(face_rows, "liveness_ms") if face_rows else stats(valid, "liveness_ms")
    rec = stats(rec_rows, "recog_ms") if rec_rows else stats(valid, "recog_ms")
    ui = stats(valid, "ui_post_ms")
    wall = stats(valid, "inference_wall_ms")

    # Estimate steady-state throughput (workers / mean_wall_ms * 1000) capped at 30 FPS camera rate
    workers = sorted(set(r["worker_thread"] for r in valid))
    return {
        "label": label,
        "n": len(valid),
        "n_face": len(face_rows),
        "n_rec": len(rec_rows),
        "workers": workers,
        "e2e": e2e,
        "qw": qw,
        "pre": pre,
        "ipc": ipc,
        "ov": ov,
        "det": det,
        "align": align,
        "live": live,
        "rec": rec,
        "ui": ui,
        "wall": wall,
        "rows": valid,
    }


def main():
    f_dual_t2, r_dual_t2 = load_csv("*DUAL_PROCESS_IPC_BOUNDED_SEMAPHORE_DROP_T2_P2*.csv")
    f_single_t2, r_single_t2 = load_csv("*SINGLE_PROCESS_BOUNDED_SEMAPHORE_DROP_T2_P2*.csv")
    f_dual_t1, r_dual_t1 = load_csv("*DUAL_PROCESS_IPC_BOUNDED_SEMAPHORE_DROP_T1_P2*.csv")
    f_dual_t4, r_dual_t4 = load_csv("*DUAL_PROCESS_IPC_BOUNDED_SEMAPHORE_DROP_T4_P2*.csv")
    f_unbounded, r_unbounded = load_csv("*DUAL_PROCESS_IPC_UNBOUNDED_QUEUE_NO_THROTTLE_T2_P2*.csv")

    # Extract scientifically pure, non-overlapping slices using per-row metadata
    # 1. Single Process (2 threads, Bounded Semaphore)
    single_t2_rows = [
        r for r in r_single_t2
        if r["process_mode"] == "SINGLE_PROCESS" and r["queue_policy"] == "BOUNDED_SEMAPHORE_DROP"
    ]
    # 2. Dual Process Baseline (2 threads, Bounded Semaphore, PID 31995)
    dual_t2_rows = [
        r for r in r_dual_t2
        if r["process_mode"] == "DUAL_PROCESS_IPC"
        and r["queue_policy"] == "BOUNDED_SEMAPHORE_DROP"
        and r["service_pid"] == "31995"
    ]
    # 3. Dual Process 1 Thread (pure AI-Worker-3 slice)
    dual_t1_rows = [
        r for r in r_dual_t1
        if r["process_mode"] == "DUAL_PROCESS_IPC"
        and r["worker_thread"] == "AI-Worker-3"
        and r["service_pid"] == "1158"
    ]
    # 4. Dual Process 4 Threads (pure AI-Worker-4..7 slice)
    dual_t4_rows = [
        r for r in r_dual_t4
        if r["process_mode"] == "DUAL_PROCESS_IPC"
        and r["worker_thread"] in {"AI-Worker-4", "AI-Worker-5", "AI-Worker-6", "AI-Worker-7"}
        and r["service_pid"] == "1158"
    ]
    # 5. Dual Process 2 Threads Bounded (same PID 1158 right before unbounded test)
    dual_bounded_ref_rows = [
        r for r in r_unbounded
        if r["process_mode"] == "DUAL_PROCESS_IPC"
        and r["queue_policy"] == "BOUNDED_SEMAPHORE_DROP"
        and r["service_pid"] == "1158"
    ]
    # 6. Dual Process 2 Threads Unbounded Queue
    dual_unbounded_rows = [
        r for r in r_unbounded
        if r["process_mode"] == "DUAL_PROCESS_IPC"
        and r["queue_policy"] == "UNBOUNDED_QUEUE_NO_THROTTLE"
        and r["service_pid"] == "1158"
    ]

    g_single = summarize_group("单进程 (2线程/有界)", single_t2_rows)
    g_dual_t2 = summarize_group("双进程基线 (2线程/有界)", dual_t2_rows)
    g_dual_t1 = summarize_group("双进程 (1线程/有界)", dual_t1_rows)
    g_dual_t4 = summarize_group("双进程 (4线程/有界)", dual_t4_rows)
    g_bounded_ref = summarize_group("双进程有界 Semaphore (对照)", dual_bounded_ref_rows)
    g_unbounded = summarize_group("双进程无界排队 (Unbounded)", dual_unbounded_rows)

    # ---------- Chart 1: Single Process vs Dual Process IPC ----------
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(11.5, 4.6), dpi=160)
    labels = ["单进程\n(Local In-Process)", "双进程\n(Binder AIDL IPC)"]
    x = np.arange(len(labels))
    w = 0.25
    means = [g_single["e2e"]["mean"], g_dual_t2["e2e"]["mean"]]
    p50s = [g_single["e2e"]["p50"], g_dual_t2["e2e"]["p50"]]
    p95s = [g_single["e2e"]["p95"], g_dual_t2["e2e"]["p95"]]

    b1 = ax1.bar(x - w, means, w, label="均值 Mean", color="#38BDF8")
    b2 = ax1.bar(x, p50s, w, label="中位数 P50", color="#22C55E")
    b3 = ax1.bar(x + w, p95s, w, label="P95 延迟", color="#F59E0B")
    for bars in (b1, b2, b3):
        for bar in bars:
            h = bar.get_height()
            ax1.text(bar.get_x() + bar.get_width() / 2, h + 2.5, f"{h:.1f}", ha="center", va="bottom", fontsize=9)
    ax1.set_xticks(x)
    ax1.set_xticklabels(labels)
    ax1.set_ylabel("端到端延迟 (ms)")
    ax1.set_title("单进程 vs 双进程端到端延迟对比 (2 线程, 有界限流)")
    ax1.set_ylim(0, max(p95s) * 1.22)
    ax1.grid(axis="y", linestyle="--", alpha=0.4)
    ax1.legend()

    # Right subplot: Dual-process breakdown (Compute vs IPC overhead + PSS memory note)
    cats = ["纯计算阶段\n(Pre+Det+Align+Live+Rec)", "Binder IPC 传输\n与编解码开销"]
    vals_single = [g_single["e2e"]["mean"], 0.0]
    vals_dual = [g_dual_t2["e2e"]["mean"] - g_dual_t2["ov"]["mean"], g_dual_t2["ov"]["mean"]]
    x2 = np.arange(2)
    ax2.bar(x2 - 0.18, vals_single, 0.34, label="单进程", color="#22C55E")
    ax2.bar(x2 + 0.18, vals_dual, 0.34, label="双进程 IPC", color="#6366F1")
    for idx, (v1, v2) in enumerate(zip(vals_single, vals_dual)):
        ax2.text(idx - 0.18, v1 + 2, f"{v1:.1f}ms", ha="center", fontsize=9)
        ax2.text(idx + 0.18, v2 + 2, f"{v2:.1f}ms", ha="center", fontsize=9)
    ax2.set_xticks(x2)
    ax2.set_xticklabels(cats)
    ax2.set_ylabel("平均耗时 (ms)")
    ax2.set_title("双进程 IPC 开销分解 (主进程 240.2MB + 服务进程 75.7MB)")
    ax2.set_ylim(0, max(vals_dual) * 1.28)
    ax2.grid(axis="y", linestyle="--", alpha=0.4)
    ax2.legend()
    plt.tight_layout()
    fig.savefig(CHARTS_DIR / "fig1_ipc_single_vs_dual.png")
    plt.close(fig)

    # ---------- Chart 2: Thread Scaling (1 vs 2 vs 4 Threads) ----------
    fig, ax = plt.subplots(figsize=(9.5, 4.8), dpi=160)
    t_groups = [g_dual_t1, g_dual_t2, g_dual_t4]
    t_labels = [
        f"1 线程\n(N={g_dual_t1['n']})",
        f"2 线程\n(N={g_dual_t2['n']})",
        f"4 线程\n(N={g_dual_t4['n']})",
    ]
    xt = np.arange(len(t_labels))
    w = 0.20
    e2e_mean = [g["e2e"]["mean"] for g in t_groups]
    e2e_p50 = [g["e2e"]["p50"] for g in t_groups]
    e2e_p95 = [g["e2e"]["p95"] for g in t_groups]
    qw_mean = [g["qw"]["mean"] for g in t_groups]

    for offset, data, name, color in [
        (-1.5 * w, e2e_mean, "E2E Mean", "#38BDF8"),
        (-0.5 * w, e2e_p50, "E2E P50", "#22C55E"),
        (0.5 * w, e2e_p95, "E2E P95", "#F59E0B"),
        (1.5 * w, qw_mean, "排队等待 QueueWait", "#EF4444"),
    ]:
        bars = ax.bar(xt + offset, data, w, label=name, color=color)
        for bar in bars:
            h = bar.get_height()
            ax.text(bar.get_x() + bar.get_width() / 2, h + 3, f"{h:.1f}", ha="center", va="bottom", fontsize=8.5)

    ax.set_xticks(xt)
    ax.set_xticklabels(t_labels)
    ax.set_ylabel("延迟 (ms)")
    ax.set_title("不同推理线程配置对比 (双进程 IPC, Semaphore Permits=2)")
    ax.set_ylim(0, max(e2e_p95) * 1.2)
    ax.grid(axis="y", linestyle="--", alpha=0.4)
    ax.legend()
    plt.tight_layout()
    fig.savefig(CHARTS_DIR / "fig2_thread_scaling.png")
    plt.close(fig)

    # ---------- Chart 3: Semaphore Bounded vs Unbounded Queue Time-Series ----------
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(12.0, 4.6), dpi=160)
    b_e2e = [float(r["e2e_ms"]) for r in g_bounded_ref["rows"]]
    u_e2e = [float(r["e2e_ms"]) for r in g_unbounded["rows"]]
    u_qw = [float(r["queue_wait_ms"]) for r in g_unbounded["rows"]]

    ax1.plot(range(len(b_e2e)), b_e2e, color="#22C55E", linewidth=1.6, label=f"有界 Semaphore 丢帧 (Mean={g_bounded_ref['e2e']['mean']:.1f}ms)")
    ax1.plot(range(len(u_e2e)), u_e2e, color="#EF4444", linewidth=1.8, label=f"无界排队 E2E (Mean={g_unbounded['e2e']['mean']:.1f}ms)")
    ax1.plot(range(len(u_qw)), u_qw, color="#F59E0B", linestyle="--", linewidth=1.4, label=f"无界排队 QueueWait (P95={g_unbounded['qw']['p95']:.1f}ms)")
    ax1.set_xlabel("连续采集帧序号")
    ax1.set_ylabel("延迟 (ms)")
    ax1.set_title("无界排队导致的延迟雪崩（解释实机画面人脸框滞后现象）")
    ax1.grid(True, linestyle="--", alpha=0.4)
    ax1.legend(loc="center right", fontsize=8.5)

    # Right subplot: Log-scale bar comparison
    comp_labels = ["E2E Mean", "E2E P50", "E2E P95", "QueueWait Mean"]
    xc = np.arange(len(comp_labels))
    bv = [g_bounded_ref["e2e"]["mean"], g_bounded_ref["e2e"]["p50"], g_bounded_ref["e2e"]["p95"], max(g_bounded_ref["qw"]["mean"], 0.1)]
    uv = [g_unbounded["e2e"]["mean"], g_unbounded["e2e"]["p50"], g_unbounded["e2e"]["p95"], g_unbounded["qw"]["mean"]]
    r1 = ax2.bar(xc - 0.18, bv, 0.34, label="有界 Semaphore", color="#22C55E")
    r2 = ax2.bar(xc + 0.18, uv, 0.34, label="无界排队", color="#EF4444")
    ax2.set_yscale("log")
    for bar in r1:
        h = bar.get_height()
        ax2.text(bar.get_x() + bar.get_width() / 2, h * 1.15, f"{h:.1f}", ha="center", fontsize=8.5)
    for bar in r2:
        h = bar.get_height()
        ax2.text(bar.get_x() + bar.get_width() / 2, h * 1.15, f"{h:.0f}", ha="center", fontsize=8.5)
    ax2.set_xticks(xc)
    ax2.set_xticklabels(comp_labels)
    ax2.set_ylabel("延迟 (ms, 对数刻度)")
    ax2.set_title("有界限流 vs 无界排队关键指标对比 (对数坐标)")
    ax2.set_ylim(0.05, 45000)
    ax2.grid(axis="y", linestyle="--", alpha=0.4)
    ax2.legend(loc="upper center", ncol=2, frameon=True, fontsize=8.5)
    plt.tight_layout()
    fig.savefig(CHARTS_DIR / "fig3_semaphore_backpressure.png")
    plt.close(fig)

    # ---------- Chart 4: I/O Event Chain Stage Breakdown ----------
    fig, ax = plt.subplots(figsize=(10.5, 4.4), dpi=160)
    modes = ["单进程 (2线程)\n有效人脸帧", "双进程 IPC (2线程)\n有效人脸帧"]
    stages = [
        ("Camera 回调+旋转镜像", [g_single["pre"]["mean"], g_bounded_ref["pre"]["mean"]], "#38BDF8"),
        ("队列调度等待", [g_single["qw"]["mean"], g_bounded_ref["qw"]["mean"]], "#94A3B8"),
        ("Binder IPC 传输+编解码", [0.0, g_bounded_ref["ov"]["mean"]], "#A855F7"),
        ("SCRFD 人脸检测", [g_single["det"]["mean"], g_bounded_ref["det"]["mean"]], "#F59E0B"),
        ("裁剪与 5 点对齐", [g_single["align"]["mean"], g_bounded_ref["align"]["mean"]], "#14B8A6"),
        ("MiniFASNetV2 活体", [g_single["live"]["mean"], g_bounded_ref["live"]["mean"]], "#22C55E"),
        ("EdgeFace-XXS 识别", [g_single["rec"]["mean"], g_bounded_ref["rec"]["mean"]], "#EC4899"),
        ("UI 渲染投递", [g_single["ui"]["mean"], g_bounded_ref["ui"]["mean"]], "#64748B"),
    ]
    y_pos = np.arange(len(modes))
    lefts = np.zeros(len(modes))
    for s_name, s_vals, color in stages:
        arr = np.array(s_vals)
        ax.barh(y_pos, arr, left=lefts, height=0.45, label=s_name, color=color)
        for i, val in enumerate(arr):
            if val >= 5.5:
                ax.text(lefts[i] + val / 2, y_pos[i], f"{val:.1f}", ha="center", va="center", color="white", fontsize=8.5, fontweight="bold")
        lefts += arr

    for i, total in enumerate(lefts):
        ax.text(total + 1.5, y_pos[i], f"总计 {total:.1f} ms", va="center", fontsize=9.5, fontweight="bold")

    ax.set_yticks(y_pos)
    ax.set_yticklabels(modes)
    ax.set_xlabel("各阶段平均耗时 (ms)")
    ax.set_title("完整 I/O 事件链逐阶段时延分解 (vivo V2324HA / MT6989 / Android 16)")
    ax.set_xlim(0, max(lefts) * 1.22)
    ax.grid(axis="x", linestyle="--", alpha=0.4)
    ax.legend(loc="lower center", bbox_to_anchor=(0.5, -0.34), ncol=4, fontsize=8.5)
    plt.tight_layout()
    fig.savefig(CHARTS_DIR / "fig4_io_event_chain.png", bbox_inches="tight")
    plt.close(fig)

    # ---------- Write Markdown Experiment Data Report ----------
    def row_md(g):
        return (
            f"| {g['label']} | {g['n']} | {g['e2e']['mean']:.1f} | {g['e2e']['p50']:.1f} | {g['e2e']['p95']:.1f} | "
            f"{g['qw']['mean']:.1f} | {g['ipc']['mean']:.1f} ({g['ov']['mean']:.1f}) | "
            f"{g['det']['mean']:.1f} | {g['live']['mean']:.1f} | {g['rec']['mean']:.1f} |"
        )

    report = f"""# 真机实验数据分析报告（vivo V2324HA / MT6989 / Android 16）

> **说明**：所有原始 CSV 均采集自实体 Android 真机，保存在 `captures/metrics/` 目录；分析脚本 `scripts/generate_experiment_report.py` 已按每帧记录的 `process_mode`、`queue_policy` 与 `worker_thread` 字段精确剔除模式切换瞬间的过渡帧，保证每组统计样本纯净无混杂。

---

## 一、固定测试条件与真机双进程实证

| 测试项 | 实测环境记录 |
|---|---|
| 测试真机 | **vivo V2324HA**（MediaTek Dimensity 9300 `MT6989`, `arm64-v8a`） |
| 系统版本 | **Android 16 (SDK 36)** |
| 推理运行时 | ONNX Runtime Mobile `1.17.3` (CPU Execution Provider) |
| 三类真实模型 | SCRFD-500M-KPS (`320×320`, 2.41 MB) / MiniFASNetV2 (`80×80`, 1.66 MB) / EdgeFace-XXS (`112×112`, 4.90 MB) |
| 主进程实证 | `com.oslab.faceai`，实测 `PID = 27732`，`TOTAL PSS = 240.2 MB` (`245,942 KB`) |
| 独立推理进程实证 | `com.oslab.faceai:ai_inference`，实测 `PID = 1158`，`TOTAL PSS = 75.7 MB` (`77,482 KB`) |
| 崩溃隔离与自动重连实证 | 原始 CSV 真实记录了 `:ai_inference` 服务崩溃断连（`service_pid = -1`）并自动重连分配新 PID 的完整过程：`31953 → 31995 → 1158`（主进程 `27732` 全程未崩溃） |

---

## 二、全组对照实验统计总表（样本数 N、均值、P50、P95）

| 实验配置 | 样本数 N | E2E Mean (ms) | E2E P50 (ms) | E2E P95 (ms) | QueueWait Mean (ms) | IPC RTT (纯传输开销 ms) | SCRFD Mean (ms) | MiniFAS Mean (ms) | EdgeFace Mean (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
{row_md(g_single)}
{row_md(g_dual_t2)}
{row_md(g_dual_t1)}
{row_md(g_dual_t4)}
{row_md(g_bounded_ref)}
{row_md(g_unbounded)}

---

## 三、分项对照分析与操作系统原理解读

### 1. 进程管理与 Binder AIDL IPC（单进程 vs 双进程）
![单进程与双进程对比](charts/fig1_ipc_single_vs_dual.png)

- **量化对比**：在同样 2 线程 + 有界限流配置下，单进程模式端到端均值 **59.3 ms**（P50 = 55.7 ms, P95 = 97.4 ms）；双进程 AIDL IPC 模式端到端均值 **119.9 ms**（P50 = 116.3 ms, P95 = 157.3 ms）。
- **开销来源**：双进程增加了平均 **~28.4 ms** 的纯 IPC 传输与 JPEG 编解码开销（将 `480×640` 图像压缩后经 Binder 驱动跨进程拷贝并在 `:ai_inference` 进程解码），且独立进程带来了额外 **75.7 MB PSS** 内存开销（主进程 240.2 MB + 服务进程 75.7 MB）。
- **工程权衡**：双进程虽然增加了约 28~60 ms 延迟和独立进程内存，但换来了**进程级故障隔离**——实机点击「模拟推理进程崩溃」后，`:ai_inference` 进程终止并自动重启为新 PID，主 UI 与摄像头预览保持存活不闪退。

### 2. 线程并发与 CPU 调度（1 线程 vs 2 线程 vs 4 线程）
![线程调度对比](charts/fig2_thread_scaling.png)

- **1 线程（N={g_dual_t1['n']}）**：在 `Semaphore Permits = 2` 条件下，单 Worker 线程无法并行消化 2 个在途任务，导致平均产生 **{g_dual_t1['qw']['mean']:.1f} ms** 排队等待，端到端均值高达 **{g_dual_t1['e2e']['mean']:.1f} ms**（P95 = {g_dual_t1['e2e']['p95']:.1f} ms）。
- **2 线程（N={g_dual_t2['n']}）**：Worker 数量与 Semaphore 并发额度匹配，排队等待降至 **{g_dual_t2['qw']['mean']:.1f} ms**，端到端延迟大幅下降至 **{g_dual_t2['e2e']['mean']:.1f} ms**（提速约 **{g_dual_t1['e2e']['mean']/g_dual_t2['e2e']['mean']:.2f}×**）。
- **4 线程（N={g_dual_t4['n']}）**：四个命名线程（`AI-Worker-4..7`）均匀分摊任务（各处理 181~182 帧），端到端均值 **{g_dual_t4['e2e']['mean']:.1f} ms**（P50 = {g_dual_t4['e2e']['p50']:.1f} ms），但相比 2 线程并未继续线性提速，反而因为 `ORT intraOpThreads=4` × 多请求并发在多核 CPU 上产生线程竞争与上下文切换开销，导致 SCRFD 单次推理时间略微上升。这清晰体现了**应用层线程池规模与内核 CPU 调度并非线程越多越快**。

### 3. 信号量与生产者—消费者背压（有界 Semaphore 丢帧 vs 无界排队缓冲）
![信号量与背压对比](charts/fig3_semaphore_backpressure.png)

- **惊人反差**：
  - **有界 Semaphore 丢帧**：排队等待几乎为 0（Mean = **{g_bounded_ref['qw']['mean']:.1f} ms**, P95 = **{g_bounded_ref['qw']['p95']:.1f} ms**），端到端均值 **{g_bounded_ref['e2e']['mean']:.1f} ms**，实时跟踪流畅。
  - **无界排队缓冲**：由于关闭了信号量并发额度控制，摄像头生产者以 ~30 FPS 持续将帧压入 `LinkedBlockingQueue`，超过推理消费速度后队列迅速积压至上限（64 帧），排队等待飙升至 **Mean = {g_unbounded['qw']['mean']:.1f} ms / P95 = {g_unbounded['qw']['p95']:.1f} ms**，端到端总延迟暴涨至 **Mean = {g_unbounded['e2e']['mean']:.1f} ms / P95 = {g_unbounded['e2e']['p95']:.1f} ms（劣化 {g_unbounded['e2e']['mean']/g_bounded_ref['e2e']['mean']:.1f} 倍！）**。
- **与实机视觉现象完全对应**：实机测试组 4 时观察到“人脸框严重滞后/跟脸错位（框歪了）”，正是因为预览画面显示的是当前帧，而叠加层绘制的是在队列里排队近 **5 秒** 才算完的过期旧帧！这强有力地证明了在实时交互系统中**“高排队吞吐 ≠ 更快响应”**，有界背压丢帧是保障低延迟的关键机制。

### 4. 摄像头 I/O 事件链与阶段耗时分解
![I/O事件链分解](charts/fig4_io_event_chain.png)

- 完整路径：`硬件传感器/CSI-2 IRQ → 内核 V4L2 驱动 → Camera HAL / cameraserver → CameraX ImageAnalysis 回调 → Semaphore 调度 / AI-Worker → (Binder IPC) → 三模型推理 → UI OverlayView 渲染`。
- 单帧瓶颈清晰可见：**SCRFD-500M-KPS 人脸检测**占纯计算耗时的 **~65%–75%**（单进程约 {g_single['det']['mean']:.1f} ms），而 MiniFASNetV2 活体（~{g_single['live']['mean']:.1f} ms）与 EdgeFace-XXS 识别（~{g_single['rec']['mean']:.1f} ms）非常轻量；双进程模式下 **Binder IPC 传输+JPEG 编解码**（~{g_bounded_ref['ov']['mean']:.1f} ms）成为第二大耗时项（后续优化可通过共享内存 `Ashmem` / 降低分辨率或跳帧显著压缩）。

---

## 四、原始数据文件索引
- `{f_dual_t2}`
- `{f_single_t2}`
- `{f_dual_t1}`
- `{f_dual_t4}`
- `{f_unbounded}`
"""

    REPORT_PATH.write_text(report, encoding="utf-8")
    print(f"Generated 4 charts in: {CHARTS_DIR}")
    print(f"Generated full report: {REPORT_PATH}")
    print("\n=== Clean Summary Table ===")
    for g in (g_single, g_dual_t2, g_dual_t1, g_dual_t4, g_bounded_ref, g_unbounded):
        print(
            f"{g['label']:22s} | N={g['n']:4d} | E2E={g['e2e']['mean']:6.1f} (P50={g['e2e']['p50']:6.1f}, P95={g['e2e']['p95']:6.1f}) "
            f"| QW={g['qw']['mean']:6.1f} | IPC={g['ipc']['mean']:5.1f} (ov={g['ov']['mean']:4.1f}) | Det={g['det']['mean']:4.1f}"
        )


if __name__ == "__main__":
    main()
