package com.oslab.faceai.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.io.File

/**
 * Manages ONNX Runtime sessions for the three real deep-learning models:
 *  - SCRFD-500M-KPS  (Face Detection + 5-point Landmarks)
 *  - MiniFASNetV2    (Face Anti-Spoofing / Liveness PAD)
 *  - EdgeFace-XXS    (Face Recognition 512-D Embedding)
 *
 * Supports safe runtime thread-count reconfiguration (1 / 2 / 4) and graceful error reporting
 * if any model file fails to load.
 */
class OnnxModelManager(private val context: Context) {

    val env: OrtEnvironment = OrtEnvironment.getEnvironment()

    @Volatile var scrfdSession: OrtSession? = null
        private set
    @Volatile var livenessSession: OrtSession? = null
        private set
    @Volatile var edgeFaceSession: OrtSession? = null
        private set

    @Volatile var isLoaded: Boolean = false
        private set
    @Volatile var loadError: String? = null
        private set
    @Volatile var currentIntraOpThreads: Int = 2
        private set

    private val lock = Any()

    fun ensureLoaded(intraOpThreads: Int = 2): Boolean = synchronized(lock) {
        val targetThreads = intraOpThreads.coerceIn(1, 4)
        if (isLoaded && currentIntraOpThreads == targetThreads) {
            return true
        }
        return loadAllSessionsLocked(targetThreads)
    }

    private fun loadAllSessionsLocked(threads: Int): Boolean {
        closeSessionsLocked()
        loadError = null
        return try {
            val scrfdFile = extractAssetIfNeeded(ASSET_SCRFD, "scrfd_500m_kps.onnx")
            val livenessFile = extractAssetIfNeeded(ASSET_LIVENESS, "minifasnet_v2.onnx")
            val edgeFaceFile = extractAssetIfNeeded(ASSET_EDGEFACE, "edgeface_xxs.onnx")

            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }

            scrfdSession = env.createSession(scrfdFile.absolutePath, opts)
            livenessSession = env.createSession(livenessFile.absolutePath, opts)
            edgeFaceSession = env.createSession(edgeFaceFile.absolutePath, opts)
            opts.close()

            currentIntraOpThreads = threads
            isLoaded = true
            Log.i(TAG, "Loaded all 3 ONNX models successfully (intraOpThreads=$threads)")
            true
        } catch (t: Throwable) {
            isLoaded = false
            loadError = "模型加载失败: ${t.javaClass.simpleName}: ${t.message}"
            Log.e(TAG, loadError, t)
            closeSessionsLocked()
            false
        }
    }

    private fun extractAssetIfNeeded(assetPath: String, outName: String): File {
        val dir = File(context.filesDir, "onnx_models")
        if (!dir.exists()) dir.mkdirs()
        val outFile = File(dir, outName)
        if (!outFile.exists() || outFile.length() == 0L) {
            context.assets.open(assetPath).use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return outFile
    }

    fun close() = synchronized(lock) {
        closeSessionsLocked()
    }

    private fun closeSessionsLocked() {
        try { scrfdSession?.close() } catch (_: Exception) {}
        try { livenessSession?.close() } catch (_: Exception) {}
        try { edgeFaceSession?.close() } catch (_: Exception) {}
        scrfdSession = null
        livenessSession = null
        edgeFaceSession = null
        isLoaded = false
    }

    companion object {
        private const val TAG = "OnnxModelManager"
        const val ASSET_SCRFD = "models/scrfd_500m_kps.onnx"
        const val ASSET_LIVENESS = "models/minifasnet_v2.onnx"
        const val ASSET_EDGEFACE = "models/edgeface_xxs.onnx"
    }
}
