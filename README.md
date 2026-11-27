# FaceAI OS Lab — 基于 Android 平台的轻量化 AI 模型部署与操作系统核心机制综合实验

本工程为《操作系统》综合实验课程项目，完整实现了离线运行的原生 Android 应用（Kotlin + CameraX + ONNX Runtime Mobile），将**三类真实深度学习模型**（SCRFD-500M-KPS、EdgeFace-XXS、MiniFASNetV2）与**Android/Linux 操作系统核心机制**（双进程 Binder AIDL IPC、多线程并发与线程池调度、Semaphore 生产者—消费者背压控制、中断驱动 I/O 事件链与 Trace 埋点）深度融合。

---

## 一、环境要求与版本记录

| 项目 | 版本 / 路径 |
|---|---|
| JDK | Eclipse Temurin OpenJDK 17 (`D:\Android\jdk-17`) |
| Android SDK | `compileSdk = 34`, `targetSdk = 34`, `minSdk = 26`, Build Tools `34.0.0` (`D:\Android\sdk`) |
| Gradle / AGP / Kotlin | Gradle `8.5` / AGP `8.2.2` / Kotlin `1.9.22` |
| 摄像头框架 | AndroidX CameraX `1.3.2`（强制使用前置摄像头 `DEFAULT_FRONT_CAMERA`） |
| 推理框架 | ONNX Runtime Android `1.17.3` (`com.microsoft.onnxruntime:onnxruntime-android`) |
| 模型转换环境 | Python `3.11.2`, PyTorch `2.5.1+cpu`, `timm`, `onnx 1.21.0`, `onnxruntime 1.26.0` |

---

## 二、三类真实深度学习模型说明与一致性验证

所有模型均来自实验指导书指定的官方开源仓库，转换脚本位于 `model_scripts/export_and_verify_models.py`：

| 功能 | 模型 | 官方来源 | ONNX 体积 | 输入张量与预处理 | PyTorch vs ORT 一致性 |
|---|---|---|---:|---|---|
| 人脸检测 + 5 关键点 | **SCRFD-500M-KPS** | InsightFace `v0.7/buffalo_sc` (`det_500m.onnx`) | 2.41 MB | `[1,3,320,320]` RGB, Letterbox, `(x-127.5)/128.0` | 官方原版 ONNX（动态输出维清理） |
| 活体检测 (PAD) | **MiniFASNetV2** | Minivision `Silent-Face-Anti-Spoofing` (`2.7_80x80_MiniFASNetV2.pth`) | 1.66 MB | `[1,3,80,80]` **BGR**, `scale=2.7` 裁剪, `[0,255]` float32 | `max_abs_diff = 7.15e-07` |
| 身份特征提取 | **EdgeFace-XXS** | Idiap `otroshi/edgeface` (`edgeface_xxs.pt`) | 4.90 MB | `[1,3,112,112]` RGB, 5 点 Umeyama 仿射对齐, `(x/255-0.5)/0.5` | `max_abs_diff = 1.04e-06`, `cos_sim = 1.0000000` |

### 流水线次序设计依据（先活体、后识别）
完整流水线为：
`前置摄像头采集 → SCRFD-500M-KPS 人脸检测 → 2.7x 裁剪 & 5 点对齐 → MiniFASNetV2 活体检测 → EdgeFace-XXS 身份识别 → UI 结果展示`

- **安全性**：在身份匹配之前拦截照片/屏幕翻拍攻击，防止攻击样本触发身份识别。
- **性能**：MiniFASNetV2 输入仅 `80×80`（1.66 MB），计算开销远小于 EdgeFace-XXS（`112×112`, 4.90 MB）；活体未通过时可跳过识别节省算力（在「OS 监控」页也支持开关“攻击样本仍继续执行识别”以便对照演示）。

---

## 三、操作系统核心机制与源码定位（答辩速查）

| 操作系统机制 | 实现位置 | 核心说明 |
|---|---|---|
| **独立推理进程声明** | `app/src/main/AndroidManifest.xml` (`android:process=":ai_inference"`) | 主进程 `com.oslab.faceai` 负责 UI/CameraX，独立服务进程 `:ai_inference` 负责三模型推理与故障隔离 |
| **Binder AIDL IPC 接口** | `app/src/main/aidl/com/oslab/faceai/ipc/IAiInferenceService.aidl` | 定义 `runPipeline`、`getServiceStatus`、`configureRuntime`、`triggerSimulatedCrash` |
| **远端服务与模拟崩溃** | `app/src/main/java/com/oslab/faceai/ipc/AiInferenceService.kt` | 运行于 `:ai_inference` 进程，`triggerSimulatedCrash()` 调用 `Process.killProcess(Process.myPid())` 真实终止服务进程 |
| **IPC 客户端、断连检测与重连** | `app/src/main/java/com/oslab/faceai/ipc/AiInferenceClient.kt` | 支持**单进程 / 双进程**实时切换；注册 `IBinder.DeathRecipient`、3s 超时控制、指数退避自动重连及逐请求日志 |
| **多角色线程与线程池调度** | `CameraPipelineController.kt` (`CameraX-Analyzer-1`), `SemaphoreFrameScheduler.kt` (`AI-Worker-1..N`) | 严格区分 UI 主线程、摄像头帧分析线程与 AI 推理线程池（支持 `1 / 2 / 4` 线程动态切换），禁止在 UI 主线程推理 |
| **Semaphore 信号量与背压控制** | `app/src/main/java/com/oslab/faceai/os/SemaphoreFrameScheduler.kt` | 摄像头为生产者、AI 线程为消费者；使用真实 `java.util.concurrent.Semaphore` 进行线程级有界并发额度管理，异常/超时路径均在 `finally` 中 `release()`；支持与无界队列对比。*注：Java Semaphore 为进程内线程同步，跨进程协调由 Binder 完成。* |
| **中断驱动 I/O 事件链与 Trace** | `CameraPipelineController.kt`, `FacePipelineEngine.kt`, `OverlayView.kt`, `OsMetricsCollector.kt` | 对回调、入队、IPC、三模型推理、UI 渲染全链路打高精度时间戳与 `android.os.Trace.beginSection/endSection` 埋点；支持导出原始 CSV 并配合 Perfetto 观测内核 `sched_switch/sched_waking` 与应用回调 |
| **OS 监控与实验面板** | `app/src/main/java/com/oslab/faceai/ui/MainActivity.kt` & `view_os_monitor.xml` | 实时展示双进程 PID/PSS、IPC 时延与日志、线程表、Semaphore 许可与丢帧率、逐阶段 I/O 时序及 CSV 导出 |

---

## 四、编译、安装与真机实验采集步骤

### 1. 命令行编译调试版 APK 与单元测试
```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build_apk.ps1
```
> 注：在 Windows 中文路径下，Android SDK 自带的原生 `aidl.exe` 会将 GBK 编码路径写入 `.d` 依赖文件导致 Gradle UTF-8 解析报错；`scripts/build_apk.ps1` 会自动通过纯 ASCII NTFS Junction (`D:\Android\faceai_build`) 编译并在本工程输出 APK。
编译产物路径：`app/build/outputs/apk/debug/app-debug.apk`

### 2. 连接 Android 真机一键安装、核验双进程与拉取 CSV 数据
手机开启「开发者选项 → USB 调试」并连接电脑后运行：
```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\install_and_collect.ps1
```
脚本将自动完成：安装 APK、启动应用、验证 `com.oslab.faceai` 与 `com.oslab.faceai:ai_inference` 两个独立 PID 及其内存 PSS、拉取 App 导出的 CSV 原始数据并自动输出 `N / Mean / P50 / P95` 统计表。

### 3. 采集 Perfetto 系统 Trace（用于线程唤醒/调度/Binder 证据）
```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\capture_perfetto.ps1 -DurationSeconds 10
```
采集完成后打开 [https://ui.perfetto.dev](https://ui.perfetto.dev) 加载 `captures/perfetto_traces/*.pftrace`。

---

## 五、已知限制与合规说明

1. **离线隐私合规**：注册人脸需经用户明确勾选知情同意，仅在设备本地存储 512 维特征向量，支持随时单个删除或全部清空。
2. **活体检测局限性**：MiniFASNetV2 在极端暗光、强逆光、高刷新率 OLED 近距离翻拍或戴口罩遮挡场景下可能存在误判，真机测试时应在报告中保留误判样例并分析原因。
3. **中断观测边界**：普通 Android 用户态 App 不能直接编写硬件中断服务程序（ISR），也不能保证读取底层硬件 IRQ 轨迹；本工程通过 CameraX 回调时间戳、`android.os.Trace` 埋点及 Perfetto 系统跟踪展示可观测的 I/O 回调与线程唤醒路径。
