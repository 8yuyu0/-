package com.oslab.faceai.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import com.oslab.faceai.model.LivenessResult
import java.nio.FloatBuffer
import java.util.ArrayDeque
import kotlin.math.exp

/**
 * Real on-device MiniFASNetV2 Presentation Attack Detection (PAD) / Liveness model
 * converted from Minivision Silent-Face-Anti-Spoofing (2.7_80x80_MiniFASNetV2.pth).
 *
 * Verified preprocessing contract from Silent-Face-Anti-Spoofing/src/data_io/functional.py:
 *  - Input shape: [1, 3, 80, 80] NCHW float32
 *  - Channel order: BGR (OpenCV cv2.imread convention)
 *  - Pixel range: [0.0, 255.0] float32 (NOT divided by 255!)
 *  - Output: 3-class logits -> Softmax -> index 1 = Real Face, index 0 & 2 = Spoof/Attack
 */
class MiniFasNetLiveness {

    data class RawLivenessOutput(
        val realScore: Float,
        val spoofScore: Float,
        val predictedLabel: Int // 1 = real, 0/2 = spoof
    )

    fun predict(
        env: OrtEnvironment,
        session: OrtSession,
        crop80x80: Bitmap
    ): RawLivenessOutput {
        val w = 80
        val h = 80
        val planeSize = w * h
        val pixels = IntArray(planeSize)
        crop80x80.getPixels(pixels, 0, w, 0, 0, w, h)

        // BGR channel order, float32 in [0.0, 255.0]
        val inputData = FloatArray(3 * planeSize)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF).toFloat()
            val g = ((px shr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()
            inputData[i] = b
            inputData[planeSize + i] = g
            inputData[2 * planeSize + i] = r
        }

        val inputName = session.inputNames.first()
        val shape = longArrayOf(1L, 3L, h.toLong(), w.toLong())

        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                @Suppress("UNCHECKED_CAST")
                val batch = results[0].value as Array<FloatArray>
                val logits = batch[0]
                val probs = softmax(logits)
                val realProb = probs.getOrElse(1) { 0f }
                val spoofProb = (1f - realProb).coerceIn(0f, 1f)
                var argmax = 0
                for (i in 1 until probs.size) {
                    if (probs[i] > probs[argmax]) argmax = i
                }
                return RawLivenessOutput(
                    realScore = realProb,
                    spoofScore = spoofProb,
                    predictedLabel = argmax
                )
            }
        }
    }

    companion object {
        fun softmax(logits: FloatArray): FloatArray {
            if (logits.isEmpty()) return floatArrayOf()
            val maxLogit = logits.maxOrNull() ?: 0f
            val exps = FloatArray(logits.size)
            var sum = 0.0
            for (i in logits.indices) {
                val e = exp((logits[i] - maxLogit).toDouble())
                exps[i] = e.toFloat()
                sum += e
            }
            val inv = (1.0 / sum.coerceAtLeast(1e-12)).toFloat()
            for (i in exps.indices) exps[i] *= inv
            return exps
        }
    }
}

/**
 * Temporal sliding-window smoother for consecutive front-camera frames to prevent
 * single-frame flickering in real-time liveness decisions.
 */
class LivenessTemporalSmoother(private val windowCapacity: Int = 5) {
    private val scores = ArrayDeque<Float>(windowCapacity)
    private val lock = Any()

    fun update(rawRealScore: Float, rawSpoofScore: Float, threshold: Float): LivenessResult = synchronized(lock) {
        if (scores.size >= windowCapacity) {
            scores.removeFirst()
        }
        scores.addLast(rawRealScore)
        val avgReal = scores.average().toFloat()
        val isLive = avgReal >= threshold
        val statusText = when {
            isLive -> "真人活体 (Live)"
            else -> "疑似翻拍/照片攻击 (Spoof)"
        }
        LivenessResult(
            rawRealScore = rawRealScore,
            rawSpoofScore = rawSpoofScore,
            smoothedRealScore = avgReal,
            isLive = isLive,
            windowSize = scores.size,
            statusText = statusText
        )
    }

    fun reset() = synchronized(lock) {
        scores.clear()
    }
}
