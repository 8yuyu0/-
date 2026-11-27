package com.oslab.faceai.ipc

import android.app.Service
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import com.oslab.faceai.ai.FacePipelineEngine
import com.oslab.faceai.ai.OnnxModelManager
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Independent AI Inference Service running in its own Linux/Android process:
 *   com.oslab.faceai:ai_inference (declared via android:process=":ai_inference" in AndroidManifest.xml).
 *
 * Receives frame inference requests over Android Binder (AIDL), runs SCRFD-500M-KPS +
 * MiniFASNetV2 + EdgeFace-XXS on device, and returns detection boxes, 5 landmarks,
 * liveness scores, 512-D embedding, and process/timing telemetry.
 */
class AiInferenceService : Service() {

    private lateinit var modelManager: OnnxModelManager
    private lateinit var pipelineEngine: FacePipelineEngine

    private val requestCounter = AtomicLong(0L)
    private val configuredThreads = AtomicInteger(2)
    @Volatile private var configuredRunRecogOnSpoof: Boolean = false

    private val binder = object : IAiInferenceService.Stub() {

        override fun runPipeline(request: InferenceRequestParcel): InferenceResultParcel {
            val recvNs = SystemClock.elapsedRealtimeNanos()
            val reqId = request.requestId
            val servicePid = Process.myPid()
            val serviceTid = Process.myTid()
            val serviceThreadName = Thread.currentThread().name
            requestCounter.incrementAndGet()

            Trace.beginSection("RemoteService_RunPipeline_$reqId")
            return try {
                val bitmap = BitmapFactory.decodeByteArray(request.jpegBytes, 0, request.jpegBytes.size)
                if (bitmap == null) {
                    val replyNs = SystemClock.elapsedRealtimeNanos()
                    InferenceResultParcel(
                        requestId = reqId,
                        servicePid = servicePid,
                        serviceTid = serviceTid,
                        serviceThreadName = serviceThreadName,
                        serviceReceiveTimeNs = recvNs,
                        serviceReplyTimeNs = replyNs,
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
                        totalComputeMs = 0f,
                        serviceMemoryPssKb = readPssKb(),
                        errorMessage = "远端解码图像失败"
                    )
                } else {
                    val threads = request.inferenceThreads.coerceIn(1, 4)
                    configuredThreads.set(threads)
                    val out = pipelineEngine.run(
                        bitmap = bitmap,
                        inferenceThreads = threads,
                        runRecognition = request.runRecognition,
                        runRecogOnSpoof = request.runRecogOnSpoof
                    )
                    bitmap.recycle()

                    val parcelFaces = out.faces.map { f ->
                        DetectedFaceParcel(
                            left = f.left,
                            top = f.top,
                            right = f.right,
                            bottom = f.bottom,
                            score = f.score,
                            landmarks = f.landmarks
                        )
                    }
                    val replyNs = SystemClock.elapsedRealtimeNanos()
                    InferenceResultParcel(
                        requestId = reqId,
                        servicePid = servicePid,
                        serviceTid = serviceTid,
                        serviceThreadName = serviceThreadName,
                        serviceReceiveTimeNs = recvNs,
                        serviceReplyTimeNs = replyNs,
                        faces = parcelFaces,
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
                        totalComputeMs = out.totalComputeMs,
                        serviceMemoryPssKb = readPssKb(),
                        errorMessage = out.errorMessage
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Inference failed in :ai_inference pid=$servicePid", t)
                val replyNs = SystemClock.elapsedRealtimeNanos()
                InferenceResultParcel(
                    requestId = reqId,
                    servicePid = servicePid,
                    serviceTid = serviceTid,
                    serviceThreadName = serviceThreadName,
                    serviceReceiveTimeNs = recvNs,
                    serviceReplyTimeNs = replyNs,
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
                    totalComputeMs = 0f,
                    serviceMemoryPssKb = readPssKb(),
                    errorMessage = "远端推理异常: ${t.message}"
                )
            } finally {
                Trace.endSection()
            }
        }

        override fun getServiceStatus(): ServiceStatusParcel {
            return ServiceStatusParcel(
                servicePid = Process.myPid(),
                serviceTid = Process.myTid(),
                modelsLoaded = modelManager.isLoaded,
                modelLoadError = modelManager.loadError,
                inferenceThreads = configuredThreads.get(),
                totalRequestsHandled = requestCounter.get(),
                memoryPssKb = readPssKb()
            )
        }

        override fun configureRuntime(inferenceThreads: Int, runRecogOnSpoof: Boolean) {
            val t = inferenceThreads.coerceIn(1, 4)
            configuredThreads.set(t)
            configuredRunRecogOnSpoof = runRecogOnSpoof
            modelManager.ensureLoaded(t)
        }

        override fun triggerSimulatedCrash() {
            val pid = Process.myPid()
            Log.w(TAG, "Simulated crash requested! Killing :ai_inference process pid=$pid")
            // Schedule kill slightly after binder call returns (or immediately) to demonstrate
            // real process death, Binder DeathRecipient notification, fault isolation, and auto-reconnect.
            Handler(Looper.getMainLooper()).postDelayed({
                Process.killProcess(pid)
            }, 60L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "AiInferenceService onCreate in pid=${Process.myPid()}")
        modelManager = OnnxModelManager(applicationContext)
        pipelineEngine = FacePipelineEngine(modelManager)
        // Warm-load models on a background thread so bindService returns immediately
        Thread({
            modelManager.ensureLoaded(configuredThreads.get())
        }, "AI-Service-Warmup").start()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "AiInferenceService onDestroy in pid=${Process.myPid()}")
        modelManager.close()
    }

    private fun readPssKb(): Int {
        return try {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            info.totalPss
        } catch (_: Exception) {
            0
        }
    }

    companion object {
        private const val TAG = "AiInferenceService"
    }
}
