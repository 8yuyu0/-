package com.oslab.faceai.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.oslab.faceai.model.DetectedFace
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Real on-device SCRFD-500M-KPS face detector (InsightFace buffalo_sc det_500m.onnx).
 * Implements:
 *  - Letterbox resize to 320x320 + RGB normalization (pixel - 127.5) / 128.0
 *  - Multi-stride (8, 16, 32) anchor-center decoding for bounding boxes & 5 facial keypoints
 *  - Confidence thresholding + Non-Maximum Suppression (NMS)
 */
class ScrfdDetector(
    private val inputSize: Int = 320,
    private val scoreThreshold: Float = 0.50f,
    private val nmsThreshold: Float = 0.40f
) {
    private val resizePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun detect(
        env: OrtEnvironment,
        session: OrtSession,
        bitmap: Bitmap
    ): List<DetectedFace> {
        val imgW = bitmap.width
        val imgH = bitmap.height
        val scale = min(inputSize.toFloat() / imgW, inputSize.toFloat() / imgH)
        val newW = (imgW * scale).roundToInt().coerceIn(1, inputSize)
        val newH = (imgH * scale).roundToInt().coerceIn(1, inputSize)

        // Letterbox onto black 320x320 top-left anchored canvas (matches InsightFace SCRFD)
        val letterbox = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(letterbox)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(bitmap, null, Rect(0, 0, newW, newH), resizePaint)

        val pixels = IntArray(inputSize * inputSize)
        letterbox.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        letterbox.recycle()

        // NCHW RGB normalized (x - 127.5) / 128.0
        val planeSize = inputSize * inputSize
        val inputData = FloatArray(3 * planeSize)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF).toFloat()
            val g = ((px shr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()
            inputData[i] = (r - 127.5f) / 128.0f
            inputData[planeSize + i] = (g - 127.5f) / 128.0f
            inputData[2 * planeSize + i] = (b - 127.5f) / 128.0f
        }

        val inputName = session.inputNames.first()
        val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())

        val candidates = ArrayList<DetectedFace>()

        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { results ->
                // Group 9 outputs by last dimension: 1 (scores), 4 (bboxes), 10 (keypoints)
                val scoreTensors = mutableListOf<Array<FloatArray>>()
                val bboxTensors = mutableListOf<Array<FloatArray>>()
                val kpsTensors = mutableListOf<Array<FloatArray>>()

                for (entry in results) {
                    val value = entry.value.value
                    @Suppress("UNCHECKED_CAST")
                    val mat = value as? Array<FloatArray> ?: continue
                    if (mat.isEmpty()) continue
                    when (mat[0].size) {
                        1 -> scoreTensors.add(mat)
                        4 -> bboxTensors.add(mat)
                        10 -> kpsTensors.add(mat)
                    }
                }

                // Sort descending by anchor count -> corresponds to strides [8, 16, 32]
                scoreTensors.sortByDescending { it.size }
                bboxTensors.sortByDescending { it.size }
                kpsTensors.sortByDescending { it.size }

                val strides = intArrayOf(8, 16, 32)
                val levels = minOf(strides.size, scoreTensors.size, bboxTensors.size, kpsTensors.size)

                for (lvl in 0 until levels) {
                    val stride = strides[lvl]
                    val scores = scoreTensors[lvl]
                    val bboxes = bboxTensors[lvl]
                    val kps = kpsTensors[lvl]

                    val featW = inputSize / stride
                    val featH = inputSize / stride
                    val numAnchors = 2

                    for (y in 0 until featH) {
                        val cy = (y * stride).toFloat()
                        for (x in 0 until featW) {
                            val cx = (x * stride).toFloat()
                            val baseIdx = (y * featW + x) * numAnchors
                            for (a in 0 until numAnchors) {
                                val idx = baseIdx + a
                                if (idx >= scores.size) continue
                                val conf = scores[idx][0]
                                if (conf < scoreThreshold) continue

                                val b = bboxes[idx]
                                val x1 = ((cx - b[0] * stride) / scale).coerceIn(0f, imgW.toFloat())
                                val y1 = ((cy - b[1] * stride) / scale).coerceIn(0f, imgH.toFloat())
                                val x2 = ((cx + b[2] * stride) / scale).coerceIn(0f, imgW.toFloat())
                                val y2 = ((cy + b[3] * stride) / scale).coerceIn(0f, imgH.toFloat())
                                if (x2 - x1 < 8f || y2 - y1 < 8f) continue

                                val k = kps[idx]
                                val landmarks = FloatArray(10)
                                for (p in 0 until 5) {
                                    landmarks[2 * p] = ((cx + k[2 * p] * stride) / scale).coerceIn(0f, imgW.toFloat())
                                    landmarks[2 * p + 1] = ((cy + k[2 * p + 1] * stride) / scale).coerceIn(0f, imgH.toFloat())
                                }

                                candidates.add(
                                    DetectedFace(
                                        left = x1,
                                        top = y1,
                                        right = x2,
                                        bottom = y2,
                                        score = conf,
                                        landmarks = landmarks
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        return applyNms(candidates, nmsThreshold)
    }

    private fun applyNms(faces: List<DetectedFace>, iouThreshold: Float): List<DetectedFace> {
        if (faces.size <= 1) return faces
        val sorted = faces.sortedByDescending { it.score }
        val kept = ArrayList<DetectedFace>(sorted.size)
        val suppressed = BooleanArray(sorted.size)

        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                if (computeIoU(a, sorted[j]) > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    companion object {
        fun computeIoU(a: DetectedFace, b: DetectedFace): Float {
            val xx1 = max(a.left, b.left)
            val yy1 = max(a.top, b.top)
            val xx2 = min(a.right, b.right)
            val yy2 = min(a.bottom, b.bottom)
            val interW = max(0f, xx2 - xx1)
            val interH = max(0f, yy2 - yy1)
            val interArea = interW * interH
            val unionArea = a.area + b.area - interArea
            return if (unionArea <= 0f) 0f else interArea / unionArea
        }
    }
}
