package com.oslab.faceai.ai

import android.graphics.Bitmap
import android.os.SystemClock
import android.os.Trace
import com.oslab.faceai.model.DetectedFace

/**
 * Integrated 3-model offline AI inference pipeline:
 *   SCRFD-500M-KPS (Detect) -> Crop/Align -> MiniFASNetV2 (Liveness) -> EdgeFace-XXS (Embedding)
 *
 * Design rationale for Liveness-before-Recognition:
 *  Running anti-spoofing (MiniFASNetV2, 80x80, very lightweight) before identity recognition
 *  (EdgeFace-XXS, 112x112) prevents presentation attacks from reaching identity matching
 *  and saves recognition compute on spoofed frames (configurable via runRecogOnSpoof).
 */
class FacePipelineEngine(
    private val modelManager: OnnxModelManager
) {
    private val detector = ScrfdDetector()
    private val livenessModel = MiniFasNetLiveness()
    private val recognizer = EdgeFaceRecognizer()

    data class EngineOutput(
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
        val totalComputeMs: Float,
        val errorMessage: String?
    )

    fun run(
        bitmap: Bitmap,
        inferenceThreads: Int,
        runRecognition: Boolean,
        runRecogOnSpoof: Boolean,
        livenessGateThreshold: Float = 0.50f
    ): EngineOutput {
        val totalStartNs = SystemClock.elapsedRealtimeNanos()

        if (!modelManager.ensureLoaded(inferenceThreads)) {
            return EngineOutput(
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
                errorMessage = modelManager.loadError ?: "模型未加载"
            )
        }

        val env = modelManager.env
        val scrfdSess = modelManager.scrfdSession
        val fasSess = modelManager.livenessSession
        val edgeSess = modelManager.edgeFaceSession
        if (scrfdSess == null || fasSess == null || edgeSess == null) {
            return EngineOutput(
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
                errorMessage = "推理会话不可用"
            )
        }

        // Stage 1: SCRFD-500M-KPS Face Detection
        Trace.beginSection("Stage1_SCRFD_Detect")
        val tDetStart = SystemClock.elapsedRealtimeNanos()
        val faces = try {
            detector.detect(env, scrfdSess, bitmap)
        } catch (t: Throwable) {
            Trace.endSection()
            return errorOutput("人脸检测异常: ${t.message}")
        }
        val detectMs = (SystemClock.elapsedRealtimeNanos() - tDetStart) / 1_000_000f
        Trace.endSection()

        if (faces.isEmpty()) {
            val totalMs = (SystemClock.elapsedRealtimeNanos() - totalStartNs) / 1_000_000f
            return EngineOutput(
                faces = emptyList(),
                primaryFaceIndex = -1,
                hasLiveness = false,
                livenessRealScore = 0f,
                livenessSpoofScore = 0f,
                livenessLabel = 0,
                embedding = null,
                detectMs = detectMs,
                alignMs = 0f,
                livenessMs = 0f,
                recognitionMs = 0f,
                totalComputeMs = totalMs,
                errorMessage = null
            )
        }

        // Select primary target face (largest bounding box area for front-camera single-face pipeline)
        var primaryIdx = 0
        var maxArea = faces[0].area
        for (i in 1 until faces.size) {
            if (faces[i].area > maxArea) {
                maxArea = faces[i].area
                primaryIdx = i
            }
        }
        val primaryFace = faces[primaryIdx]

        // Stage 2: Face Crop (for MiniFASNetV2) + 5-point Similarity Alignment (for EdgeFace-XXS)
        Trace.beginSection("Stage2_Face_CropAlign")
        val tAlignStart = SystemClock.elapsedRealtimeNanos()
        val livenessCrop = FaceAligner.cropForMiniFasNet(bitmap, primaryFace, scale = 2.7f, outSize = 80)
        val aligned112 = FaceAligner.alignForEdgeFace(bitmap, primaryFace)
        val alignMs = (SystemClock.elapsedRealtimeNanos() - tAlignStart) / 1_000_000f
        Trace.endSection()

        // Stage 3: MiniFASNetV2 Liveness Detection (PAD)
        Trace.beginSection("Stage3_MiniFASNetV2_Liveness")
        val tLiveStart = SystemClock.elapsedRealtimeNanos()
        val livenessOut = try {
            livenessModel.predict(env, fasSess, livenessCrop)
        } catch (t: Throwable) {
            livenessCrop.recycle()
            aligned112.recycle()
            Trace.endSection()
            return errorOutput("活体检测异常: ${t.message}")
        } finally {
            livenessCrop.recycle()
        }
        val livenessMs = (SystemClock.elapsedRealtimeNanos() - tLiveStart) / 1_000_000f
        Trace.endSection()

        // Stage 4: EdgeFace-XXS Feature Extraction (gated by liveness unless explicitly enabled)
        var embedding: FloatArray? = null
        var recogMs = 0f
        val shouldRunRecog = runRecognition && (runRecogOnSpoof || livenessOut.realScore >= livenessGateThreshold)
        if (shouldRunRecog) {
            Trace.beginSection("Stage4_EdgeFace_Embedding")
            val tRecStart = SystemClock.elapsedRealtimeNanos()
            embedding = try {
                recognizer.extractEmbedding(env, edgeSess, aligned112)
            } catch (t: Throwable) {
                aligned112.recycle()
                Trace.endSection()
                return errorOutput("特征提取异常: ${t.message}")
            }
            recogMs = (SystemClock.elapsedRealtimeNanos() - tRecStart) / 1_000_000f
            Trace.endSection()
        }
        aligned112.recycle()

        val totalMs = (SystemClock.elapsedRealtimeNanos() - totalStartNs) / 1_000_000f
        return EngineOutput(
            faces = faces,
            primaryFaceIndex = primaryIdx,
            hasLiveness = true,
            livenessRealScore = livenessOut.realScore,
            livenessSpoofScore = livenessOut.spoofScore,
            livenessLabel = livenessOut.predictedLabel,
            embedding = embedding,
            detectMs = detectMs,
            alignMs = alignMs,
            livenessMs = livenessMs,
            recognitionMs = recogMs,
            totalComputeMs = totalMs,
            errorMessage = null
        )
    }

    private fun errorOutput(msg: String) = EngineOutput(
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
        errorMessage = msg
    )
}
