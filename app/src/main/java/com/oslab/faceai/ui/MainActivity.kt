package com.oslab.faceai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.CheckBox
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.textfield.TextInputEditText
import com.oslab.faceai.R
import com.oslab.faceai.camera.CameraPipelineController
import com.oslab.faceai.data.FaceTemplateRepository
import com.oslab.faceai.databinding.ActivityMainBinding
import com.oslab.faceai.ipc.AiInferenceClient
import com.oslab.faceai.model.PipelineResult
import com.oslab.faceai.model.ProcessMode
import com.oslab.faceai.model.QueuePolicy
import com.oslab.faceai.model.RuntimeConfig
import com.oslab.faceai.os.FrameJankMonitor
import com.oslab.faceai.os.OsMetricsCollector
import com.oslab.faceai.os.SemaphoreFrameScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private lateinit var templateRepository: FaceTemplateRepository
    private lateinit var jankMonitor: FrameJankMonitor
    private lateinit var metricsCollector: OsMetricsCollector
    private lateinit var scheduler: SemaphoreFrameScheduler
    private lateinit var inferenceClient: AiInferenceClient
    private lateinit var cameraController: CameraPipelineController
    private lateinit var registryAdapter: RegistryAdapter

    private var config = RuntimeConfig()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val logTimeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val metricsRefreshRunnable = object : Runnable {
        override fun run() {
            refreshOsDashboard()
            uiHandler.postDelayed(this, 300L)
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            binding.panelLive.permissionOverlay.visibility = View.GONE
            startFrontCamera()
        } else {
            binding.panelLive.permissionOverlay.visibility = View.VISIBLE
            Toast.makeText(this, "未获得摄像头权限，无法启动实时人脸分析", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initCoreComponents()
        setupBottomNavigation()
        setupLiveControls()
        setupRegistryPanel()
        setupOsMonitorPanel()

        inferenceClient.start(config)
        checkPermissionAndStartCamera()
    }

    private fun initCoreComponents() {
        templateRepository = FaceTemplateRepository(this)
        jankMonitor = FrameJankMonitor()
        metricsCollector = OsMetricsCollector(this, jankMonitor)
        scheduler = SemaphoreFrameScheduler(metricsCollector)
        inferenceClient = AiInferenceClient(
            context = this,
            metrics = metricsCollector,
            onConnectionEvent = { msg ->
                uiHandler.post {
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        )
        cameraController = CameraPipelineController(
            context = this,
            templateRepository = templateRepository,
            metrics = metricsCollector,
            scheduler = scheduler,
            inferenceClient = inferenceClient,
            onResult = { result -> renderPipelineResult(result) },
            onCameraError = { err ->
                uiHandler.post {
                    binding.panelLive.tvAlertBanner.visibility = View.VISIBLE
                    binding.panelLive.tvAlertBanner.text = err
                }
            }
        )
        cameraController.updateConfig(config)
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_live -> {
                    binding.panelLive.root.visibility = View.VISIBLE
                    binding.panelRegistry.root.visibility = View.GONE
                    binding.panelMonitor.root.visibility = View.GONE
                    true
                }
                R.id.nav_registry -> {
                    binding.panelLive.root.visibility = View.GONE
                    binding.panelRegistry.root.visibility = View.VISIBLE
                    binding.panelMonitor.root.visibility = View.GONE
                    refreshRegistryList()
                    true
                }
                R.id.nav_monitor -> {
                    binding.panelLive.root.visibility = View.GONE
                    binding.panelRegistry.root.visibility = View.GONE
                    binding.panelMonitor.root.visibility = View.VISIBLE
                    refreshOsDashboard()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupLiveControls() {
        binding.panelLive.btnGrantPermission.setOnClickListener {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        binding.panelLive.btnOpenSettings.setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        }
        binding.panelLive.btnRegisterFace.setOnClickListener {
            cameraController.requestRegistrationCapture()
            showConsentRegisterDialog()
        }
        binding.panelLive.btnSwitchCamera.setOnClickListener {
            val nowFront = cameraController.toggleCamera()
            binding.panelLive.btnSwitchCamera.text = if (nowFront) "切后摄" else "切前摄"
            Toast.makeText(
                this,
                if (nowFront) "已切换至前置摄像头（默认）" else "已切换至后置摄像头（方便拍摄他人/照片攻击测试）",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun setupRegistryPanel() {
        registryAdapter = RegistryAdapter { tpl ->
            AlertDialog.Builder(this)
                .setTitle("删除人脸模板")
                .setMessage("确认删除用户「${tpl.name}」的本地特征模板吗？")
                .setPositiveButton("删除") { _, _ ->
                    templateRepository.deleteById(tpl.id)
                    refreshRegistryList()
                    Toast.makeText(this, "已删除 ${tpl.name}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        binding.panelRegistry.rvTemplates.layoutManager = LinearLayoutManager(this)
        binding.panelRegistry.rvTemplates.adapter = registryAdapter

        binding.panelRegistry.sliderThreshold.value = config.similarityThreshold
        binding.panelRegistry.sliderThreshold.addOnChangeListener { _, value, _ ->
            config = config.copy(similarityThreshold = value)
            cameraController.updateConfig(config)
            binding.panelRegistry.tvThresholdLabel.text = String.format(
                Locale.US,
                "余弦相似度识别阈值: %.2f (低于此值拒识为未知身份)",
                value
            )
        }

        binding.panelRegistry.btnClearTemplates.setOnClickListener {
            if (templateRepository.count() == 0) return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("清空所有人脸模板")
                .setMessage("确认清除本机保存的全部 ${templateRepository.count()} 个注册模板吗？")
                .setPositiveButton("清空") { _, _ ->
                    templateRepository.clearAll()
                    refreshRegistryList()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        refreshRegistryList()
    }

    private fun setupOsMonitorPanel() {
        val m = binding.panelMonitor

        // 1. Single-process vs Dual-process IPC switch
        m.rgProcessMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.rbSingleProcess) {
                ProcessMode.SINGLE_PROCESS
            } else {
                ProcessMode.DUAL_PROCESS_IPC
            }
            config = config.copy(processMode = mode)
            cameraController.updateConfig(config)
            refreshOsDashboard()
        }

        // Simulate remote :ai_inference crash
        m.btnSimulateCrash.setOnClickListener {
            inferenceClient.simulateServiceCrash()
            refreshOsDashboard()
        }

        // 2. Worker thread pool + ORT thread count (1 / 2 / 4)
        m.rgThreadCount.setOnCheckedChangeListener { _, checkedId ->
            val threads = when (checkedId) {
                R.id.rbThreads1 -> 1
                R.id.rbThreads4 -> 4
                else -> 2
            }
            config = config.copy(workerPoolSize = threads, ortIntraOpThreads = threads)
            cameraController.updateConfig(config)
            refreshOsDashboard()
        }

        // 3. Semaphore bounded drop vs unbounded queue
        m.rgQueuePolicy.setOnCheckedChangeListener { _, checkedId ->
            val policy = if (checkedId == R.id.rbUnboundedQueue) {
                QueuePolicy.UNBOUNDED_QUEUE_NO_THROTTLE
            } else {
                QueuePolicy.BOUNDED_SEMAPHORE_DROP
            }
            config = config.copy(queuePolicy = policy)
            cameraController.updateConfig(config)
            refreshOsDashboard()
        }

        m.rgPermits.setOnCheckedChangeListener { _, checkedId ->
            val permits = when (checkedId) {
                R.id.rbPermits1 -> 1
                R.id.rbPermits4 -> 4
                else -> 2
            }
            config = config.copy(maxInFlightPermits = permits)
            cameraController.updateConfig(config)
            refreshOsDashboard()
        }

        // 4. Liveness-before-Recognition policy toggle
        m.switchRecogOnSpoof.setOnCheckedChangeListener { _, isChecked ->
            config = config.copy(runRecognitionOnSpoof = isChecked)
            cameraController.updateConfig(config)
        }

        // 5. Export raw CSV & Reset metrics
        m.btnExportCsv.setOnClickListener {
            try {
                val file = metricsCollector.exportCsv(config)
                m.tvExportStatus.text = "已导出原始实验数据:\n${file.absolutePath}"
                Toast.makeText(this, "CSV 导出成功: ${file.name}", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                m.tvExportStatus.text = "导出失败: ${e.message}"
            }
        }

        m.btnResetMetrics.setOnClickListener {
            metricsCollector.reset()
            m.tvExportStatus.text = "统计计数与历史采样已重置。"
            refreshOsDashboard()
        }
    }

    private fun renderPipelineResult(result: PipelineResult) {
        val live = binding.panelLive
        live.overlayView.updateResult(result)

        // Alert banner for edge cases: error / IPC disconnected / multiple faces
        when {
            result.errorMessage != null -> {
                live.tvAlertBanner.visibility = View.VISIBLE
                live.tvAlertBanner.setBackgroundColor(0xD9B91C1C.toInt())
                live.tvAlertBanner.text = "异常提示: ${result.errorMessage}"
            }
            result.faces.size > 1 -> {
                live.tvAlertBanner.visibility = View.VISIBLE
                live.tvAlertBanner.setBackgroundColor(0xD9B45309.toInt())
                live.tvAlertBanner.text = "检测到 ${result.faces.size} 张人脸，当前聚焦主目标执行活体与身份识别"
            }
            else -> {
                live.tvAlertBanner.visibility = View.GONE
            }
        }

        if (result.faces.isEmpty()) {
            live.tvIdentityResult.text = "未检测到人脸 (请正对前置摄像头)"
            live.tvIdentityResult.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            live.tvLivenessResult.text = "活体检测: 等待人脸入框..."
            live.tvLivenessResult.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            val liveness = result.liveness
            if (liveness != null) {
                val livePct = String.format(Locale.US, "%.1f%%", liveness.smoothedRealScore * 100f)
                val spoofPct = String.format(Locale.US, "%.1f%%", (1f - liveness.smoothedRealScore) * 100f)
                live.tvLivenessResult.text = "${liveness.statusText} | 活体=$livePct 风险=$spoofPct (平滑窗=${liveness.windowSize})"
                live.tvLivenessResult.setTextColor(
                    ContextCompat.getColor(this, if (liveness.isLive) R.color.status_live else R.color.status_spoof)
                )
            }

            val rec = result.recognition
            when {
                rec == null -> {
                    live.tvIdentityResult.text = "身份识别: 计算中..."
                    live.tvIdentityResult.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                }
                rec.skippedDueToSpoof -> {
                    live.tvIdentityResult.text = "身份识别: 已拦截 (活体未通过，跳过识别)"
                    live.tvIdentityResult.setTextColor(ContextCompat.getColor(this, R.color.status_spoof))
                }
                rec.isKnown -> {
                    live.tvIdentityResult.text = String.format(
                        Locale.US,
                        "已识别身份: %s (余弦相似度 %.3f)",
                        rec.matchedName ?: "?",
                        rec.similarity
                    )
                    live.tvIdentityResult.setTextColor(ContextCompat.getColor(this, R.color.status_live))
                }
                else -> {
                    val simStr = if (templateRepository.count() == 0) "人脸库为空" else String.format(Locale.US, "最高相似度 %.3f", rec.similarity)
                    live.tvIdentityResult.text = "未知身份 (拒识 | $simStr)"
                    live.tvIdentityResult.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                }
            }
        }

        val t = result.timing
        live.tvStageLatencies.text = String.format(
            Locale.US,
            "Det: %.1fms | Align: %.1fms | Live: %.1fms | Rec: %.1fms | IPC: %.1fms",
            t.detectMs, t.alignMs, t.livenessMs, t.recognitionMs, t.ipcRoundTripMs
        )
    }

    private fun refreshOsDashboard() {
        val s = metricsCollector.snapshot(config)

        // Update Live tab compact HUD
        val modeShort = if (s.processMode == ProcessMode.DUAL_PROCESS_IPC) "双进程IPC" else "单进程"
        binding.panelLive.tvHudLine1.text = String.format(
            Locale.US,
            "FPS: %.1f | E2E: %.1fms (P95 %.1f) | %s",
            s.effectiveFps, s.avgE2eMs, s.p95E2eMs, modeShort
        )
        binding.panelLive.tvHudLine2.text = String.format(
            Locale.US,
            "AppPID:%d SvcPID:%d | Permits:%d/%d | Drop:%.1f%%",
            s.appPid, s.servicePid, s.semaphoreAvailablePermits, s.semaphoreMaxPermits, s.dropRatePercent
        )

        // Update OS Monitor tab cards
        val m = binding.panelMonitor
        m.tvProcessStats.text = String.format(
            Locale.US,
            "主进程 (UI/Camera) PID: %d | PSS: %.1f MB\n" +
                "推理服务 (:ai_inference) PID: %d | PSS: %.1f MB\n" +
                "服务连接状态: %s\n" +
                "IPC 请求次数: %d (异常: %d)\n" +
                "IPC RTT Avg: %.1f ms | P95: %.1f ms | 纯传输开销: %.1f ms%s",
            s.appPid, s.appMemoryPssMb,
            s.servicePid, s.serviceMemoryPssMb,
            s.ipcState.label,
            s.ipcRequestCount, s.ipcErrorCount,
            s.ipcAvgRttMs, s.ipcP95RttMs, s.ipcAvgOverheadMs,
            if (s.lastError != null) "\n最近异常: ${s.lastError}" else ""
        )

        if (s.recentIpcLogs.isEmpty()) {
            m.tvIpcLogs.text = "最近 IPC 日志: 暂无 (双进程模式下自动记录)"
        } else {
            val sb = StringBuilder("最近 IPC 通信记录 (ReqID | Client→Svc PID | RTT | Status):\n")
            for (log in s.recentIpcLogs.take(6)) {
                sb.append(
                    String.format(
                        Locale.US,
                        "#%d [%s] %d→%d %.1fms (ov=%.1fms) %s\n",
                        log.requestId,
                        logTimeFmt.format(Date(log.timestampMs)),
                        log.clientPid,
                        log.servicePid,
                        log.ipcRoundTripMs,
                        log.ipcOverheadMs,
                        log.status
                    )
                )
            }
            m.tvIpcLogs.text = sb.toString().trimEnd()
        }

        m.tvPerfStats.text = String.format(
            Locale.US,
            "有效分析 FPS: %.2f | CPU 估算: %.1f%% | UI 掉帧(Jank): %d / %d\n" +
                "端到端延迟: Avg=%.1fms | P50=%.1fms | P95=%.1fms\n" +
                "三模型平均耗时: SCRFD=%.1fms | Align=%.1fms | MiniFAS=%.1fms | EdgeFace=%.1fms\n" +
                "线程池: 活跃=%d / 配置=%d | ORT IntraOp线程=%d",
            s.effectiveFps, s.cpuUsagePercent, s.uiJankFrames, s.uiTotalFrames,
            s.avgE2eMs, s.p50E2eMs, s.p95E2eMs,
            s.avgDetectMs, s.avgAlignMs, s.avgLivenessMs, s.avgRecogMs,
            s.activeWorkers, s.workerPoolSize, s.ortThreads
        )

        val threadSb = StringBuilder("活跃线程清单 (Role | ThreadName | TID | State):\n")
        for (t in s.threads) {
            threadSb.append("• ${t.role} | ${t.threadName} | tid=${t.tid} | ${t.state}\n")
        }
        m.tvThreadTable.text = threadSb.toString().trimEnd()

        m.tvSemaphoreStats.text = String.format(
            Locale.US,
            "当前策略: %s\n" +
                "Semaphore 可用许可: %d / %d | 在途任务(In-Flight): %d\n" +
                "等待队列深度: %d | 平均排队等待: %.1f ms\n" +
                "已处理帧: %d | 已丢弃帧: %d | 丢帧率: %.1f%%",
            s.queuePolicy.displayName,
            s.semaphoreAvailablePermits, s.semaphoreMaxPermits, s.inFlightTasks,
            s.pendingQueueSize, s.avgQueueWaitMs,
            s.processedFrames, s.droppedFrames, s.dropRatePercent
        )

        val lt = s.latestTiming
        if (lt == null) {
            m.tvIoChainStats.text = "等待采集首帧数据..."
        } else {
            m.tvIoChainStats.text = String.format(
                Locale.US,
                "最新帧 #%d 时序分解 (%s → %s → %s):\n" +
                    "  [1] Camera 回调 & 旋转镜像预处理: %.2f ms\n" +
                    "  [2] 任务队列等待 (Producer→Worker): %.2f ms\n" +
                    "  [3] 模型推理总耗时 (含 IPC=%.2f ms): %.2f ms\n" +
                    "      └ SCRFD=%.1f | Align=%.1f | MiniFAS=%.1f | EdgeFace=%.1f ms\n" +
                    "  [4] Worker→UI 主线程渲染等待: %.2f ms\n" +
                    "  [Σ] 回调至 UI 渲染端到端总延迟: %.2f ms",
                lt.frameId, lt.analyzerThread, lt.workerThread, lt.serviceThread,
                lt.preprocessWaitMs,
                lt.queueWaitMs,
                lt.ipcRoundTripMs, lt.inferenceWallMs,
                lt.detectMs, lt.alignMs, lt.livenessMs, lt.recognitionMs,
                lt.uiPostDelayMs,
                lt.endToEndMs
            )
        }
    }

    private fun showConsentRegisterDialog() {
        val (embedding, faceDetected, isLive) = cameraController.getLatestEmbeddingSnapshot()
        if (!faceDetected || embedding == null) {
            Toast.makeText(this, "当前未提取到清晰人脸特征（请正对镜头并保持真人活体）", Toast.LENGTH_LONG).show()
            return
        }
        if (!isLive) {
            Toast.makeText(this, "活体检测未通过，禁止使用疑似攻击画面注册！", Toast.LENGTH_LONG).show()
            return
        }

        val view = layoutInflater.inflate(R.layout.dialog_register_face, null)
        val etName = view.findViewById<TextInputEditText>(R.id.etUserName)
        val cbConsent = view.findViewById<CheckBox>(R.id.cbConsent)

        AlertDialog.Builder(this)
            .setTitle("经同意的人脸注册")
            .setView(view)
            .setPositiveButton("注册") { _, _ ->
                val name = etName.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    Toast.makeText(this, "请输入用户姓名", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (!cbConsent.isChecked) {
                    Toast.makeText(this, "请先勾选用户知情同意框", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                handleRegistrationWithDuplicateCheck(name, embedding)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleRegistrationWithDuplicateCheck(name: String, embedding: FloatArray) {
        when (val dup = templateRepository.checkDuplicate(name, embedding)) {
            is FaceTemplateRepository.DuplicateCheckResult.Ok -> {
                templateRepository.registerOrUpdate(name, embedding, consentAccepted = true)
                refreshRegistryList()
                Toast.makeText(this, "注册成功：$name", Toast.LENGTH_SHORT).show()
            }
            is FaceTemplateRepository.DuplicateCheckResult.DuplicateName -> {
                AlertDialog.Builder(this)
                    .setTitle("检测到重复姓名")
                    .setMessage("用户「${dup.existing.name}」已存在（当前样本数=${dup.existing.sampleCount}）。是否融合更新该用户的特征模板？")
                    .setPositiveButton("融合更新") { _, _ ->
                        templateRepository.registerOrUpdate(
                            name = name,
                            embedding = embedding,
                            consentAccepted = true,
                            overwriteExistingId = dup.existing.id
                        )
                        refreshRegistryList()
                        Toast.makeText(this, "已更新用户「$name」特征模板", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            is FaceTemplateRepository.DuplicateCheckResult.DuplicateFace -> {
                AlertDialog.Builder(this)
                    .setTitle("检测到重复人脸")
                    .setMessage(
                        String.format(
                            Locale.US,
                            "当前人脸与已注册用户「%s」高度相似 (余弦相似度 %.3f)。是否更新原模板，或放弃本次重复注册？",
                            dup.existing.name,
                            dup.similarity
                        )
                    )
                    .setPositiveButton("更新原模板") { _, _ ->
                        templateRepository.registerOrUpdate(
                            name = dup.existing.name,
                            embedding = embedding,
                            consentAccepted = true,
                            overwriteExistingId = dup.existing.id
                        )
                        refreshRegistryList()
                        Toast.makeText(this, "已融合更新「${dup.existing.name}」模板", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("取消注册", null)
                    .show()
            }
        }
    }

    private fun refreshRegistryList() {
        val list = templateRepository.getAllTemplates()
        registryAdapter.submitList(list)
        binding.panelRegistry.tvTemplateCount.text = "已注册模板: ${list.size} 人"
        binding.panelRegistry.tvEmptyTemplates.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun checkPermissionAndStartCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            binding.panelLive.permissionOverlay.visibility = View.GONE
            startFrontCamera()
        } else {
            binding.panelLive.permissionOverlay.visibility = View.VISIBLE
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startFrontCamera() {
        cameraController.startCamera(this, binding.panelLive.previewView)
    }

    override fun onResume() {
        super.onResume()
        jankMonitor.start()
        uiHandler.post(metricsRefreshRunnable)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            binding.panelLive.permissionOverlay.visibility = View.GONE
            startFrontCamera()
        }
    }

    override fun onPause() {
        super.onPause()
        jankMonitor.stop()
        uiHandler.removeCallbacks(metricsRefreshRunnable)
        cameraController.stopCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraController.release()
        scheduler.shutdown()
        inferenceClient.release()
    }
}
