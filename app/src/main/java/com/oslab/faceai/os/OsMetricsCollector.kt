package com.oslab.faceai.os

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import com.oslab.faceai.model.FrameTimingEvent
import com.oslab.faceai.model.IpcConnectionState
import com.oslab.faceai.model.IpcLogEntry
import com.oslab.faceai.model.OsMetricsSnapshot
import com.oslab.faceai.model.ProcessMode
import com.oslab.faceai.model.QueuePolicy
import com.oslab.faceai.model.RuntimeConfig
import com.oslab.faceai.model.ThreadRuntimeInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Central OS telemetry & experiment metrics recorder.
 * Records per-frame I/O chain timestamps, IPC RTT & overhead, thread states,
 * Semaphore concurrency stats, CPU/PSS memory, and exports raw CSV for offline analysis.
 */
class OsMetricsCollector(
    private val context: Context,
    private val jankMonitor: FrameJankMonitor
) {
    private val lock = Any()

    // Rolling window of recent frames (for live P50/P95/Avg & FPS)
    private val recentTimings = ArrayDeque<FrameTimingEvent>(MAX_WINDOW)
    // Full raw log buffer for CSV export (capped to avoid unbounded RAM)
    private val rawExportLog = ArrayList<FrameTimingEvent>(MAX_EXPORT_RECORDS)
    private val recentIpcLogs = ArrayDeque<IpcLogEntry>(MAX_IPC_LOGS)
    private val recentIpcRtts = ArrayDeque<Float>(MAX_WINDOW)
    private val recentIpcOverheads = ArrayDeque<Float>(MAX_WINDOW)
    private val frameCompletionTimestampsMs = ArrayDeque<Long>(120)

    private val threadMap = ConcurrentHashMap<String, ThreadRuntimeInfo>()

    @Volatile var servicePid: Int = -1
    @Volatile var serviceMemoryPssKb: Int = 0
    @Volatile var ipcState: IpcConnectionState = IpcConnectionState.LOCAL_MODE
    @Volatile var lastError: String? = null

    private val ipcRequestCount = AtomicLong(0L)
    private val ipcErrorCount = AtomicLong(0L)
    private val processedFrames = AtomicLong(0L)
    private val droppedFrames = AtomicLong(0L)

    // CPU sampling via Process.getElapsedCpuTime()
    private var lastWallMs = SystemClock.elapsedRealtime()
    private var lastCpuMs = Process.getElapsedCpuTime()
    @Volatile private var cachedCpuPercent = 0f

    // Track Semaphore & queue counters updated by scheduler
    private val semaphoreMaxPermits = AtomicInteger(2)
    private val semaphoreAvailablePermits = AtomicInteger(2)
    private val inFlightTasks = AtomicInteger(0)
    private val pendingQueueSize = AtomicInteger(0)
    private val activeWorkers = AtomicInteger(0)

    fun registerThread(role: String, threadName: String, tid: Int, state: String) {
        threadMap[role] = ThreadRuntimeInfo(role, threadName, tid, state)
    }

    fun updateSchedulerState(
        maxPermits: Int,
        availablePermits: Int,
        inFlight: Int,
        pendingQueue: Int,
        activeWorkerCount: Int
    ) {
        semaphoreMaxPermits.set(maxPermits)
        semaphoreAvailablePermits.set(availablePermits)
        inFlightTasks.set(inFlight)
        pendingQueueSize.set(pendingQueue)
        activeWorkers.set(activeWorkerCount)
    }

    fun recordFrameDropped() {
        droppedFrames.incrementAndGet()
    }

    fun recordIpcCall(
        requestId: Long,
        clientPid: Int,
        remotePid: Int,
        rttMs: Float,
        overheadMs: Float,
        status: String,
        isError: Boolean
    ) {
        ipcRequestCount.incrementAndGet()
        if (isError) ipcErrorCount.incrementAndGet()
        if (remotePid > 0) servicePid = remotePid
        synchronized(lock) {
            if (!isError && rttMs > 0f) {
                if (recentIpcRtts.size >= MAX_WINDOW) recentIpcRtts.removeFirst()
                recentIpcRtts.addLast(rttMs)
                if (recentIpcOverheads.size >= MAX_WINDOW) recentIpcOverheads.removeFirst()
                recentIpcOverheads.addLast(overheadMs)
            }
            if (recentIpcLogs.size >= MAX_IPC_LOGS) recentIpcLogs.removeFirst()
            recentIpcLogs.addLast(
                IpcLogEntry(
                    requestId = requestId,
                    timestampMs = System.currentTimeMillis(),
                    clientPid = clientPid,
                    servicePid = remotePid,
                    ipcRoundTripMs = rttMs,
                    ipcOverheadMs = overheadMs,
                    status = status
                )
            )
        }
    }

    fun recordFrameCompleted(event: FrameTimingEvent, servicePssKb: Int) {
        processedFrames.incrementAndGet()
        if (servicePssKb > 0) serviceMemoryPssKb = servicePssKb
        val nowMs = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (recentTimings.size >= MAX_WINDOW) recentTimings.removeFirst()
            recentTimings.addLast(event)

            if (rawExportLog.size >= MAX_EXPORT_RECORDS) {
                rawExportLog.removeAt(0)
            }
            rawExportLog.add(event)

            frameCompletionTimestampsMs.addLast(nowMs)
            while (frameCompletionTimestampsMs.isNotEmpty() && nowMs - frameCompletionTimestampsMs.first() > 2000L) {
                frameCompletionTimestampsMs.removeFirst()
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            recentTimings.clear()
            rawExportLog.clear()
            recentIpcLogs.clear()
            recentIpcRtts.clear()
            recentIpcOverheads.clear()
            frameCompletionTimestampsMs.clear()
        }
        ipcRequestCount.set(0L)
        ipcErrorCount.set(0L)
        processedFrames.set(0L)
        droppedFrames.set(0L)
        lastError = null
        jankMonitor.reset()
    }

    fun snapshot(config: RuntimeConfig): OsMetricsSnapshot {
        sampleCpuPercent()
        val appPssMb = readAppMemoryPssMb()
        val svcPssMb = if (config.processMode == ProcessMode.DUAL_PROCESS_IPC) {
            serviceMemoryPssKb / 1024f
        } else {
            0f
        }

        val timingsCopy: List<FrameTimingEvent>
        val ipcRttsCopy: List<Float>
        val ipcOverheadsCopy: List<Float>
        val ipcLogsCopy: List<IpcLogEntry>
        val fps: Float

        synchronized(lock) {
            timingsCopy = recentTimings.toList()
            ipcRttsCopy = recentIpcRtts.toList()
            ipcOverheadsCopy = recentIpcOverheads.toList()
            ipcLogsCopy = recentIpcLogs.toList().reversed()

            val nowMs = SystemClock.elapsedRealtime()
            while (frameCompletionTimestampsMs.isNotEmpty() && nowMs - frameCompletionTimestampsMs.first() > 2000L) {
                frameCompletionTimestampsMs.removeFirst()
            }
            fps = if (frameCompletionTimestampsMs.size >= 2) {
                val spanMs = (frameCompletionTimestampsMs.last() - frameCompletionTimestampsMs.first()).coerceAtLeast(1L)
                ((frameCompletionTimestampsMs.size - 1) * 1000f) / spanMs
            } else {
                0f
            }
        }

        val e2eValues = timingsCopy.map { it.endToEndMs }.sorted()
        val avgE2e = if (e2eValues.isEmpty()) 0f else e2eValues.average().toFloat()
        val p50E2e = percentile(e2eValues, 50)
        val p95E2e = percentile(e2eValues, 95)

        val avgQueue = timingsCopy.avgOf { it.queueWaitMs }
        val avgDet = timingsCopy.avgOf { it.detectMs }
        val avgAlign = timingsCopy.avgOf { it.alignMs }
        val avgLive = timingsCopy.avgOf { it.livenessMs }
        val avgRec = timingsCopy.avgOf { it.recognitionMs }

        val sortedRtts = ipcRttsCopy.sorted()
        val avgIpcRtt = if (sortedRtts.isEmpty()) 0f else sortedRtts.average().toFloat()
        val p95IpcRtt = percentile(sortedRtts, 95)
        val avgIpcOverhead = if (ipcOverheadsCopy.isEmpty()) 0f else ipcOverheadsCopy.average().toFloat()

        val proc = processedFrames.get()
        val drop = droppedFrames.get()
        val total = proc + drop
        val dropPct = if (total > 0) (drop * 100f) / total else 0f

        return OsMetricsSnapshot(
            appPid = Process.myPid(),
            servicePid = if (config.processMode == ProcessMode.DUAL_PROCESS_IPC) servicePid else Process.myPid(),
            processMode = config.processMode,
            ipcState = ipcState,
            ipcRequestCount = ipcRequestCount.get(),
            ipcErrorCount = ipcErrorCount.get(),
            ipcAvgRttMs = avgIpcRtt,
            ipcP95RttMs = p95IpcRtt,
            ipcAvgOverheadMs = avgIpcOverhead,
            queuePolicy = config.queuePolicy,
            semaphoreMaxPermits = semaphoreMaxPermits.get(),
            semaphoreAvailablePermits = semaphoreAvailablePermits.get(),
            inFlightTasks = inFlightTasks.get(),
            pendingQueueSize = pendingQueueSize.get(),
            processedFrames = proc,
            droppedFrames = drop,
            dropRatePercent = dropPct,
            effectiveFps = fps,
            avgE2eMs = avgE2e,
            p50E2eMs = p50E2e,
            p95E2eMs = p95E2e,
            avgQueueWaitMs = avgQueue,
            avgDetectMs = avgDet,
            avgAlignMs = avgAlign,
            avgLivenessMs = avgLive,
            avgRecogMs = avgRec,
            appMemoryPssMb = appPssMb,
            serviceMemoryPssMb = svcPssMb,
            cpuUsagePercent = cachedCpuPercent,
            uiJankFrames = jankMonitor.getJankFrames(),
            uiTotalFrames = jankMonitor.getTotalFrames(),
            workerPoolSize = config.workerPoolSize,
            ortThreads = config.ortIntraOpThreads,
            activeWorkers = activeWorkers.get(),
            threads = threadMap.values.sortedBy { it.role },
            latestTiming = timingsCopy.lastOrNull(),
            recentIpcLogs = ipcLogsCopy,
            lastError = lastError
        )
    }

    /**
     * Exports raw per-frame timing records as CSV to app external files directory
     * so experiment statistics (N, mean, P50, P95) can be pulled via adb and plotted.
     */
    fun exportCsv(config: RuntimeConfig): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "metrics")
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val tag = "${config.processMode.name}_${config.queuePolicy.name}_T${config.workerPoolSize}_P${config.maxInFlightPermits}"
        val outFile = File(dir, "faceai_${tag}_$stamp.csv")

        val records = synchronized(lock) { rawExportLog.toList() }
        val sb = StringBuilder()
        sb.appendLine(
            "frame_id,process_mode,queue_policy,client_pid,service_pid,analyzer_thread,worker_thread,service_thread," +
                "preprocess_ms,queue_wait_ms,ipc_rtt_ms,ipc_overhead_ms,detect_ms,align_ms,liveness_ms,recog_ms," +
                "inference_wall_ms,ui_post_ms,e2e_ms"
        )
        for (e in records) {
            sb.appendLine(
                "${e.frameId},${e.processMode.name},${e.queuePolicy.name},${e.clientPid},${e.servicePid}," +
                    "${e.analyzerThread},${e.workerThread},${e.serviceThread}," +
                    "${fmt(e.preprocessWaitMs)},${fmt(e.queueWaitMs)},${fmt(e.ipcRoundTripMs)},${fmt(e.ipcOverheadOnlyMs)}," +
                    "${fmt(e.detectMs)},${fmt(e.alignMs)},${fmt(e.livenessMs)},${fmt(e.recognitionMs)}," +
                    "${fmt(e.inferenceWallMs)},${fmt(e.uiPostDelayMs)},${fmt(e.endToEndMs)}"
            )
        }
        outFile.writeText(sb.toString(), Charsets.UTF_8)
        return outFile
    }

    private fun sampleCpuPercent() {
        val nowWall = SystemClock.elapsedRealtime()
        val deltaWall = nowWall - lastWallMs
        if (deltaWall >= 500L) {
            val nowCpu = Process.getElapsedCpuTime()
            val deltaCpu = (nowCpu - lastCpuMs).coerceAtLeast(0L)
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            cachedCpuPercent = ((deltaCpu.toFloat() / deltaWall.toFloat()) * 100f / cores).coerceIn(0f, 100f)
            lastWallMs = nowWall
            lastCpuMs = nowCpu
        }
    }

    private fun readAppMemoryPssMb(): Float {
        return try {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            info.totalPss / 1024f
        } catch (_: Exception) {
            (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024f * 1024f)
        }
    }

    private fun List<FrameTimingEvent>.avgOf(selector: (FrameTimingEvent) -> Float): Float {
        if (isEmpty()) return 0f
        var sum = 0f
        for (item in this) sum += selector(item)
        return sum / size
    }

    private fun percentile(sorted: List<Float>, pct: Int): Float {
        if (sorted.isEmpty()) return 0f
        val idx = (((pct / 100.0) * (sorted.size - 1)).toInt()).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)

    companion object {
        private const val MAX_WINDOW = 120
        private const val MAX_EXPORT_RECORDS = 5000
        private const val MAX_IPC_LOGS = 20
    }
}
