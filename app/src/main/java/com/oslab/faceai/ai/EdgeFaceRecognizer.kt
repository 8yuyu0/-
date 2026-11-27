package com.oslab.faceai.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import com.oslab.faceai.data.FaceTemplateRepository
import java.nio.FloatBuffer

/**
 * Real on-device EdgeFace-XXS face recognition feature extractor
 * exported from Idiap otroshi/edgeface (checkpoints/edgeface_xxs.pt).
 *
 * Verified preprocessing contract:
 *  - Input shape: [1, 3, 112, 112] NCHW float32 (5-point aligned face)
 *  - Channel order: RGB
 *  - Normalization: (pixel / 255.0 - 0.5) / 0.5  ==  (pixel - 127.5) / 127.5
 *  - Output: 512-D L2-normalized feature embedding for cosine similarity matching
 */
class EdgeFaceRecognizer {

    fun extractEmbedding(
        env: OrtEnvironment,
        session: OrtSession,
        aligned112x112: Bitmap
    ): FloatArray {
        val w = 112
        val h = 112
        val planeSize = w * h
        val pixels = IntArray(planeSize)
        aligned112x112.getPixels(pixels, 0, w, 0, 0, w, h)

        val inputData = FloatArray(3 * planeSize)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF) / 255.0f
            val g = ((px shr 8) and 0xFF) / 255.0f
            val b = (px and 0xFF) / 255.0f
            inputData[i] = (r - 0.5f) / 0.5f
            inputData[planeSize + i] = (g - 0.5f) / 0.5f
            inputData[2 * planeSize + i] = (b - 0.5f) / 0.5f
        }

        val inputName = session.inputNames.first()
        val shape = longArrayOf(1L, 3L, h.toLong(), w.toLong())

        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                @Suppress("UNCHECKED_CAST")
                val batch = results[0].value as Array<FloatArray>
                return FaceTemplateRepository.l2Normalize(batch[0])
            }
        }
    }
}
