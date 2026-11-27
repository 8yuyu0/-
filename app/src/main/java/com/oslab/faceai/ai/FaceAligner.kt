package com.oslab.faceai.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import com.oslab.faceai.model.DetectedFace
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin geometric face alignment and cropping utility:
 * 1. 5-point Umeyama 2D similarity transform (scale + rotation + translation) -> 112x112
 *    aligned face crop matching ArcFace / EdgeFace reference landmarks.
 * 2. Exact Silent-Face-Anti-Spoofing 2.7x scale bounding-box crop -> 80x80 for MiniFASNetV2.
 */
object FaceAligner {

    // Standard ArcFace / InsightFace / EdgeFace 112x112 5-point reference landmarks
    private val REF_112_X = floatArrayOf(38.2946f, 73.5318f, 56.0252f, 41.5493f, 70.7299f)
    private val REF_112_Y = floatArrayOf(51.6963f, 51.5014f, 71.7366f, 92.3655f, 92.2041f)

    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /**
     * Aligns a detected face to 112x112 using closed-form 2D Umeyama similarity transform.
     */
    fun alignForEdgeFace(source: Bitmap, face: DetectedFace): Bitmap {
        val out = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val matrix = estimateSimilarityMatrix(face.landmarks)
        if (matrix != null) {
            canvas.drawBitmap(source, matrix, filterPaint)
        } else {
            // Safe fallback to bounding box crop if landmarks are degenerate
            val srcRect = Rect(
                face.left.roundToInt().coerceIn(0, source.width - 1),
                face.top.roundToInt().coerceIn(0, source.height - 1),
                face.right.roundToInt().coerceIn(1, source.width),
                face.bottom.roundToInt().coerceIn(1, source.height)
            )
            canvas.drawBitmap(source, srcRect, Rect(0, 0, 112, 112), filterPaint)
        }
        return out
    }

    /**
     * Estimates the 2D similarity transform matrix:
     *   [ a  -b  tx ]
     *   [ b   a  ty ]
     *   [ 0   0   1 ]
     * minimizing sum_i || T(src_i) - dst_i ||^2 over the 5 facial keypoints.
     */
    fun estimateSimilarityMatrix(landmarks: FloatArray): Matrix? {
        if (landmarks.size < 10) return null

        var msx = 0.0
        var msy = 0.0
        var mdx = 0.0
        var mdy = 0.0
        for (i in 0 until 5) {
            msx += landmarks[2 * i]
            msy += landmarks[2 * i + 1]
            mdx += REF_112_X[i]
            mdy += REF_112_Y[i]
        }
        msx /= 5.0
        msy /= 5.0
        mdx /= 5.0
        mdy /= 5.0

        var varSrc = 0.0
        var covA = 0.0
        var covB = 0.0
        for (i in 0 until 5) {
            val csx = landmarks[2 * i] - msx
            val csy = landmarks[2 * i + 1] - msy
            val cdx = REF_112_X[i] - mdx
            val cdy = REF_112_Y[i] - mdy
            varSrc += csx * csx + csy * csy
            covA += csx * cdx + csy * cdy
            covB += csx * cdy - csy * cdx
        }
        if (varSrc < 1e-4) return null

        val a = (covA / varSrc).toFloat()
        val b = (covB / varSrc).toFloat()
        val tx = (mdx - (a * msx - b * msy)).toFloat()
        val ty = (mdy - (b * msx + a * msy)).toFloat()

        return Matrix().apply {
            setValues(
                floatArrayOf(
                    a, -b, tx,
                    b, a, ty,
                    0f, 0f, 1f
                )
            )
        }
    }

    /**
     * Exact port of Silent-Face-Anti-Spoofing CropImage._get_new_box + resize(80, 80)
     * with scale = 2.7f matching 2.7_80x80_MiniFASNetV2.pth.
     */
    fun cropForMiniFasNet(
        source: Bitmap,
        face: DetectedFace,
        scale: Float = 2.7f,
        outSize: Int = 80
    ): Bitmap {
        val srcW = source.width
        val srcH = source.height
        val x = face.left
        val y = face.top
        val boxW = face.width.coerceAtLeast(1f)
        val boxH = face.height.coerceAtLeast(1f)

        val effectiveScale = min((srcH - 1f) / boxH, min((srcW - 1f) / boxW, scale))
        val newW = boxW * effectiveScale
        val newH = boxH * effectiveScale
        val centerX = x + boxW / 2f
        val centerY = y + boxH / 2f

        var left = centerX - newW / 2f
        var top = centerY - newH / 2f
        var right = centerX + newW / 2f
        var bottom = centerY + newH / 2f

        if (left < 0f) {
            right -= left
            left = 0f
        }
        if (top < 0f) {
            bottom -= top
            top = 0f
        }
        if (right > srcW - 1f) {
            left -= (right - (srcW - 1f))
            right = (srcW - 1f)
        }
        if (bottom > srcH - 1f) {
            top -= (bottom - (srcH - 1f))
            bottom = (srcH - 1f)
        }

        val l = left.toInt().coerceIn(0, srcW - 2)
        val t = top.toInt().coerceIn(0, srcH - 2)
        val r = (right.toInt() + 1).coerceIn(l + 1, srcW)
        val b = (bottom.toInt() + 1).coerceIn(t + 1, srcH)

        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(source, Rect(l, t, r, b), Rect(0, 0, outSize, outSize), filterPaint)
        return out
    }
}
