package com.oslab.faceai.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import com.oslab.faceai.ai.FacePipelineEngine
import com.oslab.faceai.ai.OnnxModelManager
import com.oslab.faceai.camera.ImageUtils
import com.oslab.faceai.model.DetectedFace
import com.oslab.faceai.model.IpcConnectionState
import com.oslab.faceai.model.ProcessMode
import com.oslab.faceai.model.RuntimeConfig
import com.oslab.faceai.os.OsMetricsCollector
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Unified AI inference client supporting seamless runtime comparison between:
 *  - SINGLE_PROCESS: direct in-process execution via local OnnxModelManager
 *  - DUAL_PROCESS_IPC: Binder AIDL IPC to isolated :ai_inference Service process
 *
 * Implements Binder DeathRecipient monitoring, per-call timeout guard, structured
 * IPC logging (requestId, PIDs, RTT, overhead, error status), and automatic reconnection
 * with exponential backoff after remote process crashes.
 */
class AiInferenceClient(
    private val context: Context,
    private val metrics: OsMetricsCollector,
    private val onConnectionEvent: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    // Local in-process engine (lazy initialized only when Single-Process mode is used)
    private val localModelManager by lazy { OnnxModelManager(appContext) }
    private val localEngine by lazy { FacePipelineEngine(localModelManager) }

    // Timeout watcher pool for remote IPC calls
    private val ipcTimeoutExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "IPC-Call-Runner").apply { isDaemon = true }
    }

    private val requestIdGen = AtomicLong(0L)
    private val reconnectAttempts = AtomicInteger(0)
    private val isBound = AtomicBoolean(false)

    @Volatile private var remoteService: IAiInferenceService? = null
    @Volatile private var currentMode: ProcessMode = ProcessMode.DUAL_PROCESS_IPC
    @Volatile private var lastConfig: RuntimeConfig = RuntimeConfig()

    private val deathRecipient = IBinder.DeathRecipient {
        Log.w(TAG, "Binder DeathRecipient fired: :ai_inference process died unexpectedly!")
        remoteService = null
        metrics.servicePid = -1
        metrics.ipcState = IpcConnectionState.DISCONNECTED
        metrics.lastError = "推理服务进程 (:ai_inference) 意外终止，正在触发自动重连..."
        onConnectionEvent("检测到 :ai_inference 进程终止 (Binder Died)，准备自动重连")
        scheduleReconnect()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = IAiInferenceService.Stub.asInterface(service)
            remoteService = stub
            reconnectAttempts.set(0)
            try {
                service?.linkToDeath(deathRecipient, 0)
                val status = stub.serviceStatus
                metrics.servicePid = status.servicePid
                metrics.serviceMemoryPssKb = status.memoryPssKb
                metrics.ipcState = IpcConnectionState.CONNECTED
                metrics.lastError = status.modelLoadError
                onConnectionEvent("已连接 :ai_inference (PID=${status.servicePid})")
                Log.i(TAG, "Connected to :ai_inference pid=${status.servicePid}")
            } catch (e: RemoteException) {
                metrics.ipcState = IpcConnectionState.FAILED
                metrics.lastError = "获取远端状态失败: ${e.message}"
                scheduleReconnect()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "onServiceDisconnected: :ai_inference disconnected")
            remoteService = null
            metrics.servicePid = -1
            metrics.ipcState = IpcConnectionState.DISCONNECTED
            if (currentMode == ProcessMode.DUAL_PROCESS_IPC) {
                metrics.lastError = "IPC 服务断连，正在重连..."
                onConnectionEvent("IPC 服务断连，正在自动重连...")
                scheduleReconnect()
            }
        }
    }

    data class ClientCallResult(
        val faces: List<DetectedFace>,
        val primaryFaceIndex: Int,
        val hasLiveness: Boolean,
        val livenessRealScore: Float,
        val livenessSpoofScore: Float,
        val livenessLabel: Int,
        val embedding: FloatArray?,
        val detectMs: Float,
        val alignMs: Float,
        val livenessMs: Float,
        val recognitionMs: Float,
        val servicePid: Int,
        val serviceThread: String,
        val ipcSendNs: Long,
        val ipcServiceRecvNs: Long,
        val ipcServiceReplyNs: Long,
        val ipcClientRecvNs: Long,
        val serviceMemoryPssKb: Int,
        val errorMessage: String?
    )

    fun start(config: RuntimeConfig) {
        lastConfig = config
        currentMode = config.processMode
        if (config.processMode == ProcessMode.DUAL_PROCESS_IPC) {
            bindRemoteService()
        } else {
            metrics.ipcState = IpcConnectionState.LOCAL_MODE
            metrics.servicePid = Process.myPid()
            unbindRemoteService()
        }
    }

    fun updateConfig(config: RuntimeConfig) {
        val modeChanged = config.processMode != currentMode
        lastConfig = config
        currentMode = config.processMode
        if (modeChanged) {
            if (config.processMode == ProcessMode.DUAL_PROCESS_IPC) {
                bindRemoteService()
            } else {
                unbindRemoteService()
                metrics.ipcState = IpcConnectionState.LOCAL_MODE
                metrics.servicePid = Process.myPid()
                onConnectionEvent("已切换为单进程模式 (PID=${Process.myPid()})")
            }
        } else if (config.processMode == ProcessMode.DUAL_PROCESS_IPC) {
            val svc = remoteService
            if (svc != null) {
                ipcTimeoutExecutor.execute {
                    try {
                        svc.configureRuntime(config.ortIntraOpThreads, config.runRecognitionOnSpoof)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    fun simulateServiceCrash(): Boolean {
        if (currentMode != ProcessMode.DUAL_PROCESS_IPC) {
            onConnectionEvent("当前为单进程模式，请先切换至双进程 IPC 模式后再模拟服务崩溃")
            return false
        }
        val svc = remoteService
        if (svc == null) {
            onConnectionEvent("推理服务尚未连接，尝试重新绑定...")
            bindRemoteService()
            return false
        }
        return try {
            onConnectionEvent("已向 :ai_inference (PID=${metrics.servicePid}) 发送模拟崩溃指令...")
            svc.triggerSimulatedCrash()
            true
        } catch (e: RemoteException) {
            metrics.lastError = "触发崩溃调用失败: ${e.message}"
            scheduleReconnect()
            false
        }
    }

    fun runInference(
        bitmap: Bitmap,
        config: RuntimeConfig,
        forceRecognition: Boolean = false
    ): ClientCallResult {
        return if (config.processMode == ProcessMode.SINGLE_PROCESS) {
            runLocal(bitmap, config, forceRecognition)
        } else {
            runRemoteIpc(bitmap, config, forceRecognition)
        }
    }

    private fun runLocal(
        bitmap: Bitmap,
        config: RuntimeConfig,
        forceRecognition: Boolean
    ): ClientCallResult {
        val out = localEngine.run(
            bitmap = bitmap,
            inferenceThreads = config.ortIntraOpThreads,
            runRecognition = true,
            runRecogOnSpoof = forceRecognition || config.runRecognitionOnSpoof,
            livenessGateThreshold = config.livenessThreshold
        )
        val pid = Process.myPid()
        return ClientCallResult(
            faces = out.faces,
            primaryFaceIndex = out.primaryFaceIndex,
            hasLiveness = out.hasLiveness,
            livenessRealScore = out.livenessRealScore,
            livenessSpoofScore = out.livenessSpoofScore,
            livenessLabel = out.livenessLabel,
            embedding = out.embedding,
            detectMs = out.detectMs,
            alignMs = out.alignMs,
            livenessMs = out.livenessMs,
            recognitionMs = out.recognitionMs,
            servicePid = pid,
            serviceThread = Thread.currentThread().name,
            ipcSendNs = 0L,
            ipcServiceRecvNs = 0L,
            ipcServiceReplyNs = 0L,
            ipcClientRecvNs = 0L,
            serviceMemoryPssKb = 0,
            errorMessage = out.errorMessage
        )
    }

    private fun runRemoteIpc(
        bitmap: Bitmap,
        config: RuntimeConfig,
        forceRecognition: Boolean
    ): ClientCallResult {
        val reqId = requestIdGen.incrementAndGet()
        val clientPid = Process.myPid()
        val svc = remoteService
        if (svc == null) {
            metrics.recordIpcCall(reqId, clientPid, -1, 0f, 0f, "DISCONNECTED", isError = true)
            if (metrics.ipcState == IpcConnectionState.DISCONNECTED || metrics.ipcState == IpcConnectionState.FAILED) {
                scheduleReconnect()
            }
            return errorResult("远端推理服务未连接 (${metrics.ipcState.label})")
        }

        Trace.beginSection("BinderIPC_Request_$reqId")
        val jpegBytes = ImageUtils.compressBitmapForIpc(bitmap, quality = 85)
        val sendNs = SystemClock.elapsedRealtimeNanos()
        val parcelReq = InferenceRequestParcel(
            requestId = reqId,
            clientPid = clientPid,
            clientSendTimeNs = sendNs,
            frameWidth = bitmap.width,
            frameHeight = bitmap.height,
            jpegBytes = jpegBytes,
            runRecognition = true,
            runRecogOnSpoof = forceRecognition || config.runRecognitionOnSpoof,
            inferenceThreads = config.ortIntraOpThreads
        )

        val future = ipcTimeoutExecutor.submit(Callable {
            svc.runPipeline(parcelReq)
        })

        return try {
            val reply = future.get(IPC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val recvNs = SystemClock.elapsedRealtimeNanos()
            val rttMs = ((recvNs - sendNs).coerceAtLeast(0L)) / 1_000_000f
            val serviceWorkNs = (reply.serviceReplyTimeNs - reply.serviceReceiveTimeNs).coerceAtLeast(0L)
            val overheadMs = (((recvNs - sendNs) - serviceWorkNs).coerceAtLeast(0L)) / 1_000_000f

            val status = if (reply.errorMessage == null) "OK" else "ERR: ${reply.errorMessage}"
            metrics.recordIpcCall(
                requestId = reqId,
                clientPid = clientPid,
                remotePid = reply.servicePid,
                rttMs = rttMs,
                overheadMs = overheadMs,
                status = status,
                isError = reply.errorMessage != null
            )

            ClientCallResult(
                faces = reply.faces.map {
                    DetectedFace(it.left, it.top, it.right, it.bottom, it.score, it.landmarks)
                },
                primaryFaceIndex = reply.primaryFaceIndex,
                hasLiveness = reply.hasLiveness,
                livenessRealScore = reply.livenessRealScore,
                livenessSpoofScore = reply.livenessSpoofScore,
                livenessLabel = reply.livenessLabel,
                embedding = reply.embedding,
                detectMs = reply.detectMs,
                alignMs = reply.alignMs,
                livenessMs = reply.livenessMs,
                recognitionMs = reply.recognitionMs,
                servicePid = reply.servicePid,
                serviceThread = reply.serviceThreadName,
                ipcSendNs = sendNs,
                ipcServiceRecvNs = reply.serviceReceiveTimeNs,
                ipcServiceReplyNs = reply.serviceReplyTimeNs,
                ipcClientRecvNs = recvNs,
                serviceMemoryPssKb = reply.serviceMemoryPssKb,
                errorMessage = reply.errorMessage
            )
        } catch (e: TimeoutException) {
            future.cancel(true)
            val msg = "IPC 推理超时 (>${IPC_TIMEOUT_MS}ms)"
            metrics.lastError = msg
            metrics.recordIpcCall(reqId, clientPid, metrics.servicePid, IPC_TIMEOUT_MS.toFloat(), 0f, "TIMEOUT", isError = true)
            errorResult(msg)
        } catch (e: Exception) {
            val cause = e.cause ?: e
            val status = if (cause is DeadObjectException) "DEAD_OBJECT" else "IPC_ERROR"
            val msg = "IPC 调用失败 ($status): ${cause.message}"
            metrics.lastError = msg
            metrics.recordIpcCall(reqId, clientPid, -1, 0f, 0f, status, isError = true)
            if (cause is DeadObjectException || cause is RemoteException) {
                remoteService = null
                metrics.ipcState = IpcConnectionState.DISCONNECTED
                scheduleReconnect()
            }
            errorResult(msg)
        } finally {
            Trace.endSection()
        }
    }

    private fun bindRemoteService() {
        if (isBound.get() && remoteService != null) return
        metrics.ipcState = IpcConnectionState.CONNECTING
        val intent = Intent(appContext, AiInferenceService::class.java)
        try {
            val ok = appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            isBound.set(ok)
            if (!ok) {
                metrics.ipcState = IpcConnectionState.FAILED
                metrics.lastError = "bindService 返回 false"
            }
        } catch (e: Exception) {
            metrics.ipcState = IpcConnectionState.FAILED
            metrics.lastError = "绑定远端服务异常: ${e.message}"
        }
    }

    private fun unbindRemoteService() {
        mainHandler.removeCallbacksAndMessages(null)
        if (isBound.compareAndSet(true, false)) {
            try {
                appContext.unbindService(serviceConnection)
            } catch (_: Exception) {
            }
        }
        remoteService = null
    }

    private fun scheduleReconnect() {
        if (currentMode != ProcessMode.DUAL_PROCESS_IPC) return
        val attempt = reconnectAttempts.incrementAndGet()
        val delayMs = (600L * attempt.coerceAtMost(5))
        metrics.ipcState = IpcConnectionState.RECONNECTING
        mainHandler.postDelayed({
            if (currentMode == ProcessMode.DUAL_PROCESS_IPC && remoteService == null) {
                unbindRemoteService()
                bindRemoteService()
            }
        }, delayMs)
    }

    fun release() {
        unbindRemoteService()
        ipcTimeoutExecutor.shutdownNow()
        try {
            localModelManager.close()
        } catch (_: Exception) {
        }
    }

    private fun errorResult(msg: String) = ClientCallResult(
        faces = emptyList(),
        primaryFaceIndex = -1,
        hasLiveness = false,
        livenessRealScore = 0f,
        livenessSpoofScore = 0f,
        livenessLabel = 0,
        embedding = null,
        detectMs = 0f,
        alignMs = 0f,
        livenessMs = 0f,
        recognitionMs = 0f,
        servicePid = -1,
        serviceThread = "N/A",
        ipcSendNs = 0L,
        ipcServiceRecvNs = 0L,
        ipcServiceReplyNs = 0L,
        ipcClientRecvNs = 0L,
        serviceMemoryPssKb = 0,
        errorMessage = msg
    )

    companion object {
        private const val TAG = "AiInferenceClient"
        private const val IPC_TIMEOUT_MS = 3000L
    }
}
