package com.oslab.faceai.model

/**
 * Bounding box and 5 facial landmarks in the upright, front-mirrored frame coordinate system.
 */
data class DetectedFace(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
    val landmarks: FloatArray // [lx, ly, rx, ry, nx, ny, mlx, mly, mrx, mry]
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
    val area: Float get() = width * height
}

data class LivenessResult(
    val rawRealScore: Float,
    val rawSpoofScore: Float,
    val smoothedRealScore: Float,
    val isLive: Boolean,
    val windowSize: Int,
    val statusText: String
)

data class RecognitionResult(
    val matchedName: String?,
    val templateId: String?,
    val similarity: Float,
    val isKnown: Boolean,
    val skippedDueToSpoof: Boolean = false,
    val embedding: FloatArray? = null
)

/**
 * Persisted registered face template stored locally on device.
 */
data class FaceTemplate(
    val id: String,
    val name: String,
    val embedding: FloatArray,
    val registeredAtMs: Long,
    val consentAccepted: Boolean = true,
    val sampleCount: Int = 1
)

/**
 * Per-frame I/O and scheduling timestamps for the Camera -> AI -> UI event chain analysis.
 * All timestamps are in SystemClock.elapsedRealtimeNanos() unless noted.
 */
data class FrameTimingEvent(
    val frameId: Long,
    val sensorTimestampNs: Long,
    val cameraCallbackNs: Long,
    val taskSubmittedNs: Long,
    val inferenceStartNs: Long,
    val ipcSendNs: Long,
    val ipcServiceRecvNs: Long,
    val ipcServiceReplyNs: Long,
    val ipcClientRecvNs: Long,
    val inferenceEndNs: Long,
    var uiRenderedNs: Long = 0L,
    val detectMs: Float,
    val alignMs: Float,
    val livenessMs: Float,
    val recognitionMs: Float,
    val processMode: ProcessMode,
    val queuePolicy: QueuePolicy,
    val clientPid: Int,
    val servicePid: Int,
    val analyzerThread: String,
    val workerThread: String,
    val serviceThread: String
) {
    val preprocessWaitMs: Float get() = ((taskSubmittedNs - cameraCallbackNs).coerceAtLeast(0L)) / 1_000_000f
    val queueWaitMs: Float get() = ((inferenceStartNs - taskSubmittedNs).coerceAtLeast(0L)) / 1_000_000f
    val ipcRoundTripMs: Float
        get() = if (ipcSendNs > 0 && ipcClientRecvNs >= ipcSendNs) {
            (ipcClientRecvNs - ipcSendNs) / 1_000_000f
        } else 0f
    val ipcOverheadOnlyMs: Float
        get() {
            if (ipcSendNs <= 0 || ipcClientRecvNs <= ipcSendNs || ipcServiceReplyNs <= ipcServiceRecvNs) return 0f
            val totalRpcNs = ipcClientRecvNs - ipcSendNs
            val serviceWorkNs = ipcServiceReplyNs - ipcServiceRecvNs
            return ((totalRpcNs - serviceWorkNs).coerceAtLeast(0L)) / 1_000_000f
        }
    val inferenceWallMs: Float get() = ((inferenceEndNs - inferenceStartNs).coerceAtLeast(0L)) / 1_000_000f
    val uiPostDelayMs: Float
        get() = if (uiRenderedNs > inferenceEndNs) (uiRenderedNs - inferenceEndNs) / 1_000_000f else 0f
    val endToEndMs: Float
        get() {
            val endNs = if (uiRenderedNs > 0L) uiRenderedNs else inferenceEndNs
            return ((endNs - cameraCallbackNs).coerceAtLeast(0L)) / 1_000_000f
        }
}

data class PipelineResult(
    val frameId: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val faces: List<DetectedFace>,
    val primaryFaceIndex: Int,
    val liveness: LivenessResult?,
    val recognition: RecognitionResult?,
    val timing: FrameTimingEvent,
    val errorMessage: String? = null
)

data class IpcLogEntry(
    val requestId: Long,
    val timestampMs: Long,
    val clientPid: Int,
    val servicePid: Int,
    val ipcRoundTripMs: Float,
    val ipcOverheadMs: Float,
    val status: String
)

data class ThreadRuntimeInfo(
    val role: String,
    val threadName: String,
    val tid: Int,
    val state: String
)

data class OsMetricsSnapshot(
    val appPid: Int,
    val servicePid: Int,
    val processMode: ProcessMode,
    val ipcState: IpcConnectionState,
    val ipcRequestCount: Long,
    val ipcErrorCount: Long,
    val ipcAvgRttMs: Float,
    val ipcP95RttMs: Float,
    val ipcAvgOverheadMs: Float,
    val queuePolicy: QueuePolicy,
    val semaphoreMaxPermits: Int,
    val semaphoreAvailablePermits: Int,
    val inFlightTasks: Int,
    val pendingQueueSize: Int,
    val processedFrames: Long,
    val droppedFrames: Long,
    val dropRatePercent: Float,
    val effectiveFps: Float,
    val avgE2eMs: Float,
    val p50E2eMs: Float,
    val p95E2eMs: Float,
    val avgQueueWaitMs: Float,
    val avgDetectMs: Float,
    val avgAlignMs: Float,
    val avgLivenessMs: Float,
    val avgRecogMs: Float,
    val appMemoryPssMb: Float,
    val serviceMemoryPssMb: Float,
    val cpuUsagePercent: Float,
    val uiJankFrames: Long,
    val uiTotalFrames: Long,
    val workerPoolSize: Int,
    val ortThreads: Int,
    val activeWorkers: Int,
    val threads: List<ThreadRuntimeInfo>,
    val latestTiming: FrameTimingEvent?,
    val recentIpcLogs: List<IpcLogEntry>,
    val lastError: String?
)
