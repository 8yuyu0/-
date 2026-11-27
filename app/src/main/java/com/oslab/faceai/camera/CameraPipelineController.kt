package com.oslab.faceai.camera

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.oslab.faceai.ai.LivenessTemporalSmoother
import com.oslab.faceai.data.FaceTemplateRepository
import com.oslab.faceai.ipc.AiInferenceClient
import com.oslab.faceai.model.FrameTimingEvent
import com.oslab.faceai.model.PipelineResult
import com.oslab.faceai.model.QueuePolicy
import com.oslab.faceai.model.RecognitionResult
import com.oslab.faceai.model.RuntimeConfig
import com.oslab.faceai.os.OsMetricsCollector
import com.oslab.faceai.os.SemaphoreFrameScheduler
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates the front-camera CameraX I/O event chain:
 *   Camera Hardware/Driver -> Camera HAL/cameraserver -> CameraX ImageAnalysis (Producer Thread)
 *   -> SemaphoreFrameScheduler -> AI-Worker Consumer Thread -> Local or Binder IPC Inference
 *   -> Temporal Liveness Smoothing & Identity Matching -> Main UI Thread Render.
 */
class CameraPipelineController(
    private val context: Context,
    private val templateRepository: FaceTemplateRepository,
    private val metrics: OsMetricsCollector,
    private val scheduler: SemaphoreFrameScheduler,
    private val inferenceClient: AiInferenceClient,
    private val onResult: (PipelineResult) -> Unit,
    private val onCameraError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val frameIdGen = AtomicLong(0L)
    private val livenessSmoother = LivenessTemporalSmoother(windowCapacity = 5)

    // Dedicated named CameraX Frame Analyzer (Producer) thread
    private val analyzerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            runnable.run()
        }, "CameraX-Analyzer-1").apply { isDaemon = true }
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundLifecycleOwner: LifecycleOwner? = null
    private var boundPreviewView: PreviewView? = null

    @Volatile var isFrontCamera: Boolean = true
        private set

    @Volatile var currentConfig: RuntimeConfig = RuntimeConfig()
        private set

    fun toggleCamera(): Boolean {
        val provider = cameraProvider ?: return isFrontCamera
        val targetFront = !isFrontCamera
        val targetSelector = if (targetFront) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        if (!provider.hasCamera(targetSelector)) {
            onCameraError(if (targetFront) "未检测到前置摄像头硬件" else "未检测到后置摄像头硬件")
            return isFrontCamera
        }
        isFrontCamera = targetFront
        livenessSmoother.reset()
        val owner = boundLifecycleOwner
        val preview = boundPreviewView
        if (owner != null && preview != null) {
            mainHandler.post { bindCameraUseCases(owner, preview) }
        }
        return isFrontCamera
    }

    // One-shot registration capture flag so registration always extracts a clean 512-D embedding
    private val pendingRegistrationCapture = AtomicBoolean(false)
    @Volatile private var latestEmbedding: FloatArray? = null
    @Volatile private var latestFaceDetected: Boolean = false
    @Volatile private var latestIsLive: Boolean = false

    fun getLatestEmbeddingSnapshot(): Triple<FloatArray?, Boolean, Boolean> =
        Triple(latestEmbedding, latestFaceDetected, latestIsLive)

    fun requestRegistrationCapture() {
        pendingRegistrationCapture.set(true)
    }

    fun updateConfig(newConfig: RuntimeConfig) {
        val backpressureChanged = newConfig.queuePolicy != currentConfig.queuePolicy
        currentConfig = newConfig
        scheduler.reconfigure(newConfig)
        inferenceClient.updateConfig(newConfig)
        if (backpressureChanged) {
            // Rebind CameraX ImageAnalysis backpressure strategy cleanly when switching queue policy
            val owner = boundLifecycleOwner
            val preview = boundPreviewView
            if (owner != null && preview != null) {
                mainHandler.post { bindCameraUseCases(owner, preview) }
            }
        }
    }

    fun startCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        boundLifecycleOwner = lifecycleOwner
        boundPreviewView = previewView
        metrics.registerThread("UI-Main", Looper.getMainLooper().thread.name, Process.myPid(), "ACTIVE")

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCameraUseCases(lifecycleOwner, previewView)
            } catch (e: Exception) {
                val msg = "前置摄像头初始化失败: ${e.message}"
                Log.e(TAG, msg, e)
                metrics.lastError = msg
                onCameraError(msg)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindCameraUseCases(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        val provider = cameraProvider ?: return
        val useFront = isFrontCamera
        val selector = if (useFront) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        if (!provider.hasCamera(selector)) {
            onCameraError(if (useFront) "未检测到前置摄像头硬件" else "未检测到后置摄像头硬件")
            return
        }

        val targetRotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
        val preview = Preview.Builder()
            .setTargetRotation(targetRotation)
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val backpressureStrategy = if (currentConfig.queuePolicy == QueuePolicy.BOUNDED_SEMAPHORE_DROP) {
            ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        } else {
            ImageAnalysis.STRATEGY_BLOCK_PRODUCER
        }

        @Suppress("DEPRECATION")
        val analysis = ImageAnalysis.Builder()
            .setTargetResolution(Size(480, 640))
            .setTargetRotation(targetRotation)
            .setBackpressureStrategy(backpressureStrategy)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
            val callbackNs = SystemClock.elapsedRealtimeNanos()
            val sensorNs = imageProxy.imageInfo.timestamp
            val frameId = frameIdGen.incrementAndGet()
            val analyzerThreadName = Thread.currentThread().name
            val analyzerTid = Process.myTid()
            metrics.registerThread("Camera-Producer", analyzerThreadName, analyzerTid, "CALLBACK #$frameId")

            Trace.beginSection("CameraX_Callback_Frame_$frameId")
            var bitmap: Bitmap? = null
            try {
                // Convert to upright Bitmap (horizontally mirrored only for front camera),
                // then immediately close ImageProxy so HAL buffer queue never starves!
                bitmap = ImageUtils.imageProxyToUprightMirroredBitmap(imageProxy, mirrorHorizontal = useFront)
            } catch (e: Exception) {
                Log.e(TAG, "Frame conversion failed: ${e.message}")
            } finally {
                imageProxy.close()
                Trace.endSection()
            }

            if (bitmap == null) {
                metrics.recordFrameDropped()
                return@setAnalyzer
            }

            val cfg = currentConfig
            val forceReg = pendingRegistrationCapture.getAndSet(false)
            val submitNs = SystemClock.elapsedRealtimeNanos()
            val ownedBitmap = bitmap

            val accepted = scheduler.submitFrame(
                frameId = frameId,
                onDrop = {
                    if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
                },
                task = { workerThreadName, _, inferenceStartNs ->
                    try {
                        val callRes = inferenceClient.runInference(
                            bitmap = ownedBitmap,
                            config = cfg,
                            forceRecognition = forceReg
                        )

                        val livenessResult = if (callRes.hasLiveness && callRes.faces.isNotEmpty()) {
                            livenessSmoother.update(
                                rawRealScore = callRes.livenessRealScore,
                                rawSpoofScore = callRes.livenessSpoofScore,
                                threshold = cfg.livenessThreshold
                            )
                        } else {
                            if (callRes.faces.isEmpty()) livenessSmoother.reset()
                            null
                        }

                        val recognitionResult: RecognitionResult? = when {
                            callRes.faces.isEmpty() -> null
                            callRes.embedding != null -> {
                                templateRepository.match(callRes.embedding, cfg.similarityThreshold)
                            }
                            livenessResult != null && !livenessResult.isLive -> {
                                RecognitionResult(
                                    matchedName = null,
                                    templateId = null,
                                    similarity = 0f,
                                    isKnown = false,
                                    skippedDueToSpoof = true,
                                    embedding = null
                                )
                            }
                            else -> null
                        }

                        // Save latest valid embedding snapshot for user registration
                        latestFaceDetected = callRes.faces.isNotEmpty()
                        latestIsLive = livenessResult?.isLive ?: false
                        if (callRes.embedding != null) {
                            latestEmbedding = callRes.embedding
                        } else if (callRes.faces.isEmpty()) {
                            latestEmbedding = null
                        }

                        val inferenceEndNs = SystemClock.elapsedRealtimeNanos()
                        val timing = FrameTimingEvent(
                            frameId = frameId,
                            sensorTimestampNs = sensorNs,
                            cameraCallbackNs = callbackNs,
                            taskSubmittedNs = submitNs,
                            inferenceStartNs = inferenceStartNs,
                            ipcSendNs = callRes.ipcSendNs,
                            ipcServiceRecvNs = callRes.ipcServiceRecvNs,
                            ipcServiceReplyNs = callRes.ipcServiceReplyNs,
                            ipcClientRecvNs = callRes.ipcClientRecvNs,
                            inferenceEndNs = inferenceEndNs,
                            detectMs = callRes.detectMs,
                            alignMs = callRes.alignMs,
                            livenessMs = callRes.livenessMs,
                            recognitionMs = callRes.recognitionMs,
                            processMode = cfg.processMode,
                            queuePolicy = cfg.queuePolicy,
                            clientPid = Process.myPid(),
                            servicePid = callRes.servicePid,
                            analyzerThread = analyzerThreadName,
                            workerThread = workerThreadName,
                            serviceThread = callRes.serviceThread
                        )

                        val pipelineResult = PipelineResult(
                            frameId = frameId,
                            frameWidth = ownedBitmap.width,
                            frameHeight = ownedBitmap.height,
                            faces = callRes.faces,
                            primaryFaceIndex = callRes.primaryFaceIndex,
                            liveness = livenessResult,
                            recognition = recognitionResult,
                            timing = timing,
                            errorMessage = callRes.errorMessage
                        )

                        mainHandler.post {
                            onResult(pipelineResult)
                            timing.uiRenderedNs = SystemClock.elapsedRealtimeNanos()
                            metrics.recordFrameCompleted(timing, callRes.serviceMemoryPssKb)
                        }
                    } finally {
                        if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
                    }
                }
            )

            if (!accepted && !ownedBitmap.isRecycled) {
                ownedBitmap.recycle()
            }
        }

        try {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            Log.i(TAG, "Front camera bound (backpressure=$backpressureStrategy)")
        } catch (e: Exception) {
            val msg = "绑定摄像头用例失败: ${e.message}"
            Log.e(TAG, msg, e)
            onCameraError(msg)
        }
    }

    fun stopCamera() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
    }

    fun release() {
        stopCamera()
        analyzerExecutor.shutdownNow()
    }

    companion object {
        private const val TAG = "CameraPipelineCtrl"
    }
}
