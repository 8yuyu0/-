package com.oslab.faceai.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Trace
import android.util.AttributeSet
import android.view.View
import com.oslab.faceai.model.PipelineResult
import java.util.Locale
import kotlin.math.min

/**
 * Custom overlay View rendering face detection bounding boxes, 5-point landmarks,
 * confidence scores, primary target highlight, and live/identity tags aligned with
 * CameraX PreviewView (fitCenter scaleType).
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var latestResult: PipelineResult? = null

    private val primaryBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.parseColor("#22C55E")
    }

    private val spoofBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.parseColor("#EF4444")
    }

    private val secondaryBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.parseColor("#94A3B8")
    }

    private val landmarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#38BDF8")
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CC0F172A")
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        isFakeBoldText = true
    }

    fun updateResult(result: PipelineResult) {
        latestResult = result
        invalidate()
    }

    fun clear() {
        latestResult = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val res = latestResult ?: return
        if (res.frameWidth <= 0 || res.frameHeight <= 0 || res.faces.isEmpty()) return

        Trace.beginSection("UI_OverlayView_onDraw")
        try {
            // Compute exact fitCenter mapping matching PreviewView scaleType="fitCenter"
            val scale = min(
                width.toFloat() / res.frameWidth.toFloat(),
                height.toFloat() / res.frameHeight.toFloat()
            )
            val dx = (width - res.frameWidth * scale) / 2f
            val dy = (height - res.frameHeight * scale) / 2f

            res.faces.forEachIndexed { index, face ->
                val isPrimary = index == res.primaryFaceIndex
                val rect = RectF(
                    dx + face.left * scale,
                    dy + face.top * scale,
                    dx + face.right * scale,
                    dy + face.bottom * scale
                )

                val boxPaint = when {
                    !isPrimary -> secondaryBoxPaint
                    res.liveness != null && !res.liveness.isLive -> spoofBoxPaint
                    else -> primaryBoxPaint
                }
                canvas.drawRoundRect(rect, 12f, 12f, boxPaint)

                // Draw 5 SCRFD facial keypoints (eyes, nose, mouth corners)
                if (face.landmarks.size >= 10) {
                    val radius = if (isPrimary) 7f else 4.5f
                    for (k in 0 until 5) {
                        val lx = dx + face.landmarks[2 * k] * scale
                        val ly = dy + face.landmarks[2 * k + 1] * scale
                        canvas.drawCircle(lx, ly, radius, landmarkPaint)
                    }
                }

                // Build concise tag above bounding box
                val tag = if (isPrimary) {
                    val confStr = String.format(Locale.US, "%.2f", face.score)
                    val liveTag = when {
                        res.liveness == null -> ""
                        res.liveness.isLive -> " | LIVE ${String.format(Locale.US, "%.0f%%", res.liveness.smoothedRealScore * 100f)}"
                        else -> " | SPOOF"
                    }
                    val idTag = when {
                        res.recognition == null -> ""
                        res.recognition.skippedDueToSpoof -> " | 拒识(攻击)"
                        res.recognition.isKnown -> " | ${res.recognition.matchedName}"
                        else -> " | 未知"
                    }
                    "主目标 $confStr$liveTag$idTag"
                } else {
                    String.format(Locale.US, "次目标 %.2f", face.score)
                }

                val textW = labelTextPaint.measureText(tag)
                val textH = 42f
                val bgTop = (rect.top - textH - 6f).coerceAtLeast(4f)
                val bgRect = RectF(rect.left, bgTop, rect.left + textW + 18f, bgTop + textH)
                canvas.drawRoundRect(bgRect, 8f, 8f, labelBgPaint)
                canvas.drawText(tag, bgRect.left + 9f, bgRect.bottom - 10f, labelTextPaint)
            }
        } finally {
            Trace.endSection()
        }
    }
}
