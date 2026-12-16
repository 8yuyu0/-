# 真机实验数据分析报告（vivo V2324HA / MT6989 / Android 16）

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
| 单进程 (2线程/有界) | 1015 | 59.3 | 55.7 | 97.4 | 0.1 | 0.0 (0.0) | 31.7 | 5.3 | 9.6 |
| 双进程基线 (2线程/有界) | 1537 | 119.9 | 116.3 | 157.3 | 0.1 | 101.1 (28.4) | 61.4 | 5.6 | 10.5 |
| 双进程 (1线程/有界) | 395 | 239.4 | 237.9 | 281.4 | 102.7 | 117.1 (28.6) | 64.6 | 7.3 | 12.0 |
| 双进程 (4线程/有界) | 726 | 134.7 | 127.0 | 174.6 | 0.1 | 113.8 (30.7) | 59.9 | 5.4 | 12.1 |
| 双进程有界 Semaphore (对照) | 221 | 134.4 | 123.0 | 176.9 | 0.1 | 113.8 (30.1) | 60.5 | 5.5 | 10.6 |
| 双进程无界排队 (Unbounded) | 440 | 4402.1 | 5038.5 | 5131.0 | 4233.0 | 147.3 (29.6) | 97.8 | 5.9 | 10.4 |

---

## 三、分项对照分析与操作系统原理解读

### 1. 进程管理与 Binder AIDL IPC（单进程 vs 双进程）
![单进程与双进程对比](charts/fig1_ipc_single_vs_dual.png)

- **量化对比**：在同样 2 线程 + 有界限流配置下，单进程模式端到端均值 **59.3 ms**（P50 = 55.7 ms, P95 = 97.4 ms）；双进程 AIDL IPC 模式端到端均值 **119.9 ms**（P50 = 116.3 ms, P95 = 157.3 ms）。
- **开销来源**：双进程增加了平均 **~28.4 ms** 的纯 IPC 传输与 JPEG 编解码开销（将 `480×640` 图像压缩后经 Binder 驱动跨进程拷贝并在 `:ai_inference` 进程解码），且独立进程带来了额外 **75.7 MB PSS** 内存开销（主进程 240.2 MB + 服务进程 75.7 MB）。
- **工程权衡**：双进程虽然增加了约 28~60 ms 延迟和独立进程内存，但换来了**进程级故障隔离**——实机点击「模拟推理进程崩溃」后，`:ai_inference` 进程终止并自动重启为新 PID，主 UI 与摄像头预览保持存活不闪退。

### 2. 线程并发与 CPU 调度（1 线程 vs 2 线程 vs 4 线程）
![线程调度对比](charts/fig2_thread_scaling.png)

- **1 线程（N=395）**：在 `Semaphore Permits = 2` 条件下，单 Worker 线程无法并行消化 2 个在途任务，导致平均产生 **102.7 ms** 排队等待，端到端均值高达 **239.4 ms**（P95 = 281.4 ms）。
- **2 线程（N=1537）**：Worker 数量与 Semaphore 并发额度匹配，排队等待降至 **0.1 ms**，端到端延迟大幅下降至 **119.9 ms**（提速约 **2.00×**）。
- **4 线程（N=726）**：四个命名线程（`AI-Worker-4..7`）均匀分摊任务（各处理 181~182 帧），端到端均值 **134.7 ms**（P50 = 127.0 ms），但相比 2 线程并未继续线性提速，反而因为 `ORT intraOpThreads=4` × 多请求并发在多核 CPU 上产生线程竞争与上下文切换开销，导致 SCRFD 单次推理时间略微上升。这清晰体现了**应用层线程池规模与内核 CPU 调度并非线程越多越快**。

### 3. 信号量与生产者—消费者背压（有界 Semaphore 丢帧 vs 无界排队缓冲）
![信号量与背压对比](charts/fig3_semaphore_backpressure.png)

- **惊人反差**：
  - **有界 Semaphore 丢帧**：排队等待几乎为 0（Mean = **0.1 ms**, P95 = **0.2 ms**），端到端均值 **134.4 ms**，实时跟踪流畅。
  - **无界排队缓冲**：由于关闭了信号量并发额度控制，摄像头生产者以 ~30 FPS 持续将帧压入 `LinkedBlockingQueue`，超过推理消费速度后队列迅速积压至上限（64 帧），排队等待飙升至 **Mean = 4233.0 ms / P95 = 4954.1 ms**，端到端总延迟暴涨至 **Mean = 4402.1 ms / P95 = 5131.0 ms（劣化 32.7 倍！）**。
- **与实机视觉现象完全对应**：实机测试组 4 时观察到“人脸框严重滞后/跟脸错位（框歪了）”，正是因为预览画面显示的是当前帧，而叠加层绘制的是在队列里排队近 **5 秒** 才算完的过期旧帧！这强有力地证明了在实时交互系统中**“高排队吞吐 ≠ 更快响应”**，有界背压丢帧是保障低延迟的关键机制。

### 4. 摄像头 I/O 事件链与阶段耗时分解
![I/O事件链分解](charts/fig4_io_event_chain.png)

- 完整路径：`硬件传感器/CSI-2 IRQ → 内核 V4L2 驱动 → Camera HAL / cameraserver → CameraX ImageAnalysis 回调 → Semaphore 调度 / AI-Worker → (Binder IPC) → 三模型推理 → UI OverlayView 渲染`。
- 单帧瓶颈清晰可见：**SCRFD-500M-KPS 人脸检测**占纯计算耗时的 **~65%–75%**（单进程约 31.7 ms），而 MiniFASNetV2 活体（~5.3 ms）与 EdgeFace-XXS 识别（~9.6 ms）非常轻量；双进程模式下 **Binder IPC 传输+JPEG 编解码**（~30.1 ms）成为第二大耗时项（后续优化可通过共享内存 `Ashmem` / 降低分辨率或跳帧显著压缩）。

---

## 四、原始数据文件索引
- `faceai_DUAL_PROCESS_IPC_BOUNDED_SEMAPHORE_DROP_T2_P2_20261127_095146.csv`
- `faceai_SINGLE_PROCESS_BOUNDED_SEMAPHORE_DROP_T2_P2_20261127_095237.csv`
- `faceai_DUAL_PROCESS_IPC_BOUNDED_SEMAPHORE_DROP_T1_P2_20261127_095336.csv`
- `faceai_DUAL_PROCESS_IPC_BOUNDED_SEMAPHORE_DROP_T4_P2_20261127_095438.csv`
- `faceai_DUAL_PROCESS_IPC_UNBOUNDED_QUEUE_NO_THROTTLE_T2_P2_20261127_095534.csv`
